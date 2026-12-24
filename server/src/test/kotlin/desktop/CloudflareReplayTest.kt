package desktop

import com.lagradost.cloudstream3.network.CloudflareKiller
import desktop.cdp.Chromium
import desktop.cdp.Clearances
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Which cookies a replayed clearance is sent with. No browser needed. */
class CloudflareReplayTest {
    private val host = "127.0.0.1"
    private val received = CopyOnWriteArrayList<Map<String, String>>()

    @BeforeTest
    fun forget() {
        Chromium.forget(host)
    }

    @AfterTest
    fun cleanUp() = forget()

    private fun server() = LocalServer { ex ->
        received += CloudflareKiller.parseCookieMap(ex.requestHeaders.getFirst("Cookie").orEmpty())
        val session = if (ex.requestURI.path == "/login") mapOf("Set-Cookie" to "PHPSESSID=mine; path=/") else emptyMap()
        ex.respond(200, "ok", headers = session)
    }

    private fun OkHttpClient.get(url: String, cookie: String? = null) =
        newCall(Request.Builder().url(url).apply { cookie?.let { header("Cookie", it) } }.build()).execute().close()

    /**
     * OkHttp replaces a request's Cookie header with its cookie jar's cookies as soon as the jar holds one for the URL.
     * MkvDrama's client has such a jar: once filecrypt had set PHPSESSID, every request lost its clearance and was
     * challenged again.
     */
    @Test
    fun aClientsCookieJarDoesNotHideTheClearance() {
        val jar = object : CookieJar {
            val held = mutableListOf<Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                cookies.forEach { c -> held.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }; held += c }
            }
            override fun loadForRequest(url: HttpUrl) = held.filter { it.matches(url) }
        }
        server().use { server ->
            Clearances.hosts[host] = mapOf("cf_clearance" to "first", "lang" to "en")
            val client = OkHttpClient.Builder().cookieJar(jar).addInterceptor(CloudflareKiller()).build()
            client.get("${server.url}/login")
            client.get("${server.url}/page")
            assertEquals(mapOf("cf_clearance" to "first", "lang" to "en", "PHPSESSID" to "mine"), received.last())

            Clearances.hosts[host] = mapOf("cf_clearance" to "renewed")
            client.get("${server.url}/page")
            assertEquals("renewed", received.last()["cf_clearance"], "a renewed clearance replaces the one in the jar")
            assertEquals("mine", received.last()["PHPSESSID"])
        }
    }

    /** They are session cookies, as good as a password while they last. */
    @Test
    fun onlyTheOwnerCanReadTheSavedCookies() {
        val file = File(createTempDirectory().toFile(), "clearances.json")
        Clearances.load(file)
        Clearances.hosts[host] = mapOf("cf_clearance" to "secret")
        assertContains(file.readText(), "secret")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
    }

    /** As in the app: the cookies saved with a clearance are older than those the plugin sends itself. */
    @Test
    fun theRequestsOwnCookiesWinExceptForTheClearance() {
        server().use { server ->
            Clearances.hosts[host] = mapOf("cf_clearance" to "current", "session" to "from the solve", "extra" to "1")
            val client = OkHttpClient.Builder().addInterceptor(CloudflareKiller()).build()
            client.get("${server.url}/page", cookie = "session=the plugin's; cf_clearance=old")
            assertEquals(mapOf("cf_clearance" to "current", "session" to "the plugin's", "extra" to "1"), received.last())
        }
    }
}
