package desktop.cdp

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.Base64

/**
 * Sends a request from the browser instead of from OkHttp, for a site that lets only the browser in: one that never
 * gives it a clearance to replay, or that ties the clearance to the browser's own connection.
 *
 * The request is a `fetch()` on a blank page at its own origin, so it is same-origin (no CORS) and carries the browser's
 * cookies for the site. That page is answered here and never asked of the site, so nothing else of the site loads or
 * runs. Both directions pass through CDP's Fetch domain: outgoing to set the headers page script may not (`Referer`),
 * incoming for the real status and headers, and for redirects, which `fetch()` hides.
 */
internal object BrowserFetch {
    private const val TIMEOUT_MS = 30_000L

    /** Anything larger is a file, not a page or an API's answer, and would sit in memory several times over. */
    private const val MAX_BODY = 32L * 1024 * 1024

    /** The browser's own business; a plugin's value would contradict the rest of what the browser sends. */
    private val BROWSER_HEADERS =
        setOf("user-agent", "cookie", "host", "connection", "content-length", "accept-encoding", "transfer-encoding")

    /** The browser has its own, issued to it. */
    private val CLOUDFLARE_COOKIES = setOf(Chromium.CLEARANCE, "__cf_bm", "_cfuvid")

    /** These described the body on the wire; it arrives here decoded. */
    private val WIRE_HEADERS = setOf("content-encoding", "content-length", "transfer-encoding")

    /** The site's answer to [request], a redirect included. Null if there is none or it is too large. */
    suspend fun send(tab: Chromium.Tab, request: Request): Response? {
        setCookies(tab, request)
        tab.send("Fetch.enable", buildJsonObject {
            putJsonArray("patterns") {
                for (stage in listOf("Request", "Response")) add(buildJsonObject { put("urlPattern", "*"); put("requestStage", stage) })
            }
        })
        return withTimeoutOrNull(TIMEOUT_MS) {
            coroutineScope {
                val page = launch {
                    tab.navigate(request.url.resolve("/").toString())
                    tab.evaluate(script(request))
                }
                try {
                    answer(tab, request)
                } finally {
                    page.cancel()
                }
            }
        }
    }

    private suspend fun answer(tab: Chromium.Tab, request: Request): Response? {
        // Set-Cookie is only in the raw headers, which the Network domain reports before the response pauses.
        val raw = HashMap<String?, JsonObject>()
        while (true) {
            val e = tab.next(TIMEOUT_MS) ?: return null
            if (e === Chromium.Tab.CLOSED) return null
            val p = e.params
            if (e.method == "Network.responseReceivedExtraInfo") p["headers"]?.jsonObject?.let { raw[p.text("requestId")] = it }
            if (e.method != "Fetch.requestPaused") continue
            val id = p.text("requestId") ?: continue
            when {
                p.text("resourceType") == "Document" -> tab.send("Fetch.fulfillRequest", buildJsonObject {
                    put("requestId", id)
                    put("responseCode", 200)
                    putJsonArray("responseHeaders") { add(header("Content-Type", "text/html")) }
                    put("body", "")
                })
                // The blank page's favicon.
                p.text("resourceType") !in setOf("XHR", "Fetch") -> tab.send("Fetch.failRequest", buildJsonObject {
                    put("requestId", id)
                    put("errorReason", "Aborted")
                })
                p.text("responseErrorReason") != null -> return null
                "responseStatusCode" in p -> return response(tab, request, p, raw[p.text("networkId")])
                else -> tab.send("Fetch.continueRequest", buildJsonObject {
                    put("requestId", id)
                    put("headers", headers(request, p["request"]!!.jsonObject["headers"]!!.jsonObject))
                })
            }
        }
    }

    private suspend fun response(tab: Chromium.Tab, request: Request, paused: JsonObject, raw: JsonObject?): Response? {
        val code = paused["responseStatusCode"]?.jsonPrimitive?.intOrNull ?: return null
        val headers = Headers.Builder().apply {
            val all = raw?.flatMap { (name, values) -> values.jsonPrimitive.content.split('\n').map { name to it } }
                ?: (paused["responseHeaders"] as? JsonArray).orEmpty().map { it.jsonObject.run { text("name")!! to text("value").orEmpty() } }
            all.forEach { (name, value) -> runCatching { addUnsafeNonAscii(name, value.trim()) } }
        }.build()
        if ((headers["Content-Length"]?.toLongOrNull() ?: 0) > MAX_BODY) return null

        val hasBody = request.method != "HEAD" && code !in setOf(204, 205, 304) && !(code in 300..399 && headers["Location"] != null)
        val body = if (!hasBody) ByteArray(0) else {
            val r = tab.send("Fetch.getResponseBody", buildJsonObject { put("requestId", paused.text("requestId")) })
            val text = r.text("body").orEmpty()
            if (r["base64Encoded"]?.jsonPrimitive?.booleanOrNull == true) Base64.getDecoder().decode(text) else text.toByteArray()
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(paused.text("responseStatusText").orEmpty())
            .headers(headers.newBuilder().apply { WIRE_HEADERS.forEach { removeAll(it) } }.build())
            .body(body.toResponseBody(headers["Content-Type"]?.toMediaTypeOrNull()))
            .build()
    }

    /** What the browser is about to send, with the plugin's own headers put in place of (or next to) them. */
    private fun headers(request: Request, browser: JsonObject): JsonArray {
        val own = request.headers.filter { (name, _) -> name.lowercase() !in BROWSER_HEADERS && !name.startsWith("sec-", true) }.toMutableList()
        request.body?.contentType()?.let { type ->
            own.removeAll { it.first.equals("Content-Type", true) }
            own += "Content-Type" to type.toString()
        }
        val replaced = own.map { it.first.lowercase() }.toSet()
        return buildJsonArray {
            browser.forEach { (name, value) -> if (name.lowercase() !in replaced) add(header(name, value.jsonPrimitive.content)) }
            own.forEach { (name, value) -> add(header(name, value)) }
        }
    }

    /** Puts the plugin's cookies in the browser's jar: a `Cookie` header set by hand wouldn't be sent. */
    private suspend fun setCookies(tab: Chromium.Tab, request: Request) {
        val url = request.url.toString()
        val held = Chromium.cookies(url)
        val cookies = request.header("Cookie").orEmpty().split(';')
            .mapNotNull { c -> c.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
            .filter { (name, value) -> name !in CLOUDFLARE_COOKIES && held[name] != value }
        if (cookies.isEmpty()) return
        tab.send("Network.setCookies", buildJsonObject {
            putJsonArray("cookies") {
                cookies.forEach { (name, value) -> add(buildJsonObject { put("name", name); put("value", value); put("url", url) }) }
            }
        })
    }

    /** Redirects come back instead of being followed: they may lead to a host this page can't read. */
    private fun script(request: Request): String {
        val body = request.body?.let { b ->
            val bytes = Buffer().also { b.writeTo(it) }.readByteArray()
            ",body:Uint8Array.from(atob('${Base64.getEncoder().encodeToString(bytes)}'),c=>c.charCodeAt(0))"
        }.orEmpty()
        return "fetch(${js(request.url.toString())},{method:${js(request.method)},credentials:'include',cache:'no-store'," +
            "redirect:'manual',referrerPolicy:'no-referrer'$body}).catch(()=>{});0"
    }

    private fun js(s: String) = JsonPrimitive(s).toString()
    private fun header(name: String, value: String) = buildJsonObject { put("name", name); put("value", value) }
    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull
}
