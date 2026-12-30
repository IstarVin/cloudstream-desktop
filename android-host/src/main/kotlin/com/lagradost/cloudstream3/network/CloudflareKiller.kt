package com.lagradost.cloudstream3.network

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.api.getContext
import desktop.plugins.Slots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Plugins link to this name and these members. When a site answers with a Cloudflare check, the page is opened in a WebView nobody
 * sees until the check passes and sets `cf_clearance`. The request is then repeated with the cookies and that WebView's user
 * agent. It is repeated on the same chain: a new call would need another of the few connections a host gets, and with all of
 * them waiting here it would never start.
 */
class CloudflareKiller : Interceptor {
    val savedCookies: MutableMap<String, Map<String, String>> = clearances

    fun getCookieHeaders(url: String): Headers = buildMap {
        WebViewResolver.webViewUserAgent?.let { put("user-agent", it) }
        URI(url).host?.let { savedCookies[it] }?.let { put("cookie", header(it)) }
    }.toHeaders()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val used = savedCookies[request.url.host]
        var response = chain.proceed(if (used == null) request else request.with(used, chain.cookieJar))
        // Twice, because the first clearance can be one the WebView still had from days ago.
        repeat(2) {
            if (!isChallenge(response)) return response
            // A redirect may have led to another host than the one asked for, so what counts is what was sent there.
            val refused = response.request.header("Cookie")?.let { parseCookieMap(it)[CLEARANCE] }
            val cookies = try {
                runBlocking { pass(response.request.url, refused) }
            } catch (e: Throwable) {
                response.close()
                throw e
            } ?: return response
            val again = response.request.with(cookies, chain.cookieJar)
            response.close()
            response = chain.proceed(again)
        }
        return response
    }

    private fun Request.with(cookies: Map<String, String>, jar: CookieJar): Request {
        keepIn(jar, cookies)
        // The request's own cookies win, but for the clearance.
        val all = cookies + parseCookieMap(header("Cookie").orEmpty()) + cookies.filterKeys { it == CLEARANCE }
        return newBuilder().header("Cookie", header(all)).apply { WebViewResolver.webViewUserAgent?.let { header("User-Agent", it) } }.build()
    }

    /** Once the client's cookie jar holds a cookie for a page, OkHttp sends the jar's cookies only: then it has to have these too. */
    private fun Request.keepIn(jar: CookieJar, cookies: Map<String, String>) {
        val held = jar.loadForRequest(url).associate { it.name to it.value }
        if (held.isEmpty()) return
        val missing = cookies.filter { (name, value) -> if (name == CLEARANCE) held[name] != value else name !in held }
        if (missing.isNotEmpty()) jar.saveFromResponse(url, missing.map { (name, value) ->
            Cookie.Builder().name(name).value(value).hostOnlyDomain(url.host).apply { if (isHttps) secure() }.build()
        })
    }

    companion object {
        private val log = LoggerFactory.getLogger(CloudflareKiller::class.java)
        private const val CLEARANCE = "cf_clearance"
        private const val TIMEOUT_MS = 45_000L
        private val clearances = ConcurrentHashMap<String, Map<String, String>>()
        private val passing = ConcurrentHashMap<String, Mutex>()
        /** A search can meet the checks of many sites at once, and each page is a browser's work. Most pass within seconds. */
        private val pages = Slots(2, 15_000)
        /** When a host's last check gave up. */
        private val failed = ConcurrentHashMap<String, Long>()

        fun parseCookieMap(cookie: String): Map<String, String> = cookie.split(";").mapNotNull {
            val parts = it.split("=", limit = 2)
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }.toMap()

        private fun header(cookies: Map<String, String>) = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

        private fun isChallenge(r: Response): Boolean {
            if (r.header("cf-mitigated").equals("challenge", ignoreCase = true)) return true
            if (r.code != 403 && r.code != 503 || r.header("Server")?.startsWith("cloudflare", ignoreCase = true) != true) return false
            val html = r.peekBody(64 * 1024).string()
            return listOf("/cdn-cgi/challenge-platform/", "_cf_chl_opt", "challenge-form").any { it in html }
        }

        /** One WebView per host at a time; whoever waited for it takes its outcome. Null when the check didn't pass. */
        private suspend fun pass(url: HttpUrl, refused: String?): Map<String, String>? {
            val asked = System.nanoTime()
            return passing.getOrPut(url.host) { Mutex() }.withLock {
                clearances[url.host]?.takeIf { it[CLEARANCE] != refused }?.let { return@withLock it }
                failed[url.host]?.takeIf { it > asked }?.let { return@withLock null }
                val started = System.nanoTime()
                val cookies = pages.use { withContext(Dispatchers.Main) { open(url.toString(), refused) } }
                log.info("The check of {} {} after {} s", url.host, if (cookies == null) "didn't pass" else "passed", (System.nanoTime() - started) / 1_000_000_000)
                if (cookies == null) failed[url.host] = System.nanoTime() else clearances[url.host] = cookies
                cookies
            }
        }

        @SuppressLint("SetJavaScriptEnabled")
        private suspend fun open(url: String, refused: String?): Map<String, String>? {
            val web = try {
                WebView(getContext() as Context)
            } catch (e: Exception) {
                throw IOException("This site has a browser check, and Android System WebView is missing or turned off on this device", e)
            }
            try {
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                WebViewResolver.webViewUserAgent = web.settings.userAgentString
                var gone = false
                web.webViewClient = object : WebViewClient() {
                    /** The page runs in a process of its own, which a device short of memory may end. Unless this says it's dealt with, the app ends too. */
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        gone = true
                        return true
                    }
                }
                // A view that isn't on the screen has no size, and a check that measures its page would see that.
                web.layout(0, 0, 1080, 1920)
                web.loadUrl(url)
                return withTimeoutOrNull(TIMEOUT_MS) {
                    var found: Map<String, String>?
                    do {
                        delay(200)
                        if (gone) throw IOException("The browser check was cut off, probably because the device is short of memory")
                        found = CookieManager.getInstance().getCookie(url)?.let(::parseCookieMap)?.takeIf { it[CLEARANCE] != null && it[CLEARANCE] != refused }
                    } while (found == null)
                    found
                }
            } finally {
                web.destroy()
            }
        }
    }
}
