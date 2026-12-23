package desktop.links

import com.lagradost.cloudstream3.app
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * `/proxy/{token}/{b64url}`: fetches through the plugins' own OkHttp client with the link's headers and the
 * provider's video interceptor, for links mpv can't fetch by itself. HLS playlists are rewritten so every segment,
 * key and variant URI also goes through the proxy with the same token.
 *
 * ffmpeg cuts URLs at 4096 bytes, and some upstream URLs (GoPlay's, about 4.5 KB) are that long before encoding. A
 * URL too long to carry in the path is kept on its token and named by a short alias, `/proxy/{token}/~{alias}`.
 *
 * mpv fetches a master playlist twice (its own probe, then libavformat opens it again), and some sources (GoPlay)
 * hand out playlist URLs that work only once. Playlists that can't change, masters and VOD media playlists, are
 * kept per token so a repeat request never reaches the upstream.
 */
class StreamProxy(scope: CoroutineScope? = null) {
    private class Target(val headers: Map<String, String>, val client: OkHttpClient, created: Long, val key: ByteArray? = null, decryptHls: Boolean = false, aes128: Boolean = false) {
        val hls = if (decryptHls || aes128) HlsDecryptor(aes128) { url ->
            if (url.startsWith("data:", true)) dataUri(url) ?: throw IOException("Malformed HLS key")
            else client.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use {
                if (!it.isSuccessful) throw IOException("The media host answered ${it.code}")
                it.body.bytes()
            }
        } else null
        /** Last registration or successful lookup: expiry slides, so a download or playback running past [TTL_MS] keeps its token. */
        @Volatile var lastUsed = created
        /** The decryptor of each media file fetched here with a [key]; empty for a file that isn't an MP4. */
        val cenc = ConcurrentHashMap<String, java.util.Optional<CencFile>>()
        val playlists = ConcurrentHashMap<String, String>()
        val aliases = ConcurrentHashMap<String, String>()
        /** DASH manifests made here (one per period of a multi-period one), keyed by their made-up URL. */
        val documents = ConcurrentHashMap<String, String>()
        /** Subtitles read from the Matroska files fetched here, by URL; [notMatroska] for files found not to be one. */
        val matroska = ConcurrentHashMap<String, MkvSubtitles>()
        val notMatroska: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    private val targets = ConcurrentHashMap<String, Target>()
    private val random = SecureRandom()

    init {
        // [register] sweeps too, but a proxy nobody registers on would otherwise keep its expired targets forever.
        scope?.launch {
            while (isActive) {
                delay(SWEEP_INTERVAL_MS)
                expire()
            }
        }
    }

    /**
     * Registers [url]'s request context and returns the proxied URL path (relative to the server root). [decryptHls]
     * serves SAMPLE-AES fMP4 clear; [decryptAes128] does the same for AES-128 segments (downloads).
     */
    fun register(url: String, headers: Map<String, String>, interceptor: Interceptor?, key: ByteArray? = null, decryptHls: Boolean = false,
                 decryptAes128: Boolean = false): String {
        expire()
        val token = ByteArray(12).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val client = interceptor?.let { app.baseClient.newBuilder().addInterceptor(it).build() } ?: app.baseClient
        targets[token] = Target(headers, client, System.currentTimeMillis(), key, decryptHls, decryptAes128)
        return path(token, url)
    }

    /**
     * The proxied path of the ClearKey DASH manifest at [url], with the proxy decrypting every media file it serves
     * with [key] and the manifest rewritten to say so (no protection, files through the proxy). Null when the manifest
     * isn't one this can do that for ([decryptableMpd]); nothing stays registered then.
     */
    suspend fun registerDecrypted(url: String, headers: Map<String, String>, interceptor: Interceptor?, key: ByteArray): String? {
        val path = register(url, headers, interceptor, key)
        val token = path.removePrefix("/proxy/").substringBefore('/')
        val target = used(token) ?: throw NoSuchElementException(token)
        val rewritten = runCatching {
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
                target.client.newCall(request).execute().use { res ->
                    val text = res.body.string().takeIf { res.isSuccessful && it.trimStart().startsWith("<") } ?: return@use null
                    decryptableMpd(text, res.request.url.toString(), token)
                }
            }
        }.getOrNull()
        if (rewritten == null) { targets.remove(token); return null }
        target.documents[url] = rewritten
        return path
    }

    /** A decryptor for the MP4 at [url], opened once; null when it isn't an MP4. */
    private fun cencFor(target: Target, url: String): CencFile? {
        val key = target.key ?: return null
        target.cenc[url]?.let { return it.orElse(null) }
        val file = CencFile.open(key) { from, to ->
            val request = Request.Builder().url(url).apply {
                target.headers.forEach { (k, v) -> header(k, v) }
                header(HttpHeaders.Range, "bytes=$from-$to")
            }.build()
            target.client.newCall(request).execute().use { res ->
                if (res.code != 206) throw IOException("The media host answered ${res.code} to a ranged read; decrypting needs ranges")
                val total = res.header(HttpHeaders.ContentRange)?.substringAfter('/')?.toLongOrNull() ?: throw IOException("No file length")
                Fetched(from, res.body.bytes(), total)
            }
        }
        target.cenc[url] = java.util.Optional.ofNullable(file)
        return file
    }

    /**
     * [mpd] for a client that gets the media decrypted by this proxy: each `BaseURL` points back here and the
     * protection elements are gone. Null for what this can't serve that way: `cenc` is the only scheme handled, and
     * media named by a template or a segment list isn't one file with a segment index.
     */
    fun decryptableMpd(mpd: String, base: String, token: String): String? {
        if (BASE_URL.find(mpd) == null || "<SegmentList" in mpd || TEMPLATE_ATTR.containsMatchIn(mpd)) return null
        val scheme = CENC_PROTECTION_ANY.findAll(mpd).mapNotNull { Regex("""\bvalue="([^"]*)"""").find(it.value)?.groupValues?.get(1) }.firstOrNull()
        if (scheme != null && scheme != "cenc") return null
        val baseUri = URI(base)
        val rebased = BASE_URL.replace(mpd) { m ->
            val uri = baseUri.resolve(m.groupValues[1].trim().replace("&amp;", "&"))
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return@replace m.value
            "<BaseURL>${path(token, uri.toString()).replace("&", "&amp;")}</BaseURL>"
        }
        return PROTECTION_ELEMENT.replace(rebased, "")
    }

    private fun path(token: String, url: String, compact: Boolean = false): String {
        val name = runCatching { URI(url).path }.getOrNull().orEmpty().substringAfterLast('/').takeIf { it.contains('.') }?.let { "/" + it.take(60) } ?: ""
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray())
        val target = used(token)
        if ((!compact && encoded.length <= MAX_ENCODED) || target == null) return "/proxy/$token/$encoded$name"
        val alias = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it).take(22) }
        target.aliases[alias] = url
        return "/proxy/$token/~$alias$name"
    }

    private fun url(target: Target, encoded: String): String? =
        if (encoded.startsWith("~")) target.aliases[encoded.drop(1)] else String(Base64.getUrlDecoder().decode(encoded))

    suspend fun serve(call: ApplicationCall, token: String, encoded: String) {
        // The upstream is untrusted: whatever it sends must never run as a page on this origin.
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Content-Security-Policy", "sandbox")
        val target = used(token) ?: return call.respondText("Unknown proxy token", status = HttpStatusCode.NotFound)
        val source = url(target, encoded) ?: return call.respondText("Unknown proxy alias", status = HttpStatusCode.NotFound)
        var templateIndex = 0
        var invalidTemplate = false
        val url = DASH_TEMPLATE.replace(source) { m ->
            if (m.value == "\$\$") "\$" else {
                val value = call.request.queryParameters["__dash${templateIndex++}"]
                if (value == null || !DASH_VALUE.matches(value)) {
                    invalidTemplate = true
                    ""
                } else value
            }
        }
        if (invalidTemplate) return call.respondText("Invalid DASH template values", status = HttpStatusCode.BadRequest)
        target.documents[url]?.let { return respondDocument(call, it) }
        target.playlists[url]?.let { return call.respondText(it, ContentType.parse("application/vnd.apple.mpegurl")) }
        if (url.startsWith("data:", true)) {
            val bytes = dataUri(url) ?: return call.respondText("Malformed data URI", status = HttpStatusCode.BadRequest)
            return call.respondBytes(bytes, ContentType.Application.OctetStream)
        }
        val clear = withContext(Dispatchers.IO) { target.hls?.decrypt(url) }
        if (clear != null) return respondRange(call, clear, ContentType.Video.MP4)
        val request = Request.Builder().url(url).apply {
            target.headers.forEach { (k, v) -> header(k, v) }
            // A manifest is rewritten whole, so it's fetched whole; [respondDocument] answers the range.
            if (!url.substringBefore('?').endsWith(".mpd")) call.request.header(HttpHeaders.Range)?.let { header(HttpHeaders.Range, it) }
        }.build()

        val res = withContext(Dispatchers.IO) { target.client.newCall(request).execute() }
        // The streaming writer may run after respondOutputStream returns, so it closes the response itself.
        var handedOff = false
        try {
            val type = res.header("Content-Type").orEmpty()
            val body = res.body
            // A manifest is a manifest whatever the CDN labels it (GoPlay's .mpd comes as mpegurl).
            val isManifest = type.contains("dash+xml", true) || url.substringBefore('?').endsWith(".mpd")
            val isPlaylist = !isManifest && (type.contains("mpegurl", true) || url.substringBefore('?').endsWith(".m3u8"))
            if (isPlaylist && res.isSuccessful) {
                // Some CDNs label every file mpegurl, init segments included; those bytes must not go through a charset.
                val bytes = withContext(Dispatchers.IO) { body.bytes() }
                if (bytes.take(PLAYLIST_SNIFF).toByteArray().decodeToString().trimStart().startsWith("#EXTM3U")) {
                    call.respondText(keep(target, token, url, bytes.decodeToString(), res.request.url.toString()), ContentType.parse("application/vnd.apple.mpegurl"))
                    return
                }
                call.respondBytes(bytes, safeType(type), HttpStatusCode.fromValue(res.code))
                return
            }
            if (res.isSuccessful && isManifest) {
                val text = withContext(Dispatchers.IO) { body.string() }
                respondDocument(call, rewriteMpd(text, res.request.url.toString(), token))
                return
            }
            // Some hosts hide MPEG-TS segments behind a tiny PNG (served as image/png) so they pass for images; tools
            // would then read the whole stream as a picture. The picture is dropped and the segment served as video.
            // ffmpeg asks for segments with `bytes=0-`, so the whole file may also come as a 206.
            val whole = res.code == 200 || res.code == 206 && coversWholeFile(res.header(HttpHeaders.ContentRange))
            val disguise = if (whole && type.startsWith("image/", true)) withContext(Dispatchers.IO) { disguisedImageLength(body.source()) } else 0L
            // Upstream byte positions don't match what's served once the picture is gone, so no ranges are offered then.
            if (disguise == 0L) {
                for (h in listOf(HttpHeaders.ContentRange, HttpHeaders.AcceptRanges)) res.header(h)?.let { call.response.header(h, it) }
            }
            val servedType = if (disguise > 0) "video/mp2t" else type
            val length = body.contentLength().takeIf { it >= 0 }?.let { it - disguise }
            val cenc = if (target.key != null && res.isSuccessful) {
                try { withContext(Dispatchers.IO) { cencFor(target, url) } }
                catch (e: Exception) { return call.respondText("Can't decrypt this stream: ${e.message}", status = HttpStatusCode.BadGateway) }
            } else null
            var position = res.header(HttpHeaders.ContentRange)?.let { CONTENT_RANGE.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val tap = if (res.isSuccessful) tap(target, url, res.header(HttpHeaders.ContentRange)) else null
            handedOff = true
            call.respondOutputStream(
                contentType = safeType(servedType),
                status = if (disguise > 0) HttpStatusCode.OK else HttpStatusCode.fromValue(res.code),
                contentLength = length,
            ) {
                // mpv drops connections when it seeks or switches streams; that isn't an error.
                try {
                    withContext(Dispatchers.IO) {
                        if (disguise > 0) body.source().skip(disguise)
                        body.byteStream().use { input ->
                            val chunk = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(chunk)
                                if (n < 0) break
                                cenc?.apply(chunk, 0, n, position)
                                position += n
                                this@respondOutputStream.write(chunk, 0, n)
                                tap?.feed(chunk, 0, n)
                            }
                        }
                    }
                } catch (_: IOException) {
                } finally {
                    res.close()
                }
            }
        } finally {
            if (!handedOff) res.close()
        }
    }

    /**
     * A reader for the subtitles of a Matroska file in a response starting at [contentRange]'s first byte (the file's
     * start without one). From the start it finds out whether the file is Matroska at all; from elsewhere it reads only
     * a file already known to be one.
     */
    private fun tap(target: Target, url: String, contentRange: String?): MkvTap? {
        val start = contentRange?.let { CONTENT_RANGE.find(it) }?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (start == 0L) {
            if (url in target.notMatroska) return null
            return MkvTap(0) { isMatroska ->
                if (isMatroska) target.matroska.getOrPut(url) { MkvSubtitles() }
                else { target.notMatroska.add(url); null }
            }
        }
        val subs = target.matroska[url] ?: return null
        return MkvTap(start) { subs }
    }

    /**
     * The subtitles read so far from the file behind [path] (from [register]): null while it's unknown whether the file
     * is Matroska, [NOT_MATROSKA] when it isn't.
     */
    fun embeddedSubtitles(path: String): MkvSubtitles? {
        val (token, encoded) = path.substringAfter("/proxy/").split('/').takeIf { it.size >= 2 } ?: return NOT_MATROSKA
        val target = used(token) ?: return NOT_MATROSKA
        val url = runCatching { url(target, encoded) }.getOrNull() ?: return NOT_MATROSKA
        return target.matroska[url] ?: if (url in target.notMatroska) NOT_MATROSKA else null
    }

    /**
     * Points every URI in an HLS playlist (plain lines and `URI="…"` attributes) back at this proxy. That includes
     * inline `data:` keys (GoPlay's SAMPLE-AES ones), which ffmpeg refuses to open itself; [serve] answers those.
     */
    fun rewrite(playlist: String, base: String, token: String): String {
        val baseUri = URI(base)
        fun proxied(ref: String): String {
            if (ref.trim().startsWith("data:", true)) return path(token, ref.trim())
            val uri = baseUri.resolve(ref.trim())
            return if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) path(token, uri.toString()) else ref
        }
        val textSubs = hasTextSubtitles(playlist)
        return playlist.lineSequence().filterNot { textSubs && isTextSubtitle(it) }.joinToString("\n") { line ->
            when {
                line.isBlank() -> line
                textSubs && "#EXT-X-STREAM-INF" in line -> SUBTITLES_ATTR.replace(line, "")
                line.startsWith("#") -> URI_ATTR.replace(line) { m -> "URI=\"${proxied(m.groupValues[1])}\"" }
                else -> proxied(line)
            }
        }
    }

    /**
     * Whether the master playlist at [url] lists subtitles as bare `.vtt`/`.srt` files. ffmpeg opens every such
     * rendition as an HLS playlist, fails on each, and then fails the video variants with them, so mpv plays audio only.
     * Those links go through the proxy, which drops the renditions (the subtitles reach mpv as external files anyway).
     */
    suspend fun hasTextSubtitles(url: String, headers: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            app.baseClient.newCall(req).execute().use { res ->
                res.isSuccessful && hasTextSubtitles(res.body.string())
            }
        }.getOrDefault(false)
    }

    /**
     * A DASH manifest built here. FFmpeg probes a manifest, then seeks back and re-reads it with a `Range` request, so
     * without range support it would get the document twice over.
     */
    private suspend fun respondDocument(call: ApplicationCall, text: String) {
        respondRange(call, text.toByteArray(), ContentType.parse("application/dash+xml"))
    }

    private suspend fun respondRange(call: ApplicationCall, bytes: ByteArray, type: ContentType) {
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        val range = call.request.header(HttpHeaders.Range)?.let { RANGE.matchEntire(it.trim()) }
        if (range == null) return call.respondBytes(bytes, type)
        val from = range.groupValues[1].toInt()
        val to = range.groupValues[2].toIntOrNull()?.coerceAtMost(bytes.size - 1) ?: (bytes.size - 1)
        if (from > to) {
            call.response.header(HttpHeaders.ContentRange, "bytes */${bytes.size}")
            return call.respondBytes(ByteArray(0), type, HttpStatusCode.RequestedRangeNotSatisfiable)
        }
        call.response.header(HttpHeaders.ContentRange, "bytes $from-$to/${bytes.size}")
        call.respondBytes(bytes.copyOfRange(from, to + 1), type, HttpStatusCode.PartialContent)
    }

    /**
     * Points the explicit segment URLs of a DASH manifest (`SegmentURL@media`, `Initialization@sourceURL`) back at this
     * proxy, so they carry the link's headers. Template variables stay visible in query parameters for the player
     * to expand; the upstream template itself remains encoded in the proxy path.
     */
    fun rewriteMpd(mpd: String, base: String, token: String, compact: Boolean = false): String {
        val baseUri = URI(base)
        return MPD_URL.replace(withClearKeyProtection(withSegmentDuration(mpd))) { m ->
            val ref = m.groupValues[2].replace("&amp;", "&")
            val uri = baseUri.resolve(ref)
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return@replace m.value
            val variables = DASH_TEMPLATE.findAll(uri.toString()).filter { it.value != "\$\$" }.toList()
            val query = variables.mapIndexed { i, variable -> "__dash$i=${variable.value}" }.joinToString("&")
            val proxied = path(token, uri.toString(), compact) + if (query.isEmpty()) "" else "?$query"
            """${m.groupValues[1]}="${proxied.replace("&", "&amp;")}""""
        }
    }

    /**
     * For a multi-period DASH manifest behind [path] (from [register]), one proxied single-period manifest per period,
     * in order; null when it isn't one. FFmpeg's DASH demuxer plays only the first `<Period>`, so mpv joins these
     * (`edl://`) instead.
     */
    suspend fun periodPaths(path: String): List<String>? = withContext(Dispatchers.IO) {
        val (token, encoded) = path.removePrefix("/proxy/").split('/').takeIf { it.size >= 2 } ?: return@withContext null
        val target = used(token) ?: return@withContext null
        val url = url(target, encoded) ?: return@withContext null
        val request = Request.Builder().url(url).apply { target.headers.forEach { (k, v) -> header(k, v) } }.build()
        val mpd = target.client.newCall(request).execute().use { res ->
            res.body.string().takeIf { res.isSuccessful && it.trimStart().startsWith("<?xml") }?.let { it to res.request.url.toString() }
        } ?: return@withContext null
        val parts = splitPeriods(mpd.first)?.takeIf { it.size > 1 } ?: return@withContext null
        parts.mapIndexed { i, part ->
            val name = "mpd:///period-$i.mpd"
            // FFmpeg sizes SegmentList URL buffers from the manifest URL, ignoring the segment URL lengths.
            // These synthetic manifest URLs are short; encoded CDN paths can overflow that buffer.
            target.documents[name] = periodSegments(rewriteMpd(part, mpd.second, token, compact = true), token, i)
            path(token, name)
        }
    }

    /** FFmpeg seeks SegmentLists by duration alone, ignoring their timeline and presentation offset. A template
     * makes it use the actual timeline, including the nonzero media timestamps of later NBA replay periods. */
    private fun periodSegments(mpd: String, token: String, period: Int): String {
        val target = used(token) ?: throw NoSuchElementException(token)
        var list = 0
        return SEGMENT_LIST.replace(mpd) { match ->
            val index = list++
            val body = match.groupValues[2]
            if ("mediaRange=" in body || "range=" in body) return@replace match.value
            val timeline = SEGMENT_TIMELINE.find(body)?.value ?: return@replace match.value
            val init = INITIALIZATION_URL.find(body)?.groupValues?.get(1) ?: return@replace match.value
            val segments = SEGMENT_URL.findAll(body).map { it.groupValues[1] }.toList()
            if (segments.isEmpty()) return@replace match.value
            val urls = segments.map { ref ->
                if (!ref.startsWith("/proxy/$token/")) return@replace match.value
                url(target, ref.removePrefix("/proxy/$token/").substringBefore('/')) ?: return@replace match.value
            }
            val prefix = "period-$period-list-$index-"
            urls.forEachIndexed { n, url -> target.aliases["$prefix$n"] = url }
            val attrs = Regex("""\s(?:duration|startNumber)="[^"]*"""").replace(match.groupValues[1], "")
            """<SegmentTemplate$attrs startNumber="0" initialization="$init" media="/proxy/$token/~$prefix${'$'}Number${'$'}/segment.m4s">$timeline</SegmentTemplate>"""
        }
    }

    /** [playlist] rewritten, and kept when it's a master or a complete media playlist (a live one changes on every reload). */
    private fun keep(target: Target, token: String, url: String, playlist: String, finalUrl: String): String {
        val rewritten = rewrite(target.hls?.prepare(playlist, finalUrl) ?: playlist, finalUrl, token)
        if ("#EXT-X-STREAM-INF" in playlist || "#EXT-X-ENDLIST" in playlist) target.playlists[url] = rewritten
        return rewritten
    }

    /**
     * The hex key of a SAMPLE-AES fMP4 stream behind [path] (from [register]), or null when it isn't one. ffmpeg's HLS
     * demuxer loads such a key but never hands it to the fMP4 demuxer, so mpv needs it as an option up front.
     * Reading the playlists here keeps them, so mpv's own requests don't reach the upstream again.
     */
    suspend fun sampleAesKey(path: String): String? = withContext(Dispatchers.IO) {
        val (token, encoded) = path.removePrefix("/proxy/").split('/').takeIf { it.size >= 2 } ?: return@withContext null
        val target = used(token) ?: return@withContext null

        fun get(url: String) = Request.Builder().url(url).apply { target.headers.forEach { (k, v) -> header(k, v) } }.build()
            .let { target.client.newCall(it).execute() }

        fun playlist(encoded: String): String? {
            val url = url(target, encoded) ?: return null
            target.playlists[url]?.let { return it }
            return get(url).use { res ->
                val text = res.body.string().takeIf { res.isSuccessful && it.trimStart().startsWith("#EXTM3U") } ?: return null
                keep(target, token, url, text, res.request.url.toString())
            }
        }

        fun encodedOf(proxied: String) = proxied.removePrefix("/proxy/$token/").substringBefore('/')

        var media = playlist(encoded) ?: return@withContext null
        if ("#EXT-X-STREAM-INF" in media) {
            val variant = media.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return@withContext null
            media = playlist(encodedOf(variant)) ?: return@withContext null
        }
        if ("#EXT-X-MAP" !in media) return@withContext null
        val keyLine = media.lines().firstOrNull { it.startsWith("#EXT-X-KEY") && "METHOD=SAMPLE-AES," in it } ?: return@withContext null
        val keyUrl = URI_ATTR.find(keyLine)?.groupValues?.get(1)?.let { url(target, encodedOf(it)) } ?: return@withContext null
        val key = if (keyUrl.startsWith("data:", true)) dataUri(keyUrl) else get(keyUrl).use { if (it.isSuccessful) it.body.bytes() else null }
        key?.takeIf { it.size == 16 }?.joinToString("") { "%02x".format(it) }
    }

    /** The target for [token], marked as used now. */
    private fun used(token: String): Target? = targets[token]?.also { it.lastUsed = System.currentTimeMillis() }

    private fun expire() {
        val cutoff = System.currentTimeMillis() - TTL_MS
        targets.entries.removeIf { it.value.lastUsed < cutoff }
    }

    companion object {
        private const val TTL_MS = 12 * 3600_000L
        private const val SWEEP_INTERVAL_MS = 10 * 60_000L
        private val ACTIVE_TYPES = setOf(
            "text/html", "application/xhtml+xml", "image/svg+xml",
            "text/xml", "application/xml", "text/xsl", "application/xslt+xml",
        )

        /**
         * The content type to serve an upstream [type] as: anything a browser would render as a document or run as a
         * script (HTML, XHTML, SVG, generic XML and XSLT, which can embed XHTML scripts, JavaScript) goes out as an octet
         * stream instead. Specific XML formats such as `application/dash+xml` keep their type.
         */
        internal fun safeType(type: String): ContentType {
            val parsed = runCatching { ContentType.parse(type) }.getOrNull() ?: return ContentType.Application.OctetStream
            val mime = "${parsed.contentType}/${parsed.contentSubtype}".lowercase()
            val active = mime in ACTIVE_TYPES || mime.contains("javascript") || mime.contains("ecmascript")
            return if (active) ContentType.Application.OctetStream else parsed
        }

        private fun dataUri(url: String): ByteArray? {
            val (meta, data) = url.removeRange(0, 5).split(',', limit = 2).takeIf { it.size == 2 } ?: return null
            return if (meta.endsWith(";base64", true)) Base64.getMimeDecoder().decode(data) else URLDecoder.decode(data.replace("+", "%2B"), Charsets.UTF_8).toByteArray()
        }

        private const val PLAYLIST_SNIFF = 16
        private const val DISGUISE_PROBE = 8192L
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A).toByteString()
        private val PNG_END = "IEND".encodeUtf8()

        /**
         * How many leading bytes of [source] are a PNG picture put in front of an MPEG-TS stream, or 0 when it isn't one.
         * The picture ends after its `IEND` chunk's CRC (found by name: the fakes are not always well-formed PNGs), and it
         * only counts when two TS packets (0x47 every 188 bytes) follow, so a real image is left alone. Nothing is consumed.
         */
        internal fun disguisedImageLength(source: BufferedSource): Long {
            source.request(DISGUISE_PROBE)
            val head = source.buffer.snapshot(minOf(source.buffer.size, DISGUISE_PROBE).toInt())
            if (!head.startsWith(PNG_SIGNATURE)) return 0L
            val iend = head.indexOf(PNG_END)
            if (iend < 0) return 0L
            val end = iend + PNG_END.size + 4
            return if (head.size > end + 188 && head[end] == 0x47.toByte() && head[end + 188] == 0x47.toByte()) end.toLong() else 0L
        }

        /** What [embeddedSubtitles] answers for a stream that isn't a Matroska file. */
        val NOT_MATROSKA = MkvSubtitles()
        private val CONTENT_RANGE = Regex("""bytes (\d+)-""")
        private val FULL_CONTENT_RANGE = Regex("""bytes 0-(\d+)/(\d+)""")

        /** [contentRange] runs from the file's first byte to its last. */
        private fun coversWholeFile(contentRange: String?): Boolean {
            val (last, size) = contentRange?.let { FULL_CONTENT_RANGE.matchEntire(it.trim()) }?.destructured ?: return false
            return (last.toLongOrNull() ?: return false) + 1 == size.toLongOrNull()
        }

        private val SUBTITLES_ATTR = Regex(""",SUBTITLES="[^"]*"""")
        private val TEXT_SUBTITLE = Regex("""URI="[^"?]+\.(vtt|srt)(\?[^"]*)?"""", RegexOption.IGNORE_CASE)

        private fun isTextSubtitle(line: String) =
            line.startsWith("#EXT-X-MEDIA") && "TYPE=SUBTITLES" in line && TEXT_SUBTITLE.containsMatchIn(line)
        fun hasTextSubtitles(playlist: String) = playlist.lineSequence().any(::isTextSubtitle)

        private val RANGE = Regex("""bytes=(\d+)-(\d*)""")
        private val SEGMENT_LIST = Regex("""<SegmentList\b([^>]*)>(.*?)</SegmentList>""", RegexOption.DOT_MATCHES_ALL)
        private val SEGMENT_TIMELINE = Regex("""<SegmentTimeline\b[^>]*>.*?</SegmentTimeline>""", RegexOption.DOT_MATCHES_ALL)
        private val INITIALIZATION_URL = Regex("""<Initialization\b[^>]*\bsourceURL="([^"]+)"""")
        private val SEGMENT_URL = Regex("""<SegmentURL\b[^>]*\bmedia="([^"]+)"""")
        private val TIMELINE_D = Regex("""<S\b[^>]*\sd="(\d+)"""")

        /**
         * FFmpeg ignores a `SegmentTimeline` inside a `SegmentList` and can't seek without a `duration`, so mpv would
         * read on from the start to reach a position. Gives each list the most common segment length of its timeline.
         */
        fun withSegmentDuration(mpd: String): String = SEGMENT_LIST.replace(mpd) { m ->
            val attrs = m.groupValues[1]
            val d = TIMELINE_D.findAll(m.groupValues[2]).map { it.groupValues[1] }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            if (d == null || Regex("""\sduration=""").containsMatchIn(attrs)) m.value
            else "<SegmentList$attrs duration=\"$d\">${m.groupValues[2]}</SegmentList>"
        }

        private val BASE_URL = Regex("""<BaseURL\b[^>]*>([^<]+)</BaseURL>""")
        private val PROTECTION_ELEMENT = Regex("""<ContentProtection\b[^>]*/>|<ContentProtection\b[^>]*>.*?</ContentProtection>""", RegexOption.DOT_MATCHES_ALL)
        private val CENC_PROTECTION_ANY = Regex("""<ContentProtection\b[^>]*mp4protection:2011[^>]*>""")
        private val TEMPLATE_ATTR = Regex("""\b(media|initialization)="[^"]*[$]""")
        private const val CLEARKEY_SCHEME = "urn:uuid:e2719d58-a985-b3c9-781a-b030af78d30e"
        private val CENC_PROTECTION = Regex("""<ContentProtection\b[^>]*mp4protection:2011[^>]*/>""")
        private val ADAPTATION_SET = Regex("""(<AdaptationSet\b[^>]*>)(.*?)(</AdaptationSet>)""", RegexOption.DOT_MATCHES_ALL)
        private val REPRESENTATION = Regex("""<Representation\b[^>]*(?:/>|>.*?</Representation>)""", RegexOption.DOT_MATCHES_ALL)

        /**
         * Players decrypting with a ClearKey only use the streams whose manifest names that key system: dash.js drops a
         * manifest listing just Widevine and PlayReady ("No streams to play"). Where the manifest has the generic
         * `cenc` protection element (key id, no scheme of its own) and no ClearKey one, adds the ClearKey element.
         */
        fun withClearKeyProtection(mpd: String): String {
            val clearKey = """<ContentProtection schemeIdUri="$CLEARKEY_SCHEME"/>"""
            val named = if (CLEARKEY_SCHEME in mpd) mpd else CENC_PROTECTION.replace(mpd) { it.value + clearKey }
            // dash.js reads protection from AdaptationSet, not Representation. Amazon's live feeds put it on
            // every rendition instead, so the player otherwise falls back to the Widevine/PlayReady segment PSSH.
            // Only lift a shared descriptor: clear renditions or different keys must not inherit one another's key.
            return ADAPTATION_SET.replace(named) { set ->
                val body = set.groupValues[2]
                val representations = REPRESENTATION.findAll(body).toList()
                val own = REPRESENTATION.replace(body, "")
                if (CENC_PROTECTION.containsMatchIn(own) || representations.isEmpty()) return@replace set.value
                val protections = representations.map { CENC_PROTECTION.find(it.value)?.value }
                val common = protections.first()?.takeIf { p -> protections.all { it == p } } ?: return@replace set.value
                set.groupValues[1] + common + clearKey + body + set.groupValues[3]
            }
        }

        private val PERIOD = Regex("""<Period\b.*?</Period>""", RegexOption.DOT_MATCHES_ALL)
        private val START = Regex("""\sstart="[^"]*"""")
        private val DURATION = Regex("""\sduration="([^"]*)"""")
        private val PRESENTATION = Regex("""mediaPresentationDuration="[^"]*"""")

        /** [mpd] as one manifest per `<Period>`, each starting at zero; null without any. */
        fun splitPeriods(mpd: String): List<String>? {
            val periods = PERIOD.findAll(mpd).toList().takeIf { it.isNotEmpty() } ?: return null
            val head = mpd.substring(0, periods.first().range.first)
            val tail = mpd.substring(periods.last().range.last + 1)
            return periods.map { m ->
                val period = START.replace(m.value, "")
                val duration = DURATION.find(period.substringBefore('>'))?.groupValues?.get(1)
                val h = if (duration != null) PRESENTATION.replace(head, "mediaPresentationDuration=\"$duration\"") else head
                h + period + tail
            }
        }

        private val URI_ATTR = Regex("""URI="([^"]+)"""")
        private val MPD_URL = Regex("""\b(media|sourceURL|initialization)="([^"]+)"""")
        private val DASH_TEMPLATE = Regex("""\$(?:RepresentationID|Number|Bandwidth|Time)(?:%0\d+d)?\$|\$\$""")
        private val DASH_VALUE = Regex("[A-Za-z0-9_.-]{1,256}")

        /** Leaves room under ffmpeg's 4096 for the server address, the token and the file name. */
        private const val MAX_ENCODED = 2048
    }
}
