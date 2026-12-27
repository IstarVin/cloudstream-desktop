package desktop.download

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.getFolderPrefix
import com.lagradost.cloudstream3.isEpisodeBased
import java.io.File
import java.security.MessageDigest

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

    /**
     * Where the unfinished download of row [id] lives, inside the folder its video ends up in (so finishing is a rename):
     * hidden, so nothing that watches the folder takes half a video for a whole one, and its own, so deleting it can't
     * touch another file.
     */
    fun workDir(folder: File, id: Long): File = File(folder, ".cs-$id")

    /** What the tools call the files of [item]'s download through one link: another item or link never continues them. */
    fun stem(item: String, link: String): String =
        MessageDigest.getInstance("SHA-1").digest("$item\n$link".toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    private const val VIDEO = "mp4|mkv|webm|avi|mov|m4v|flv|ts|m2ts|mts|wmv|mpg|mpeg|3gp|ogv|ogm|mka|m4a|mp3|aac|opus|ogg|flac|wav"
    /** The extensions subtitles are saved with. */
    val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa", "sub", "ttml", "dfxp", "sbv", "smi", "sup", "idx")
    private const val MARKER = """(?:\.(?:part|ytdl|aria2|temp)|\.part-Frag\d+)"""
    private val IC = RegexOption.IGNORE_CASE

    // What follows "<base>.": the video, or a subtitle ("<label>.<ext>", the label has no dots).
    private val OWN_VIDEO = Regex("""(?:$VIDEO)""", IC)
    private val OWN_SUBTITLE = Regex("""([^.]+)\.(?:${SUBTITLE_EXTENSIONS.joinToString("|")})""", IC)
    // `temp.<ext>` is yt-dlp's remux target while it merges/remuxes (`X.temp.mkv`), before it moves it to `X.mkv`.
    private val OWN_PARTIAL = Regex("""(?:(?:$VIDEO)$MARKER+|temp\.(?:$VIDEO)(?:$MARKER)*|f\d+\.\w+(?:$MARKER)*)""", IC)

    /** The files in [dir] called "[base].<rest>" whose rest matches [pattern]; not another title that merely starts with it. */
    private fun named(dir: File, base: String, pattern: Regex): List<File> =
        dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("$base.") && pattern.matches(it.name.substring(base.length + 1)) }

    /** The language a file called [name] is labelled with, when it is a subtitle of the video [base]. */
    fun subtitleLabel(name: String, base: String): String? =
        if (name.startsWith("$base.")) OWN_SUBTITLE.matchEntire(name.substring(base.length + 1))?.groupValues?.get(1) else null

    /** The subtitles beside the video [base] in [dir], with the language each is labelled with. */
    fun subtitles(dir: File, base: String): List<Pair<String, File>> =
        dir.listFiles().orEmpty().filter { it.isFile }.mapNotNull { file -> subtitleLabel(file.name, base)?.let { it to file } }.sortedBy { it.second.name }

    /**
     * Leftovers of an unfinished download of [base] by an earlier server (0.0.15 and before), whose tools wrote beside the
     * finished files under the video's own name: yt-dlp's `.part`/`.ytdl`/fragments, and aria2c's file with its `.aria2`.
     */
    fun partialFiles(dir: File, base: String): List<File> {
        val files = named(dir, base, OWN_PARTIAL)
        // aria2c wrote straight into the final name and marked it unfinished with a `.aria2` control file beside it.
        return files + files.filter { it.name.endsWith(".aria2") }.map { File(dir, it.name.removeSuffix(".aria2")) }.filter { it.isFile }
    }

    /** Whether [dir] has a video called [base], complete or not and whoever it belongs to. Case is ignored, as some file systems do. */
    fun taken(dir: File, base: String): Boolean = taken(dir.list().orEmpty().asList(), base)

    /** The same for a folder with these [names] in it. */
    fun taken(names: List<String>, base: String): Boolean =
        names.any { it.startsWith("$base.", ignoreCase = true) && OWN_VIDEO.matches(it.substring(base.length + 1)) }
}
