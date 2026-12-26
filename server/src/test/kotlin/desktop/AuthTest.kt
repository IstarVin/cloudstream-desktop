package desktop

import desktop.auth.Auth
import desktop.auth.AuthFailure
import desktop.auth.LocalBackend
import desktop.auth.StreamTickets
import desktop.auth.WorkerBackend
import desktop.auth.WorkerClient
import desktop.auth.authRoutes
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import org.junit.jupiter.api.Assumptions.assumeTrue

class AuthTest {
    private class Worker : WorkerClient("https://auth.example", "a".repeat(32), "server-a", "Home server") {
        var epoch = 1L
        var offline = false
        var requests = 0
        var consumed = false
        override suspend fun request(action: String, values: Map<String, String>): JsonObject {
            requests++
            if (offline) throw AuthFailure(503, "Worker unavailable")
            return when (action) {
                "epoch", "login" -> buildJsonObject { put("epoch", epoch) }
                "device" -> buildJsonObject {
                    put("userCode", "ABC234"); put("deviceCode", "a".repeat(64)); put("verificationUri", "https://auth.example/activate"); put("expiresIn", 300); put("interval", 5)
                }
                "poll" -> {
                    if (values["deviceCode"] != "a".repeat(64) || consumed) throw AuthFailure(410, "Expired")
                    consumed = true
                    buildJsonObject { put("status", "approved"); put("epoch", epoch); put("deviceName", "TV") }
                }
                else -> error("Unexpected action $action")
            }
        }
    }
    private val file = File(createTempDirectory().toFile(), "sessions.json")
    private val worker = Worker()
    private var now = 1_000_000L
    private fun auth() = Auth(file, WorkerBackend(worker), publicOrigin = null, clock = { now })
    private fun localAuth() = Auth(file, LocalBackend(File(file.parentFile, "owner.json"), clock = { now }, cost = 4), publicOrigin = null, clock = { now })

    @Test fun sessionsPersistAsHashesAndRevokeIndependently() = runBlocking<Unit> {
        val auth = auth()
        val first = auth.issue("TV", 1)
        val second = auth.issue("Phone", 1)
        assertFalse(file.readText().contains(first.token))
        assertNotEquals(first.token, second.token)
        assertTrue(auth().isAuthorized(first.token))
        assertTrue(auth.isAuthorized(second.token))
        auth.revoke(auth.list(first.token).first { it.current }.id)
        assertFalse(auth.isAuthorized(first.token))
        assertTrue(auth.isAuthorized(second.token))
        auth.revokeAll()
        assertFalse(auth().isAuthorized(second.token))
    }
    @Test fun sessionsExpireAndLegacyTokensAreRejected() = runBlocking<Unit> {
        val auth = auth()
        assertFalse(auth.isAuthorized(null))
        assertFalse(auth.isAuthorized("a".repeat(48)))
        val token = auth.issue("Browser", 1).token
        now += Auth.SESSION_SECONDS * 1000L
        assertFalse(auth.isAuthorized(token))
        assertEquals(0, worker.requests, "invalid and expired sessions do not contact the Worker")
    }
    @Test fun epochChecksAreCachedForOneMinuteAndOutagesAreToleratedOnlyBriefly() = runBlocking<Unit> {
        val auth = auth()
        val token = auth.issue("TV", 1).token
        assertTrue(auth.isAuthorized(token))
        worker.epoch = 2
        assertTrue(auth.isAuthorized(token))
        assertEquals(1, worker.requests)
        now += 60_000
        assertFalse(auth.isAuthorized(token))
        val current = auth.issue("Phone", 2).token
        worker.offline = true
        assertTrue(auth.isAuthorized(current))
        now += 60_000
        assertTrue(auth.isAuthorized(current), "a short Worker outage keeps the last verified epoch")
        val before = worker.requests
        assertTrue(auth.isAuthorized(current))
        assertEquals(before, worker.requests, "retries are spaced a minute apart during an outage")
        now += Auth.OUTAGE_GRACE_SECONDS * 1000L - 60_000
        val long = auth.issue("TV 2", 2).token
        assertFailsWith<AuthFailure> { auth.isAuthorized(long) }
    }
    @Test fun outageBeforeAnyVerifiedEpochFailsClosed() = runBlocking<Unit> {
        val auth = auth()
        val token = auth.issue("TV", 1).token
        worker.offline = true
        assertFailsWith<AuthFailure> { auth.isAuthorized(token) }
    }
    @Test fun loopbackDetectionCoversTheWholeLoopbackRange() {
        for (a in listOf("127.0.0.1", "127.0.0.2", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1")) assertTrue(Auth.isLoopback(a), a)
        for (a in listOf("192.168.1.5", "10.0.0.1", "not-an-ip")) assertFalse(Auth.isLoopback(a), a)
    }
    @Test fun newLoginUpdatesCachedEpochWithoutAcceptingAnOlderEpoch() = runBlocking<Unit> {
        val auth = auth()
        auth.acceptEpoch(2)
        auth.acceptEpoch(1)
        assertTrue(auth.isAuthorized(auth.issue("Phone", 2).token))
        assertFalse(auth.isAuthorized(auth.issue("TV", 1).token))
    }
    @Test fun apiProxyAndSocketRequireLogin() {
        for (path in listOf("/api/providers", "/api/cast", "/proxy/t/x", "/api/auth/sessions", "/api/auth/logout", "/api/auth/pairing", "/api/auth/rotate")) assertTrue(Auth.needsToken(path))
        for (path in listOf("/", "/settings", "/api/auth/status", "/api/auth/login", "/api/auth/device", "/api/auth/device/poll")) assertFalse(Auth.needsToken(path))
    }
    @Test fun loopbackAlsoRequiresLoginAndCrossOriginRequestsAreRejected() = testApplication {
        val auth = auth()
        application {
            install(ContentNegotiation) { json() }
            install(Auth.plugin(auth))
            routing {
                authRoutes(auth)
                get("/api/providers") { call.respondText("[]") }
                get("/proxy/t/x/{name?}") { call.respondText("stream") }
                get("/api/cast") { call.respondText("socket") }
                get("/api/subtitle") { call.respondText("sub") }
                get("/api/downloads/{id}/file") { call.respondText("video") }
                get("/api/downloads") { call.respondText("list") }
            }
        }
        // mpv's own loopback requests carry a per-process secret, and only for the paths mpv actually fetches.
        assertEquals(HttpStatusCode.OK, client.get("/proxy/t/x") { header(Auth.INTERNAL_HEADER, Auth.INTERNAL_TOKEN) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/subtitle?id=1&internal=${Auth.INTERNAL_TOKEN}").status)
        // ffmpeg's ticket opens the one stream it was made for, and no other address under the same token.
        val ticket = StreamTickets.of("/proxy/t/x")
        assertEquals(HttpStatusCode.OK, client.get("/proxy/t/x?ticket=$ticket").status)
        // The name a tool sees after it is only for show.
        assertEquals(ticket, StreamTickets.of("/proxy/t/x/My film (2020).mkv"))
        assertEquals(HttpStatusCode.OK, client.get("/proxy/t/x/My%20film%20(2020).mkv?ticket=$ticket").status)
        for (other in listOf("/proxy/t/y", "/proxy/other/x", "/api/providers")) assertEquals(HttpStatusCode.Unauthorized, client.get("$other?ticket=$ticket").status, other)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/proxy/t/x?ticket=").status)
        // ... and a finished download's file, which the server's own player is handed as a link.
        assertEquals(HttpStatusCode.OK, client.get("/api/downloads/7/file") { header(Auth.INTERNAL_HEADER, Auth.INTERNAL_TOKEN) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads/7/file") { header(Auth.INTERNAL_HEADER, "wrong") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads/7/file").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads") { header(Auth.INTERNAL_HEADER, Auth.INTERNAL_TOKEN) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/downloads/7/file?x=/api/downloads/1/file/") { header(Auth.INTERNAL_HEADER, "") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/proxy/t/x") { header(Auth.INTERNAL_HEADER, "wrong") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/providers") { header(Auth.INTERNAL_HEADER, Auth.INTERNAL_TOKEN) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/providers?internal=${Auth.INTERNAL_TOKEN}").status)
        for (path in listOf("/api/providers", "/proxy/t/x", "/api/cast")) assertEquals(HttpStatusCode.Unauthorized, client.get(path).status)
        assertContains(client.get("/api/auth/status").bodyAsText(), "\"authed\":false")
        val token = auth.issue("Browser", 1).token
        assertEquals(HttpStatusCode.OK, client.get("/api/providers") { bearerAuth(token) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/proxy/t/x") { header(HttpHeaders.Cookie, "${Auth.COOKIE}=$token") }.status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/providers") { bearerAuth(token); header(HttpHeaders.Origin, "https://evil.example") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/providers") { header(HttpHeaders.Cookie, "cs_token=$token") }.status)
        // The browser extension: its own origin works with a Bearer token, never with the cookie alone.
        for (ext in listOf("chrome-extension://abcdef", "moz-extension://1234-5678")) {
            assertEquals(HttpStatusCode.OK, client.get("/api/providers") { bearerAuth(token); header(HttpHeaders.Origin, ext); header("Sec-Fetch-Site", "none") }.status)
            assertEquals(HttpStatusCode.Forbidden, client.get("/api/providers") { header(HttpHeaders.Cookie, "${Auth.COOKIE}=$token"); header(HttpHeaders.Origin, ext) }.status)
            assertEquals(HttpStatusCode.OK, client.get("/api/auth/status") { header(HttpHeaders.Origin, ext) }.status)
        }
        assertEquals(HttpStatusCode.OK, client.get("/api/providers") { bearerAuth(token); header("Sec-Fetch-Site", "cross-site") }.status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/providers") { header(HttpHeaders.Cookie, "${Auth.COOKIE}=$token"); header("Sec-Fetch-Site", "cross-site") }.status)
    }
    @Test fun browserRequestsMustUseAnExpectedHostToBlockDnsRebinding() = testApplication {
        val auth = Auth(file, WorkerBackend(worker), publicOrigin = "https://stream.example.org", clock = { now }, extraAllowedHosts = listOf("media.home.test", "*.lan.test"), machineHostname = "mybox")
        application {
            install(ContentNegotiation) { json() }
            install(Auth.plugin(auth))
            routing { get("/api/providers") { call.respondText("[]") }; for (p in listOf("/api/auth/status", "/api/auth/device", "/api/auth/device/poll")) get(p) { call.respondText("ok") } }
        }
        val token = auth.issue("Browser", 1).token
        // Browsers authenticate with the cookie; a Bearer header without Origin is never a web page, so it counts as the extension.
        suspend fun status(host: String, vararg browser: Pair<String, String>, bearer: Boolean = false) = client.get("/api/providers") {
            if (bearer) bearerAuth(token) else header(HttpHeaders.Cookie, "${Auth.COOKIE}=$token")
            header(HttpHeaders.Host, host); browser.forEach { (k, v) -> header(k, v) }
        }.status
        val fetch = "Sec-Fetch-Site" to "same-origin"
        // A rebinding page is same-origin to itself, with or without an Origin header.
        assertEquals(HttpStatusCode.Forbidden, status("evil.example:6969", fetch))
        assertEquals(HttpStatusCode.Forbidden, status("evil.example:6969", HttpHeaders.Origin to "http://evil.example:6969"))
        assertEquals(HttpStatusCode.Forbidden, status("localhost.evil.example", fetch))
        assertEquals(HttpStatusCode.Forbidden, status("lan.test", fetch))
        val body = client.get("/api/providers") { header(HttpHeaders.Cookie, "${Auth.COOKIE}=$token"); header(HttpHeaders.Host, "evil.example"); header("Sec-Fetch-Site", "same-origin") }.bodyAsText()
        assertContains(body, "CLOUDSTREAM_ALLOWED_HOSTS")
        for (host in listOf("127.0.0.1:6969", "192.168.1.20", "[::1]:6969", "[fe80::1]", "localhost:6969", "LOCALHOST", "app.localhost", "mybox", "MyBox.local:6969", "stream.example.org", "media.home.test:80", "a.lan.test", "x.y.LAN.test:6969")) {
            assertEquals(HttpStatusCode.OK, status(host, fetch), host)
        }
        assertEquals(HttpStatusCode.OK, status("stream.example.org", HttpHeaders.Origin to "https://stream.example.org"))
        // Behind a reverse proxy that rewrites Host, the configured public origin as Origin is enough; an unrelated Origin is not.
        assertEquals(HttpStatusCode.OK, status("cloudstream:6969", HttpHeaders.Origin to "https://stream.example.org"))
        assertEquals(HttpStatusCode.Forbidden, status("cloudstream:6969", HttpHeaders.Origin to "https://evil.example"))
        // X-Forwarded-Host is settable by a rebinding page (it's same-origin to the browser), so it never stands in for Host.
        assertEquals(HttpStatusCode.Forbidden, status("evil.example", fetch, "X-Forwarded-Host" to "localhost"))
        // Extension sign-in endpoints are public and exempt, even with Sec-Fetch-Site and no Origin or Bearer.
        for (path in listOf("/api/auth/status", "/api/auth/device", "/api/auth/device/poll")) {
            assertEquals(HttpStatusCode.OK, client.get(path) { header(HttpHeaders.Host, "evil.example"); header("Sec-Fetch-Site", "none") }.status, path)
        }
        // Native clients send neither header, so any Host works.
        assertEquals(HttpStatusCode.OK, status("evil.example:6969", bearer = true))
        // The extension is checked by its Bearer token instead.
        assertEquals(HttpStatusCode.OK, status("evil.example:6969", HttpHeaders.Origin to "chrome-extension://abcdef", "Sec-Fetch-Site" to "none", bearer = true))
    }
    @Test fun browserGetsOnlyACookieAndAndroidGetsItsOwnBearer() = testApplication {
        val auth = auth()
        application {
            install(ContentNegotiation) { json() }
            install(Auth.plugin(auth))
            install(StatusPages) { exception<AuthFailure> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) } }
            routing { authRoutes(auth) }
        }
        val credentials = """{"username":"owner","password":"long-password","deviceName":"Browser"}"""
        val web = client.post("/api/auth/login") { contentType(ContentType.Application.Json); setBody(credentials) }
        assertEquals(HttpStatusCode.OK, web.status)
        assertFalse(web.bodyAsText().contains("token"))
        assertContains(web.headers[HttpHeaders.SetCookie].orEmpty(), "HttpOnly")
        assertContains(web.headers[HttpHeaders.SetCookie].orEmpty(), "SameSite=Strict")
        val native = client.post("/api/auth/login?client=android") { contentType(ContentType.Application.Json); setBody(credentials) }
        val nativeToken = Json.parseToJsonElement(native.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
        assertTrue(auth.isAuthorized(nativeToken))
        assertEquals(HttpStatusCode.OK, client.post("/api/auth/logout") { bearerAuth(nativeToken) }.status)
        assertFalse(auth.isAuthorized(nativeToken))
    }
    @Test fun deviceExchangeCannotBeReplayed() = testApplication {
        val auth = auth()
        application {
            install(ContentNegotiation) { json() }; install(Auth.plugin(auth))
            install(StatusPages) { exception<AuthFailure> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) } }
            routing { authRoutes(auth) }
        }
        val response = client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"TV"}""") }
        assertContains(response.bodyAsText(), "ABC234")
        suspend fun poll() = client.post("/api/auth/device/poll?client=android") { contentType(ContentType.Application.Json); setBody("""{"deviceCode":"${"a".repeat(64)}"}""") }
        assertEquals(HttpStatusCode.OK, poll().status)
        assertEquals(HttpStatusCode.Gone, poll().status)
        assertEquals(1, auth.list(null).size)
    }
    @Test fun extensionDeviceSignInGetsABearerAndNoCookie() = testApplication {
        val auth = auth()
        application {
            install(ContentNegotiation) { json() }; install(Auth.plugin(auth))
            install(StatusPages) { exception<AuthFailure> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) } }
            routing { authRoutes(auth) }
        }
        val origin = "chrome-extension://abcdef"
        val start = client.post("/api/auth/device") { header(HttpHeaders.Origin, origin); contentType(ContentType.Application.Json); setBody("""{"deviceName":"Browser extension"}""") }
        assertEquals(HttpStatusCode.OK, start.status)
        val poll = client.post("/api/auth/device/poll?client=extension") { header(HttpHeaders.Origin, origin); contentType(ContentType.Application.Json); setBody("""{"deviceCode":"${"a".repeat(64)}"}""") }
        assertEquals(HttpStatusCode.OK, poll.status)
        assertEquals(null, poll.headers[HttpHeaders.SetCookie])
        val token = Json.parseToJsonElement(poll.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
        assertTrue(auth.isAuthorized(token))
        // Password login stays same-origin only.
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/auth/login") { header(HttpHeaders.Origin, origin); contentType(ContentType.Application.Json); setBody("{}") }.status)
    }
    @Test fun serviceSecretRequiresHttpsAndAWorkerOrigin() {
        assertFailsWith<IllegalArgumentException> { WorkerClient("http://auth.example", "a".repeat(32), "a", "a") }
        assertFailsWith<IllegalArgumentException> { WorkerClient("https://auth.example/untrusted", "a".repeat(32), "a", "a") }
    }
    @Test fun realWorkerHttpClientHandlesSimulationResponses() = runBlocking<Unit> {
        val url = System.getenv("AUTH_TEST_WORKER_URL")
        assumeTrue(url != null, "Run the local Postman simulation and set AUTH_TEST_WORKER_URL to exercise HTTP failures")
        val gateway = WorkerClient(url!!, "test-service-secret-at-least-32-characters", "server-a", "Home server", allowLocalHttp = true)
        assertEquals(1, gateway.request("login", mapOf("username" to "owner", "password" to "test-password-123"))["epoch"]!!.jsonPrimitive.int)
        assertEquals(401, assertFailsWith<AuthFailure> { gateway.request("login", mapOf("username" to "owner", "password" to "wrong")) }.status)
        for (username in listOf("unavailable", "html-error")) assertEquals(503, assertFailsWith<AuthFailure> { gateway.request("login", mapOf("username" to username)) }.status)
        val offline = WorkerClient("http://127.0.0.1:1", "a".repeat(32), "a", "a", allowLocalHttp = true)
        assertEquals(503, assertFailsWith<AuthFailure> { offline.request("epoch") }.status)
    }

    // ---- local mode: no Worker -------------------------------------------------------------------------------------

    private fun io.ktor.server.testing.ApplicationTestBuilder.serve(auth: Auth) = application {
        install(ContentNegotiation) { json() }; install(Auth.plugin(auth))
        install(StatusPages) { exception<AuthFailure> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) } }
        routing { authRoutes(auth); get("/api/providers") { call.respondText("[]") } }
    }
    private fun json(body: String) = Json.parseToJsonElement(body).jsonObject
    private fun jsonArray(body: String) = Json.parseToJsonElement(body).jsonArray

    @Test fun claimLinkWorksOnceAndOnlyWhileNobodyIsSignedIn() = runBlocking<Unit> {
        val auth = localAuth()
        assertTrue(auth.claimable())
        val code = auth.announceClaim()!!
        assertTrue(auth.isAuthorized(auth.claim(code, "Desktop").token))
        assertEquals(410, assertFailsWith<AuthFailure> { auth.claim(code, "Again") }.status)
        assertNull(auth.announceClaim(), "no link while someone is signed in")
        auth.revokeAll()
        val next = auth.announceClaim()!!
        assertEquals(410, assertFailsWith<AuthFailure> { auth.claim(code, "Old link") }.status)
        now += Auth.CLAIM_SECONDS * 1000L
        assertEquals(410, assertFailsWith<AuthFailure> { auth.claim(next, "Too late") }.status)
        auth.local!!.setPassword("a-long-password")
        assertFalse(auth.claimable(), "with a password set, the owner signs in with it instead")
        assertNull(auth.announceClaim())
        assertEquals(0, worker.requests)
    }

    @Test fun claimEndpointIssuesASession() = testApplication {
        val auth = localAuth()
        serve(auth)
        val status = json(client.get("/api/auth/status").bodyAsText())
        assertEquals("local", status["mode"]!!.jsonPrimitive.content)
        assertTrue(status["claimable"]!!.jsonPrimitive.boolean)
        val code = auth.announceClaim()!!
        assertEquals(HttpStatusCode.Gone, client.post("/api/auth/claim") { contentType(ContentType.Application.Json); setBody("""{"code":"${"b".repeat(64)}","deviceName":"Browser"}""") }.status)
        val claimed = client.post("/api/auth/claim") { contentType(ContentType.Application.Json); setBody("""{"code":"$code","deviceName":"Browser"}""") }
        assertEquals(HttpStatusCode.OK, claimed.status)
        assertContains(claimed.headers[HttpHeaders.SetCookie].orEmpty(), "HttpOnly")
        assertFalse(json(client.get("/api/auth/status").bodyAsText())["claimable"]!!.jsonPrimitive.boolean)
    }

    @Test fun localDeviceCodesAreApprovedFromASignedInDevice() = testApplication {
        val auth = localAuth()
        serve(auth)
        suspend fun start() = json(client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"Living room TV"}""") }.bodyAsText())
        suspend fun poll(code: String) = client.post("/api/auth/device/poll?client=android") { contentType(ContentType.Application.Json); setBody("""{"deviceCode":"$code"}""") }
        suspend fun approve(userCode: String, yes: Boolean, token: String?) = client.post("/api/auth/device/approve") {
            token?.let { bearerAuth(it) }; contentType(ContentType.Application.Json); setBody("""{"userCode":"$userCode","approve":$yes}""")
        }
        val grant = start()
        val userCode = grant["userCode"]!!.jsonPrimitive.content
        val deviceCode = grant["deviceCode"]!!.jsonPrimitive.content
        assertTrue(grant["verificationUri"]!!.jsonPrimitive.content.endsWith("/activate"))
        assertEquals("pending", json(poll(deviceCode).bodyAsText())["status"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.TooManyRequests, poll(deviceCode).status, "polling faster than the interval is refused")

        assertEquals(HttpStatusCode.Unauthorized, approve(userCode, true, null).status, "approving needs a signed-in device")
        val approver = auth.issue("Phone", 0).token
        val lookup = client.post("/api/auth/device/lookup") { bearerAuth(approver); contentType(ContentType.Application.Json); setBody("""{"userCode":"${userCode.lowercase().chunked(3).joinToString("-")}"}""") }
        val request = json(lookup.bodyAsText())
        assertEquals("Living room TV", request["deviceName"]!!.jsonPrimitive.content)
        assertTrue(request["address"]!!.jsonPrimitive.content.isNotEmpty(), "the approver sees where the request came from")
        assertEquals(HttpStatusCode.OK, approve(userCode, true, approver).status)
        assertEquals(HttpStatusCode.Gone, approve(userCode, true, approver).status, "a code is decided once")

        now += 5_000
        val approved = poll(deviceCode)
        assertEquals(HttpStatusCode.OK, approved.status)
        assertTrue(auth.isAuthorized(json(approved.bodyAsText())["token"]!!.jsonPrimitive.content))
        now += 5_000
        assertEquals(HttpStatusCode.Gone, poll(deviceCode).status, "an approval is consumed once")

        val declined = start()
        assertEquals(HttpStatusCode.OK, approve(declined["userCode"]!!.jsonPrimitive.content, false, approver).status)
        now += 5_000
        assertEquals(HttpStatusCode.Gone, poll(declined["deviceCode"]!!.jsonPrimitive.content).status)
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"Again"}""") }.status,
            "a declined address waits out the cooldown")
        now += LocalBackend.COOLDOWN_MS

        val expired = start()
        now += LocalBackend.TTL_MS
        assertEquals(HttpStatusCode.Gone, poll(expired["deviceCode"]!!.jsonPrimitive.content).status)
    }

    @Test fun pendingRequestsMustBeConfirmedByPickingTheRealCode() = testApplication {
        val auth = localAuth()
        serve(auth)
        suspend fun start(name: String = "Living room TV") = json(client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"$name"}""") }.bodyAsText())
        suspend fun poll(code: String) = client.post("/api/auth/device/poll?client=android") { contentType(ContentType.Application.Json); setBody("""{"deviceCode":"$code"}""") }
        suspend fun pending(token: String?) = client.get("/api/auth/device/pending") { token?.let { bearerAuth(it) } }
        suspend fun confirm(body: String, token: String) = client.post("/api/auth/device/confirm") { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body) }
        val approver = auth.issue("Phone", 0).token

        val first = start()
        val userCode = first["userCode"]!!.jsonPrimitive.content
        assertEquals(userCode, first["verificationUriComplete"]!!.jsonPrimitive.content.substringAfter("/activate?code="))
        assertTrue(first["verificationUriComplete"]!!.jsonPrimitive.content.startsWith(first["verificationUri"]!!.jsonPrimitive.content))
        assertEquals(HttpStatusCode.Unauthorized, pending(null).status)
        val list = jsonArray(pending(approver).bodyAsText())
        assertEquals(1, list.size)
        val entry = list[0].jsonObject
        val choices = entry["choices"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(3, choices.toSet().size)
        assertContains(choices, userCode)
        assertEquals("Living room TV", entry["deviceName"]!!.jsonPrimitive.content)
        assertEquals(choices, jsonArray(pending(approver).bodyAsText())[0].jsonObject["choices"]!!.jsonArray.map { it.jsonPrimitive.content }, "choices are stable")
        assertNotEquals(userCode, entry["id"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/auth/device/confirm") { contentType(ContentType.Application.Json); setBody("{}") }.status)

        val id = entry["id"]!!.jsonPrimitive.content
        val ok = confirm("""{"id":"$id","userCode":"$userCode"}""", approver)
        assertEquals(HttpStatusCode.OK, ok.status)
        assertEquals("Living room TV", json(ok.bodyAsText())["deviceName"]!!.jsonPrimitive.content)
        now += 5_000
        val approved = poll(first["deviceCode"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, approved.status)
        assertTrue(auth.isAuthorized(json(approved.bodyAsText())["token"]!!.jsonPrimitive.content))
        assertEquals(0, jsonArray(pending(approver).bodyAsText()).size)

        val second = start("Tablet")
        val wrong = jsonArray(pending(approver).bodyAsText())[0].jsonObject
        val decoy = wrong["choices"]!!.jsonArray.map { it.jsonPrimitive.content }.first { it != second["userCode"]!!.jsonPrimitive.content }
        val rejected = confirm("""{"id":"${wrong["id"]!!.jsonPrimitive.content}","userCode":"$decoy"}""", approver)
        assertEquals(HttpStatusCode.Gone, rejected.status)
        assertContains(rejected.bodyAsText(), "didn't match")
        now += 5_000
        assertEquals(HttpStatusCode.Gone, poll(second["deviceCode"]!!.jsonPrimitive.content).status)
        assertEquals(HttpStatusCode.Gone, confirm("""{"id":"${wrong["id"]!!.jsonPrimitive.content}","userCode":"${second["userCode"]!!.jsonPrimitive.content}"}""", approver).status, "a declined request can't be approved afterwards")
        now += LocalBackend.COOLDOWN_MS

        val third = start("Laptop")
        val thirdId = jsonArray(pending(approver).bodyAsText())[0].jsonObject["id"]!!.jsonPrimitive.content
        assertEquals(HttpStatusCode.OK, confirm("""{"id":"$thirdId","decline":true}""", approver).status)
        now += 5_000
        assertEquals(HttpStatusCode.Gone, poll(third["deviceCode"]!!.jsonPrimitive.content).status)
        assertEquals(HttpStatusCode.Gone, confirm("""{"id":"unknown","decline":true}""", approver).status)
    }

    @Test fun aDeclineDropsTheAddressesOtherRequestsAndStartsACooldown() = testApplication {
        val auth = localAuth()
        serve(auth)
        suspend fun start(name: String) = client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"$name"}""") }
        val approver = auth.issue("Phone", 0).token
        repeat(4) { assertEquals(HttpStatusCode.OK, start("Spam $it").status) }
        val first = jsonArray(client.get("/api/auth/device/pending") { bearerAuth(approver) }.bodyAsText())[0].jsonObject["id"]!!.jsonPrimitive.content
        assertEquals(HttpStatusCode.OK, client.post("/api/auth/device/confirm") { bearerAuth(approver); contentType(ContentType.Application.Json); setBody("""{"id":"$first","decline":true}""") }.status)
        assertEquals(0, jsonArray(client.get("/api/auth/device/pending") { bearerAuth(approver) }.bodyAsText()).size, "the address's other requests are declined too")
        assertEquals(HttpStatusCode.TooManyRequests, start("Spam again").status)
        now += LocalBackend.COOLDOWN_MS
        assertEquals(HttpStatusCode.OK, start("Later").status)
    }

    @Test fun declinesDoNotUseUpTheApprovalLimit() = testApplication {
        val auth = localAuth()
        serve(auth)
        val approver = auth.issue("Phone", 0).token
        repeat(12) {
            assertEquals(HttpStatusCode.OK, client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"Spam"}""") }.status)
            val id = jsonArray(client.get("/api/auth/device/pending") { bearerAuth(approver) }.bodyAsText())[0].jsonObject["id"]!!.jsonPrimitive.content
            assertEquals(HttpStatusCode.OK, client.post("/api/auth/device/confirm") { bearerAuth(approver); contentType(ContentType.Application.Json); setBody("""{"id":"$id","decline":true}""") }.status)
            now += LocalBackend.COOLDOWN_MS
        }
        val tv = json(client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"TV"}""") }.bodyAsText())
        val ok = client.post("/api/auth/device/approve") { bearerAuth(approver); contentType(ContentType.Application.Json); setBody("""{"userCode":"${tv["userCode"]!!.jsonPrimitive.content}","approve":true}""") }
        assertEquals(HttpStatusCode.OK, ok.status, "twelve declines in a row still leave the approver able to approve")
    }

    @Test fun pendingListsNewestFirst() = testApplication {
        val auth = localAuth()
        serve(auth)
        for (name in listOf("One", "Two")) client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"$name"}""") }
        val list = jsonArray(client.get("/api/auth/device/pending") { bearerAuth(auth.issue("Phone", 0).token) }.bodyAsText())
        assertEquals(listOf("Two", "One"), list.map { it.jsonObject["deviceName"]!!.jsonPrimitive.content })
    }

    @Test fun terminalQrRendersMultipleLines() {
        val qr = assertNotNull(desktop.auth.TerminalQr.render("http://192.168.1.2:6969/#claim=abc"))
        assertTrue(qr.lines().size > 10)
        assertTrue(qr.any { it == '█' || it == '▀' || it == '▄' })
    }

    @Test fun passwordIsOptionalAndChangingItSignsOtherDevicesOut() = testApplication {
        val auth = localAuth()
        serve(auth)
        suspend fun login(password: String) = client.post("/api/auth/login?client=android") { contentType(ContentType.Application.Json); setBody("""{"password":"$password","deviceName":"Laptop"}""") }
        suspend fun change(token: String, body: String) = client.put("/api/auth/password") { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body) }
        assertEquals(HttpStatusCode.Unauthorized, login("a-long-password").status, "no password set yet")

        val desktop = auth.issue("Desktop", 0).token
        val tv = auth.issue("TV", 0).token
        assertEquals(HttpStatusCode.BadRequest, change(desktop, """{"password":"short"}""").status)
        assertEquals(HttpStatusCode.OK, change(desktop, """{"password":"a-long-password"}""").status)
        assertTrue(auth.isAuthorized(desktop))
        assertFalse(auth.isAuthorized(tv), "other devices sign in again after a password change")
        assertTrue(json(client.get("/api/auth/status").bodyAsText())["passwordSet"]!!.jsonPrimitive.boolean)

        assertEquals(HttpStatusCode.Unauthorized, login("wrong-password!").status)
        val ok = login("a-long-password")
        assertEquals(HttpStatusCode.OK, ok.status)
        assertTrue(auth.isAuthorized(json(ok.bodyAsText())["token"]!!.jsonPrimitive.content))

        assertEquals(HttpStatusCode.BadRequest, change(desktop, """{"password":"another-long-one"}""").status, "changing needs the current password")
        assertEquals(HttpStatusCode.Unauthorized, change(desktop, """{"currentPassword":"nope-nope-nope","password":"another-long-one"}""").status)
        assertEquals(HttpStatusCode.OK, change(desktop, """{"currentPassword":"a-long-password","password":"another-long-one"}""").status)
        assertTrue(File(file.parentFile, "owner.json").readText().let { !it.contains("another-long-one") })
    }

    @Test fun localOnlyEndpointsAreUnavailableInWorkerMode() = testApplication {
        val auth = auth()
        serve(auth)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/auth/claim") { contentType(ContentType.Application.Json); setBody("""{"code":"${"a".repeat(64)}","deviceName":"x"}""") }.status)
        assertEquals("worker", json(client.get("/api/auth/status").bodyAsText())["mode"]!!.jsonPrimitive.content)
        val token = auth.issue("Phone", 1).token
        assertEquals(HttpStatusCode.NotFound, client.get("/api/auth/device/pending") { bearerAuth(token) }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/auth/device/confirm") { bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"id":"x","decline":true}""") }.status)
        val started = json(client.post("/api/auth/device") { contentType(ContentType.Application.Json); setBody("""{"deviceName":"TV"}""") }.bodyAsText())
        assertTrue(started["verificationUriComplete"].let { it == null || it is JsonNull })
    }

    @Test fun switchingModesSignsEveryoneOut() = runBlocking<Unit> {
        val token = auth().issue("TV", 1).token
        assertTrue(auth().isAuthorized(token))
        val local = localAuth()
        assertFalse(local.isAuthorized(token), "a Worker session must not survive into local mode")
        val localToken = local.issue("Desktop", 0).token
        assertFalse(auth().isAuthorized(localToken))
    }

    @Test fun sessionFilesFromBeforeLocalModeLoadAsWorkerSessions() = runBlocking<Unit> {
        val token = auth().issue("TV", 1).token
        val sessions = json(file.readText())["sessions"]!!
        file.writeText(sessions.toString())
        assertTrue(auth().isAuthorized(token))
        assertFalse(localAuth().isAuthorized(token))
    }
}
