package desktop.download

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.getFolderPrefix
import com.lagradost.cloudstream3.isEpisodeBased
import java.io.File

/**
 * Where a download lands, laid out as Cloudstream does: `<TypePrefix>/<Title>/Season 1 Episode 2 - Name.ext` for
 * episode-based types and `<TypePrefix>/<Name>.ext` for movies (`DownloadFileManagement.getFolder`/`getFileName`).
 * Titles and names come from plugins, so every part is sanitized and the result is checked to stay under the root.
 */
object DownloadNames {
    private val RESERVED = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

    /** A file or folder name: no path separators or control characters, no leading dots, at most 120 UTF-8 bytes. */
    fun sanitize(name: String): String {
        val cleaned = RESERVED.replace(name, " ").replace(Regex("""\s+"""), " ").trim().trimStart('.').trim()
        return truncateBytes(cleaned, MAX_NAME_BYTES).trimEnd('.', ' ').ifEmpty { "Untitled" }
    }

    const val MAX_NAME_BYTES = 120

    /** The longest prefix of [s] that encodes to at most [max] UTF-8 bytes, never splitting a code point. */
    fun truncateBytes(s: String, max: Int): String {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val size = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > max) break
            bytes += size
            i += Character.charCount(cp)
        }
        return s.substring(0, i)
    }

    private fun tvType(type: String?): TvType? = type?.let { t -> TvType.entries.firstOrNull { it.name == t } }

    /**
     * The folder, relative to the downloads root. Episode-based types always get a title folder, and so does an [episode] of
     * any other type (an NSFW or Others title can list episodes), so its files don't pile up loose in the type folder.
     */
    fun folder(type: String?, title: String, episode: Boolean = false): String {
        val tv = tvType(type) ?: TvType.Others
        return if (tv.isEpisodeBased() || episode) "${tv.getFolderPrefix()}/${sanitize(title)}" else tv.getFolderPrefix()
    }

    /** The file's name without an extension. */
    fun baseName(title: String, episodeName: String?, season: Int?, episode: Int?): String = sanitize(
        when {
            episode == null -> episodeName?.takeIf { it.isNotBlank() } ?: title
            episodeName.isNullOrBlank() -> if (season != null) "Season $season Episode $episode" else "Episode $episode"
            season != null -> "Season $season Episode $episode - $episodeName"
            else -> "Episode $episode - $episodeName"
        }
    )

    /** [base] made distinct for row [id] when another row already owns the plain name. */
    fun withId(base: String, id: Long): String = "$base [$id]"

    /** [relative] under [root], or an error when it would leave it (a crafted title can't climb out). */
    fun resolveInside(root: File, relative: String): File {
        val base = root.canonicalFile
        val file = File(base, relative).canonicalFile
        require(file.toPath().startsWith(base.toPath()) && file != base) { "Download path escapes the downloads folder" }
        return file
    }

    /** Whether [file] lies under [root]; the file route serves only those. */
    fun isInside(root: File, file: File): Boolean = file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())

    private const val VIDEO = "mp4|mkv|webm|avi|mov|m4v|flv|ts|m2ts|mts|wmv|mpg|mpeg|3gp|ogv|ogm|mka|m4a|mp3|aac|opus|ogg|flac|wav"
    /** The extensions subtitles are saved with. */
    val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa", "sub", "ttml", "dfxp", "sbv", "smi", "sup", "idx")
    private const val SUBTITLE = "srt|vtt|ass|ssa|sub|ttml|dfxp|sbv|smi|sup|idx"
    private const val MARKER = """(?:\.(?:part|ytdl|aria2|temp)|\.part-Frag\d+)"""
    private val IC = RegexOption.IGNORE_CASE

    // What follows "<base>." for a file this download wrote: the video, a subtitle ("<label>.<ext>", the label has no dots),
    // or a partial: yt-dlp's `.part`/`.ytdl`/fragments and `.fNNN.<ext>` streams, aria2c's control file.
    private val OWN_VIDEO = Regex("""(?:$VIDEO)""", IC)
    private val OWN_SUBTITLE = Regex("""[^.]+\.(?:$SUBTITLE)""", IC)
    // `temp.<ext>` is yt-dlp's remux target while it merges/remuxes (`X.temp.mkv`), before it moves it to `X.mkv`.
    private val OWN_PARTIAL = Regex("""(?:(?:$VIDEO)$MARKER+|temp\.(?:$VIDEO)(?:$MARKER)*|f\d+\.\w+(?:$MARKER)*)""", IC)

    private fun ownFiles(dir: File, base: String): List<File> {
        val prefix = "$base."
        return dir.listFiles().orEmpty().filter { f ->
            val rest = f.name.removePrefix(prefix)
            f.isFile && f.name.startsWith(prefix) &&
                (OWN_VIDEO.matches(rest) || OWN_SUBTITLE.matches(rest) || OWN_PARTIAL.matches(rest))
        }
    }

    /** Leftovers of an unfinished download of [base] in [dir]: yt-dlp's `.part`/`.ytdl`/fragments, aria2c's control file. */
    fun partialFiles(dir: File, base: String): List<File> {
        val files = ownFiles(dir, base)
        // aria2c writes straight into the final name and marks it unfinished with a `.aria2` control file beside it.
        val controlled = files.filter { it.name.endsWith(".aria2") }.map { it.name.removeSuffix(".aria2") }.toSet()
        return files.filter { f -> f.name in controlled || OWN_PARTIAL.matches(f.name.removePrefix("$base.")) }
    }

    /**
     * The complete videos called [base] in [dir], whoever they belong to: downloading to that name would write into them.
     * One with an aria2c control file beside it is unfinished and doesn't count. Case is ignored, as some file systems do.
     */
    fun finishedVideos(dir: File, base: String): List<File> {
        val names = dir.list().orEmpty().toSet()
        return names.filter { it.startsWith("$base.", ignoreCase = true) && OWN_VIDEO.matches(it.substring(base.length + 1)) && "$it.aria2" !in names }.map { File(dir, it) }
    }

    /** Every file belonging to [base] in [dir]: the video, its subtitles and any partial files; not another title that merely starts with it. */
    fun allFiles(dir: File, base: String): List<File> = ownFiles(dir, base)
}
