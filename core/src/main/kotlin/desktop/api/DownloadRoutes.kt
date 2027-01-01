package desktop.api

import desktop.download.DownloadManager
import desktop.download.DownloadRow
import desktop.download.PlainFile
import desktop.download.SavedFile
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import java.io.FilterInputStream
import java.io.InputStream

/** A file that isn't reached by a path, for [PartialContent] to take parts of. */
private class SavedContent(private val file: SavedFile, override val contentType: ContentType) : OutgoingContent.ReadChannelContent() {
    override val contentLength = file.length
    override fun readFrom() = file.read().toByteReadChannel()
    override fun readFrom(range: LongRange) = Part(file.read(range.first), range.last - range.first + 1).toByteReadChannel()

    /** The next [left] bytes of [of]. */
    private class Part(of: InputStream, private var left: Long) : FilterInputStream(of) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (left <= 0) -1 else super.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun available(): Int = minOf(super.available().toLong(), left).toInt()
    }
}

/** Extensions a file is served as; the `.ts` entry is explicit because MIME tables often say TypeScript. */
private val VIDEO_TYPES: Map<String, ContentType> = mapOf(
    "mp4" to ContentType("video", "mp4"), "m4v" to ContentType("video", "mp4"),
    "mkv" to ContentType("video", "x-matroska"), "webm" to ContentType("video", "webm"),
    "mov" to ContentType("video", "quicktime"), "avi" to ContentType("video", "x-msvideo"),
    "ts" to ContentType("video", "mp2t"), "m2ts" to ContentType("video", "mp2t"),
    "mp3" to ContentType("audio", "mpeg"), "m4a" to ContentType("audio", "mp4"),
)

/** `Content-Disposition` with an ASCII `filename` fallback and the real name as RFC 5987 `filename*`. */
private fun contentDisposition(kind: String, name: String): String {
    val ascii = buildString {
        for (c in name) append(if (c.code in 0x20..0x7e && c != '"' && c != '\\' && c != '%') c else '_')
    }
    val encoded = buildString {
        for (b in name.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 0x80 || c in "!#$&+-.^_`|~") append(c)
            else append('%').append("%02X".format(b.toInt() and 0xff))
        }
    }
    return "$kind; filename=\"$ascii\"; filename*=UTF-8''$encoded"
}

/** Answers with [file], or the part of it that was asked for where [PartialContent] is installed. */
internal suspend fun ApplicationCall.respondSaved(file: SavedFile, disposition: String = "inline") {
    // Only known video/audio types are served as themselves; anything else (a plugin-chosen extension, say .html)
    // can't be rendered by the browser from this origin.
    val type = VIDEO_TYPES[file.name.substringAfterLast('.', "").lowercase()] ?: ContentType.Application.OctetStream
    response.header("X-Content-Type-Options", "nosniff")
    response.header(HttpHeaders.ContentDisposition, contentDisposition(disposition, file.name))
    respond(if (file is PlainFile) LocalFileContent(file.file, type) else SavedContent(file, type))
}

/** What turns the list [before] into [now]. */
fun downloadChanges(before: List<DownloadDto>, now: List<DownloadDto>): DownloadChanges {
    val old = before.associateBy { it.id }
    val kept = now.mapTo(HashSet()) { it.id }
    return DownloadChanges(now.filter { it != old[it.id] }, before.map { it.id }.filter { it !in kept })
}

/**
 * Downloads on the server (desktop.download): the queue, its live state, and finished files. [isInternal] says whether a call is
 * the server's own player, and [detectTools] looks again for what downloading needs.
 */
fun Route.downloadRoutes(
    s: Services, downloads: DownloadManager, isInternal: (ApplicationCall) -> Boolean = { false }, detectTools: suspend () -> DownloadToolsDto,
) = route("/downloads") {
    get {
        downloads.checkFiles()
        call.respond(downloads.list(call.showNsfw(s)))
    }
    // The whole list, then again whenever it changes (at most once a second while downloads report progress); for a client
    // that asks for them (`delta=1`) only the changes, since a long list is mostly finished rows that never change.
    getEvents("/events") {
        val delta = call.request.queryParameters["delta"] == "1"
        downloads.checkFiles()
        call.sse { emit ->
            var last: List<DownloadDto>? = null
            var sent = System.nanoTime()
            while (true) {
                // Read the version before the snapshot: an update published in between then still differs from it.
                val current = downloads.items.value
                // Read per emit, so turning NSFW off takes effect on streams already open.
                val now = downloads.list(call.showNsfw(s))
                if (now != last) {
                    val before = last.takeIf { delta }
                    if (before == null) emit("downloads", sseJson.encodeToString(now))
                    else emit("changes", sseJson.encodeToString(downloadChanges(before, now)))
                    last = now
                    sent = System.nanoTime()
                } else if (System.nanoTime() - sent >= 15_000_000_000) {
                    // By time since the last event, not since the last change: changes to rows hidden from the caller send
                    // nothing, and the client takes a long silence for a dead connection.
                    emit("ping", "{}")
                    sent = System.nanoTime()
                }
                withTimeoutOrNull(15_000) { downloads.items.first { it !== current } }
            }
        }
    }
    post {
        val req = call.receive<DownloadRequest>()
        call.respond(downloads.enqueue(req.provider, req.url, req.data, req.linkId, call.showNsfw(s), req.replace))
    }
    // For someone who has just installed a missing tool.
    post("/tools") { call.respond(detectTools()) }
    // Rows hidden from the caller (NSFW) look like they don't exist, for actions as for the list.
    fun ApplicationCall.visibleDownload(): DownloadRow {
        val id = parameters["id"]?.toLongOrNull() ?: throw IllegalArgumentException("Bad download id")
        // The server's own player fetching a downloaded file holds no session; it asked for the link, which was already checked.
        return downloads.row(id)?.takeIf { !it.nsfw || showNsfw(s) || isInternal(this) } ?: throw NotFound("No download $id")
    }
    put("/order") {
        val show = call.showNsfw(s)
        val ids = call.receive<List<Long>>().filter { id -> downloads.row(id)?.let { !it.nsfw || show } == true }
        downloads.reorder(ids)
        call.respond(mapOf("ok" to true))
    }
    // One action on the rows the client was showing; hidden (NSFW) rows are left out as for /order.
    post("/bulk") {
        val req = call.receive<DownloadBulkRequest>()
        val show = call.showNsfw(s)
        val ids = req.ids.filter { id -> downloads.row(id)?.let { !it.nsfw || show } == true }
        call.respond(DownloadBulkResult(downloads.bulk(req.action, ids)))
    }
    post("/{id}/{action}") {
        val id = call.visibleDownload().id
        when (call.parameters["action"]) {
            "pause" -> downloads.pause(id)
            "resume", "retry" -> downloads.resume(id)
            "cancel" -> downloads.cancel(id)
            else -> throw NotFound("Unknown action")
        }
        call.respond(mapOf("ok" to true))
    }
    delete("/{id}") {
        val id = call.visibleDownload().id
        downloads.delete(id, files = call.request.queryParameters["files"] == "1")
        call.respond(mapOf("ok" to true))
    }
    route("/{id}/file") {
        install(PartialContent)
        get {
            val row = call.visibleDownload()
            val file = downloads.file(row.id) ?: throw NotFound("That download hasn't finished or its file is gone")
            call.respondSaved(file, if (call.request.queryParameters["download"] == "1") "attachment" else "inline")
        }
    }
}
