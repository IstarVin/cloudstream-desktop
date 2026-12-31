package com.lagradost.cloudstream3.network

import desktop.cdp.Chromium
import desktop.cdp.Clearances
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.URI

/**
 * The app's CloudflareKiller (same class name and public members), solving challenges in Chromium.
 *
 * A saved clearance is replayed with Chromium's user agent. When a response is a challenge, the check is solved in a
 * Chromium tab and the request retried with the cookies it earned; if a replayed clearance is refused, it is solved
 * again once. Where the browser gets in but plain HTTP still doesn't, the request is sent by the browser itself. Where
 * neither gets in with a clearance just earned, the host's check is left alone for a while. Unlike
 * the app's, it never sends a second request through OkHttp from inside the interceptor, so it can't deadlock OkHttp's
 * per-host slots. If the check can't be passed, the challenge response is returned as is, as the app does, and the
 * check is listed for a manual solve.
 */
class CloudflareKiller : Interceptor {
    /** Shared by every instance and saved to disk (see [Clearances]). */
    val savedCookies: MutableMap<String, Map<String, String>> = Clearances.hosts

    fun getCookieHeaders(url: String): Headers = headers(savedCookies[URI(url).host].orEmpty())

    override fun intercept(chain: Interceptor.Chain): Response = Exchange(chain).run()

    /** One intercepted call: the request, sent again each time a check in its way has been passed. */
    private inner class Exchange(private val chain: Interceptor.Chain) {
        private val first = chain.request()
        private val client = clientOf(chain.call())

        /** A streaming body can be sent only once: plain HTTP gets it, and its answer stands. */
        private val repeatable = first.body?.let { !it.isOneShot() && !it.isDuplex() } ?: true

        /** Hosts another solve can't help this call with, and those it has sent a saved clearance to. */
        private val solved = HashSet<String>()
        private val replayed = HashSet<String>()

        fun run(): Response {
            var response = send(first)
            // More than once, because a redirect can lead on to another host with a check of its own.
            while (repeatable && isChallenge(response)) response = retry(response) ?: break
            return response
        }

        private fun send(request: Request): Response {
            val host = request.url.host
            if (repeatable && Chromium.isBrowserOnly(host)) {
                throughBrowser(request)?.let { return it }
                // The browser gets in, just not with this request (a file too large to pass on, say).
                solved += host
            }
            return savedCookies[host]?.let { replay(request, it) } ?: chain.proceed(request)
        }

        /** Sends [request] over plain HTTP with the [saved] clearance, and notes if that is what got it past the check. */
        private fun replay(request: Request, saved: Map<String, String>): Response {
            val host = request.url.host
            val response = chain.proceed(withClearance(request, saved))
            if (saved[Chromium.CLEARANCE]?.let { Chromium.isUnproven(host, it) } == true && !challengedBy(host, response)) Chromium.passed(host)
            return response
        }

        /** Whether [response] is a check of [host]'s own, not one of a host it redirected to. */
        private fun challengedBy(host: String, response: Response) = response.request.url.host == host && isChallenge(response)

        /**
         * Gets [challenge]'s request past the check. Null if it can't be: [challenge] is then still open, so that its
         * original status, headers and body are preserved without another network request.
         */
        private fun retry(challenge: Response): Response? {
            // After a redirect this is another host than the call was made to, with cookies meant for that one.
            val request = challenge.request.newBuilder().apply {
                first.header("Cookie")?.let { header("Cookie", it) } ?: removeHeader("Cookie")
            }.build()
            val host = request.url.host
            val saved = savedCookies[host]
            val sent = parseCookieMap(challenge.request.header("Cookie").orEmpty())[Chromium.CLEARANCE]
            if (saved != null && saved[Chromium.CLEARANCE] != sent && replayed.add(host)) {
                challenge.close()
                return replay(request, saved)
            }
            if (!solved.add(host)) return null
            // Another request's solve earned it and that request didn't wait to use it: this is its first try, not a stale one.
            if (sent != null && sent == saved?.get(Chromium.CLEARANCE) && Chromium.isUnproven(host, sent)) return pastRefusal(request, challenge)
            val result = try {
                runBlocking { Chromium.solveCloudflare(request.url.toString(), saved) { chain.call().isCanceled() } }
            } catch (e: Exception) {
                challenge.close()
                throw e
            }
            return when (result) {
                is Chromium.CheckResult.Cleared -> {
                    challenge.close()
                    val replay = replay(request, result.cookies)
                    if (challengedBy(host, replay)) pastRefusal(request, replay) ?: replay else replay
                }
                Chromium.CheckResult.BrowserOnly -> pastRefusal(request, challenge)
                Chromium.CheckResult.Refused, Chromium.CheckResult.Unsolved -> null
            }
        }

        /**
         * The browser's own answer to [request], for which plain HTTP got [challenge] although the check had just been
         * passed: the pass may only count on the browser's own connection. Null if the browser gets no further; then
         * [challenge] is still open, and the host is left alone for a while.
         */
        private fun pastRefusal(request: Request, challenge: Response): Response? {
            val host = request.url.host
            val answer = throughBrowser(request)
            if (answer == null) {
                // Not an answer about the check (a file too large to pass on, say), but plain HTTP is no way in either.
                if (!chain.call().isCanceled()) Chromium.setBrowserOnly(host)
                return null
            }
            if (challengedBy(host, answer)) {
                answer.close()
                Chromium.refused(host)
                return null
            }
            Chromium.passed(host)
            Chromium.setBrowserOnly(host)
            challenge.close()
            return answer
        }

        /** The browser's answer to [request], with redirects followed if the client follows them. Null if it has none. */
        private fun throughBrowser(request: Request): Response? {
            var at = request
            repeat(MAX_REDIRECTS) {
                val response = fetch(at) ?: return null
                if (client?.followRedirects == false) return response
                val next = redirect(at, response) ?: return response
                if (next.url.host != request.url.host && !Chromium.isBrowserOnly(next.url.host)) return send(next)
                at = next
            }
            return null
        }

        private fun fetch(request: Request): Response? {
            // OkHttp fills and reads a client's cookie jar on its own way to the network, which this request doesn't take.
            val jar = client?.cookieJar
            val cookies = parseCookieMap(request.header("Cookie").orEmpty()) +
                jar?.loadForRequest(request.url).orEmpty().associate { it.name to it.value }
            val sent = request.newBuilder().apply { if (cookies.isNotEmpty()) header("Cookie", cookieHeader(cookies)) }.build()
            val response = runBlocking { Chromium.fetch(sent) { chain.call().isCanceled() } } ?: return null
            Cookie.parseAll(request.url, response.headers).let { if (it.isNotEmpty()) jar?.saveFromResponse(request.url, it) }
            return response.newBuilder().request(request).build()
        }

        /** The request [response] redirects [request] to, by OkHttp's rules. Null if it isn't a redirect to follow. */
        private fun redirect(request: Request, response: Response): Request? {
            if (!response.isRedirect) return null
            val url = response.header("Location")?.let(request.url::resolve) ?: return null
            return request.newBuilder().url(url).apply {
                if (response.code != 307 && response.code != 308 && request.method != "HEAD") {
                    method("GET", null)
                    removeHeader("Content-Type")
                }
                if (url.host != request.url.host) removeHeader("Authorization")
            }.build()
        }

        private fun withClearance(request: Request, saved: Map<String, String>): Request {
            // The cookies saved with a clearance are older than the ones the plugin sends itself, except the clearance.
            val clearance = saved.filterKeys { it == Chromium.CLEARANCE }
            val all = saved + parseCookieMap(request.header("Cookie").orEmpty()) + clearance
            keepInJar(request, saved)
            return request.newBuilder().apply {
                header("Cookie", cookieHeader(all))
                WebViewResolver.webViewUserAgent?.let { header("User-Agent", it) }
            }.build()
        }

        /**
         * OkHttp replaces the Cookie header with its cookie jar's cookies as soon as the jar holds one for the URL
         * (filecrypt's PHPSESSID), which would drop the clearance: then the jar has to hold it as well.
         */
        private fun keepInJar(request: Request, saved: Map<String, String>) {
            val jar = client?.cookieJar ?: return
            val held = jar.loadForRequest(request.url).associate { it.name to it.value }
            if (held.isEmpty()) return
            val missing = saved.filter { (name, value) -> if (name == Chromium.CLEARANCE) held[name] != value else name !in held }
            if (missing.isEmpty()) return
            jar.saveFromResponse(request.url, missing.map { (name, value) ->
                Cookie.Builder().name(name).value(value).hostOnlyDomain(request.url.host)
                    .apply { if (request.isHttps) secure() }.build()
            })
        }
    }

    private fun headers(cookies: Map<String, String>): Headers = buildMap {
        WebViewResolver.webViewUserAgent?.let { put("user-agent", it) }
        if (cookies.isNotEmpty()) put("cookie", cookieHeader(cookies))
    }.toHeaders()

    companion object {
        const val TAG = "CloudflareKiller"
        private const val MAX_REDIRECTS = 10
        private val ERROR_CODES = listOf(403, 503)
        private val CLOUDFLARE_SERVERS = listOf("cloudflare-nginx", "cloudflare")

        fun parseCookieMap(cookie: String): Map<String, String> =
            cookie.split(";").mapNotNull {
                val split = it.split("=", limit = 2)
                if (split.size == 2) split[0].trim() to split[1].trim() else null
            }.toMap()

        private fun cookieHeader(cookies: Map<String, String>) = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

        /** The client behind [call], which a chain doesn't offer. Null if OkHttp ever hides it: its jar is then not known. */
        private fun clientOf(call: Call): OkHttpClient? =
            runCatching { call.javaClass.getMethod("getClient").invoke(call) as OkHttpClient }.getOrNull()

        fun isChallenge(response: Response): Boolean {
            // Cloudflare's explicit signal is independent of the response status.
            if (response.header("cf-mitigated")?.trim().equals("challenge", ignoreCase = true)) return true
            if (response.code !in ERROR_CODES ||
                response.header("Server")?.lowercase() !in CLOUDFLARE_SERVERS) return false
            // Older challenges lack cf-mitigated. A CDN server header alone also occurs on origin errors.
            val type = response.header("Content-Type").orEmpty()
            if (type.isNotEmpty() && !type.contains("text/html", ignoreCase = true)) return false
            val html = response.peekBody(64 * 1024).string()
            return listOf("/cdn-cgi/challenge-platform/", "_cf_chl_opt", "cf-chl-", "challenge-form")
                .any { html.contains(it, ignoreCase = true) }
        }
    }
}
