package desktop.links

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import desktop.api.ClearKeyDto
import desktop.api.NotFound
import desktop.api.StreamDto
import desktop.api.SubtitleFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.URI

/**
 * [headers] a plugin gave for [url], without those that were only right in the request it copied them from (often a browser's):
 * - `Accept-Encoding`: OkHttp and ffmpeg unpack only what they asked for themselves, so a host taking it up sends what nobody reads.
 * - `Range`: players set their own, and ffmpeg can't seek past one it is given.
 * - `Host` when it only repeats the one in [url]: segments and redirects can be elsewhere. Another name is there on purpose.
 */
internal fun lastingHeaders(url: String, headers: Map<String, String>): Map<String, String> {
    val own = url.toHttpUrlOrNull()?.let { setOf(it.host, "${it.host}:${it.port}") }.orEmpty()
    return headers.filterNot { (name, value) ->
        name.equals("Accept-Encoding", true) || name.equals("Range", true) || name.equals("Host", true) && value.trim().lowercase() in own
    }
}

/** A link's request headers the way players take them: User-Agent and Referer apart from the rest. */
class LinkHeaders(val userAgent: String, val referer: String?, val extra: Map<String, String>) {
    /** Every header in one map, for the proxy or a player that takes them that way. */
    val all: Map<String, String> get() = extra + listOfNotNull(referer?.let { "Referer" to it }, "User-Agent" to userAgent)

    companion object {
        fun of(link: ExtractorLink): LinkHeaders {
            val headers = lastingHeaders(link.url, link.headers).toMutableMap()
            val ua = headers.keys.firstOrNull { it.equals("User-Agent", true) }?.let(headers::remove) ?: USER_AGENT
            val referer = link.referer.takeIf { it.isNotBlank() } ?: headers.keys.firstOrNull { it.equals("Referer", true) }?.let(headers::remove)
            headers.keys.filter { it.equals("Referer", true) }.forEach(headers::remove)
            return LinkHeaders(ua, referer, headers)
        }
    }
}

/**
 * Links and subtitles for a client's own player (the Android app), as opposed to mpv on this machine. Streams go
 * through [StreamProxy] unless the client asks for the direct URL and nothing about the link needs the proxy: the
 * proxy applies the provider's interceptor and reaches plugin servers bound to this machine's loopback.
 */
class ClientStreams(
    private val links: LinkService,
    private val proxy: StreamProxy,
    private val http: () -> OkHttpClient = { app.baseClient },
) {
    class Gone(message: String) : RuntimeException(message)

    /**
     * [decrypt] asks for ClearKey DASH and identity SAMPLE-AES fMP4 HLS to arrive decrypted. Some devices cannot
     * use ClearKey, and Media3 ignores HLS identity sample keys. Unsupported formats retain their original protection.
     */
    suspend fun stream(linkId: String, direct: Boolean, proxyAll: Boolean, decrypt: Boolean = false): StreamDto {
        val link = links.link(linkId) ?: throw Gone("Those links have expired; load them again")
        require(link.playable) { "This link can't be played" }
        val l = link.link
        // The client asks for it as it does for everything else here.
        if (link.ownFile) return StreamDto(l.url, l.type.name, proxied = true)
        val headers = LinkHeaders.of(l)
        val clearKey = link.clearKey?.let { ClearKeyDto((l as? DrmExtractorLink)?.kid?.let(ClearKey::toHex), it) }
        if (decrypt && l.type == ExtractorLinkType.M3U8) {
            return StreamDto(proxy.register(l.url, headers.all, link.interceptor, decryptHls = true), l.type.name, proxied = true)
        }
        if (decrypt && clearKey != null && l.type == ExtractorLinkType.DASH) {
            val key = ClearKey.toHex(clearKey.key)?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
            val path = key?.let { proxy.registerDecrypted(l.url, headers.all, link.interceptor, it) }
            if (path != null) return StreamDto(path, l.type.name, proxied = true)
        }
        if (direct && !proxyAll && !needsProxy(link)) {
            return StreamDto(l.url, l.type.name, headers.all, proxied = false, clearKey = clearKey)
        }
        return StreamDto(proxy.register(l.url, headers.all, link.interceptor), l.type.name, proxied = true, clearKey = clearKey)
    }

    private fun needsProxy(link: ResolvedLink): Boolean {
        if (link.proxied) return true
        val host = runCatching { URI(link.link.url).host }.getOrNull() ?: return true
        return host == "localhost" || runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
    }

    /** The subtitle's text and its format, fetched with the headers the provider gave it. */
    suspend fun subtitle(id: String): Pair<SubtitleFormat, ByteArray> {
        val resolved = links.subtitle(id) ?: throw NotFound("Unknown subtitle $id")
        return readSubtitle(resolved, http())
    }
}

/** Single-use subtitle URLs need the provider's renewal interceptor and one shared successful read. */
internal suspend fun readSubtitle(resolved: ResolvedSubtitle, http: OkHttpClient): Pair<SubtitleFormat, ByteArray> =
    resolved.requestLock.withLock {
        resolved.cached?.let { return@withLock it }
        val sub = resolved.sub
        resolved.file?.let { file ->
            val bytes = try {
                withContext(Dispatchers.IO) { file.read().use { it.readBytes() } }
            } catch (_: IOException) {
                throw NotFound("The subtitle file is gone")
            }
            return@withLock SubtitleFormat.sniff(String(bytes.copyOf(minOf(bytes.size, 1024))), file.name) to bytes
        }
        val request = Request.Builder().url(sub.url).apply {
            header("User-Agent", USER_AGENT)
            sub.headers?.let { lastingHeaders(sub.url, it) }?.forEach { (k, v) -> header(k, v) }
        }.build()
        val client = resolved.interceptor()?.let { http.newBuilder().addInterceptor(it).build() } ?: http
        val bytes = withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException("The subtitle host answered ${res.code}")
                res.body.bytes()
            }
        }
        (SubtitleFormat.sniff(String(bytes.copyOf(minOf(bytes.size, 1024))), sub.url) to bytes)
            .also { resolved.cached = it }
    }
