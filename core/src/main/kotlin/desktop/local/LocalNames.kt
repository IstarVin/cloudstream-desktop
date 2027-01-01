package desktop.local

import java.text.Normalizer
import java.util.Calendar

/** What the videos of a folder are, which decides how their names are read. */
enum class LocalKind(val id: String) {
    /** An episode where the name says so, else a film. */
    AUTO("auto"),
    MOVIES("movies"),
    SHOWS("shows"),
    /** Videos that no database knows, each a title of its own under the name of its file. */
    OTHER("other");

    companion object {
        fun of(id: String): LocalKind = entries.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown kind of folder $id")
    }
}

/** What the name of a video file and the folders it is in say about it. */
data class LocalName(
    val title: String,
    val year: Int? = null,
    val show: Boolean = false,
    val season: Int? = null,
    /** Null for a video of a show that doesn't say which episode it is. */
    val episode: Int? = null,
    /** The last one of a file with several episodes. */
    val lastEpisode: Int? = null,
    val episodeName: String? = null,
    /** The height of the picture. */
    val quality: Int? = null,
    /** Ids in the name, as Jellyfin and Plex write them: `{tmdb-603}`, `[imdbid-tt0133093]`. */
    val tmdbId: Int? = null,
    val imdbId: String? = null,
)

/** Reads the names of video files, as people, release groups and this server's own downloads write them. */
object LocalNames {
    val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "flv", "ts", "m2ts", "mts", "wmv", "mpg", "mpeg", "3gp", "ogv", "ogm")

    private val IC = RegexOption.IGNORE_CASE
    /** Between words in a file name. */
    private const val GAP = """[ ._\-]"""

    private val TMDB_ID = Regex("""[\[{(]tmdb(?:id)?[-=](\d+)[])}]""", IC)
    private val IMDB_ID = Regex("""(?<![a-z0-9])(tt\d{7,9})(?!\d)""", IC)
    private val ID_TAG = Regex("""[\[{(](?:tmdb|imdb|tvdb|anidb)(?:id)?[-=][^])}]*[])}]""", IC)
    private val GROUP = Regex("""^\s*\[[^]]*]$GAP*""")

    private val EPISODES = listOf(
        // S01E02, S01E02E03, S01E02-E03, S01E02-03
        Regex("""(?<![a-z0-9])s(\d{1,4})$GAP*e(\d{1,4})(?:(?:$GAP*e|-)(\d{1,3})(?![\dpi]))?""", IC),
        // 1x02
        Regex("""(?<![a-z0-9])(\d{1,2})x(\d{2,3})(?![a-z0-9])""", IC),
        // Season 1 Episode 2
        Regex("""(?<![a-z0-9])season$GAP*(\d{1,4})$GAP*episode$GAP*(\d{1,4})(?!\d)""", IC),
    )
    private val EPISODE_WORD = Regex("""(?<![a-z0-9])(?:episode|ep|e)$GAP*(\d{1,4})(?![\da-z])""", IC)
    private val EPISODE_FIRST = Regex("""^(?:episode|ep)$GAP*(\d{1,4})(?![\da-z])""", IC)
    private val NUMBER_FIRST = Regex("""^(\d{1,4})(?:$GAP+|$)""")
    private val NUMBER_LAST = Regex("""^(.*?\S)[ ._]+-[ ._]+(\d{1,4})(?:v\d)?(?=[ ._\[(]|$)""", IC)
    private val AIR_DATE = Regex("""(?<!\d)((?:19|20)\d\d)$GAP([01]\d)$GAP([0-3]\d)(?!\d)""")

    private val SEASON_FOLDER = Regex("""^(?:season|series|s)$GAP*(\d{1,4})(?:[ ._\-(\[].*)?$""", IC)
    private val SPECIALS_FOLDER = Regex("""^specials?$""", IC)
    private val TITLED_SEASON_FOLDER = Regex("""^(.+?)$GAP+(?:season$GAP*|s)(\d{1,2})(?:[ ._\-(\[].*)?$""", IC)
    private val SEASON_LAST = Regex("""^(.+?)$GAP+(?:season$GAP*(\d{1,2})|s(\d{1,2})|(\d)(?:st|nd|rd|th)${GAP}season)$""", IC)

    private val YEAR_IN_BRACKETS = Regex("""[(\[]((?:19|20)\d\d)[)\]]""")
    private val YEAR = Regex("""(?<![\dA-Za-z])((?:19|20)\d\d)(?![\dA-Za-z])""")
    /** What only stands behind a title, never in one. */
    private val RELEASE = Regex(
        """(?<![a-z0-9])(?:\d{3,4}[pi]|\d{3,4}x\d{3,4}|4k|uhd|blu-?ray|bd-?rip|br-?rip|bd-?remux|remux|web-?dl|web-?rip|hdtv|hdtvrip|dvd-?rip|dvdscr|hd-?rip|""" +
            """hdcam|x26[45]|h[ .]?26[45]|hevc|av1|xvid|divx|(?:8|10)-?bit|hdr(?:10)?\+?|dts(?:-hd)?|dd[p+]?[257][ .]1|aac(?:2[ .]0)?|e?ac3|truehd|atmos|cd\d)(?![a-z0-9])""",
        IC,
    )
    /** Words of a release that could be part of a title too, and so only go from the end of one. */
    private val EDITION = Regex("""(?:$GAP+|[\[(])(?:extended|unrated|uncut|remastered|theatrical|imax|proper|repack|internal|multi|dubbed|subbed|dual[ ._-]audio|directors?[ ._-]cut|(?:extended|theatrical|final)[ ._-]cut|complete)[])]?$""", IC)
    private val ACRONYM = Regex("""(?<![A-Za-z])[A-Za-z](?:\.[A-Za-z])+(?![A-Za-z])\.?""")
    private val QUALITY = Regex("""(?<![a-z0-9])(?:(\d{3,4})[pi]|\d{3,4}x(\d{3,4})|(4k|uhd))(?![a-z0-9])""", IC)

    private val EXTRA_FOLDERS = setOf("sample", "samples", "extras", "extra", "featurettes", "trailers", "behind the scenes", "deleted scenes", "interviews", "scenes", "shorts", "bonus")
    private val EXTRA_FILE = Regex("""(?:^|$GAP)(?:sample|trailer|featurette|behindthescenes|deleted)$""", IC)

    /** Whether the video called [file] in [folders] (from the library's folder down) is a sample, a trailer or the like, and no title. */
    fun isExtra(folders: List<String>, file: String): Boolean =
        folders.any { it.lowercase() in EXTRA_FOLDERS } || EXTRA_FILE.containsMatchIn(file.substringBeforeLast('.'))

    /** Reads the name [file] of a video in [folders], which are below the library's folder called [root]. */
    fun parse(root: String, folders: List<String>, file: String, kind: LocalKind): LocalName {
        val stem = file.substringBeforeLast('.')
        val quality = (listOf(stem) + folders.asReversed()).firstNotNullOfOrNull(::quality)
        if (kind == LocalKind.OTHER) return LocalName(stem.trim(), quality = quality)
        // The nearest name wins: a file's over its folder's.
        val names = listOf(stem) + folders.asReversed()
        val tmdb = names.firstNotNullOfOrNull { TMDB_ID.find(it) }?.groupValues?.get(1)?.toIntOrNull()
        val imdb = names.firstNotNullOfOrNull { IMDB_ID.find(it) }?.groupValues?.get(1)?.lowercase()
        val read = (if (kind == LocalKind.MOVIES) null else episode(root, folders, stem, kind == LocalKind.SHOWS)) ?: film(folders, stem)
        return read.copy(quality = quality, tmdbId = tmdb, imdbId = imdb)
    }

    private fun film(folders: List<String>, stem: String): LocalName {
        val own = title(stem)
        val folder = folders.lastOrNull()?.let(::title)
        // `The Matrix (1999)/matrix.mkv`: of the two, the name with a year was written with more care.
        val named = if (own.second == null && folder?.second != null) folder else own
        return LocalName(named.first.ifEmpty { stem.trim() }, named.second)
    }

    /** Null when nothing says that it is an episode, unless it [must] be one. */
    private fun episode(root: String, folders: List<String>, stem: String, must: Boolean): LocalName? {
        val seasonAt = folders.indexOfLast { seasonOf(it) != null }
        val seasonFolder = folders.getOrNull(seasonAt)?.let(::seasonOf)
        val name = ID_TAG.replace(stem, " ").trim()
        val plain = GROUP.replace(name, "")
        val grouped = plain.length < name.length

        var before = ""
        var after = ""
        var season: Int? = null
        var episode: Int? = null
        var last: Int? = null
        fun take(at: MatchResult, inSeason: Int?, number: Int?) {
            before = plain.substring(0, at.range.first)
            after = plain.substring(at.range.last + 1)
            season = inSeason
            episode = number
        }

        val full = EPISODES.firstNotNullOfOrNull { it.find(plain) }
        if (full != null) {
            take(full, full.groupValues[1].toInt(), full.groupValues[2].toInt())
            last = full.groupValues.getOrNull(3)?.toIntOrNull()?.takeIf { it > checkNotNull(episode) }
        } else {
            val sure = must || seasonFolder != null
            val date = AIR_DATE.find(plain)?.takeIf { must }
            val first = EPISODE_FIRST.find(plain) ?: if (sure) NUMBER_FIRST.find(plain)?.takeIf { YEAR.matchEntire(it.groupValues[1]) == null } else null
            val word = if (sure) EPISODE_WORD.find(plain) else null
            val dash = if (sure || grouped) NUMBER_LAST.find(plain) else null
            when {
                // A show of every day has no numbers in its names, but the day it was on.
                date != null -> {
                    take(date, null, null)
                    after = ""
                }
                first != null -> take(first, null, first.groupValues[1].toInt())
                word != null -> take(word, null, word.groupValues[1].toInt())
                dash != null -> {
                    take(dash, null, dash.groupValues[2].toInt())
                    before = dash.groupValues[1]
                }
                !sure -> return null
                // Its name is what the video is called, unless there is no folder to name the show.
                else -> before = if (folders.isEmpty()) plain else ""
            }
            if (episode == null) {
                val (show, year) = showOf(root, folders, seasonAt, before)
                return LocalName(show, year, show = true, season = seasonFolder?.second, episodeName = date?.groupValues?.drop(1)?.joinToString("-") ?: title(plain).first.ifEmpty { stem })
            }
        }
        // `Title S2 - 05`
        SEASON_LAST.find(title(before).first)?.takeIf { season == null }?.let { m ->
            before = m.groupValues[1]
            season = m.groupValues.drop(2).firstNotNullOf { it.toIntOrNull() }
        }
        val (show, year) = showOf(root, folders, seasonAt, before)
        return LocalName(
            show, year, show = true, season = season ?: seasonFolder?.second ?: 1, episode = episode, lastEpisode = last,
            episodeName = episodeName(after),
        )
    }

    /** The title before the season in the name of a season's folder, null without one, and the season. Null when it isn't one. */
    private fun seasonOf(folder: String): Pair<String?, Int>? {
        if (SPECIALS_FOLDER.matches(folder.trim())) return null to 0
        SEASON_FOLDER.find(folder.trim())?.let { return null to it.groupValues[1].toInt() }
        return TITLED_SEASON_FOLDER.find(folder.trim())?.let { it.groupValues[1] to it.groupValues[2].toInt() }
    }

    /** The show's name and year: of someone who sorts by seasons the folder's, else what stands [before] the episode's number. */
    private fun showOf(root: String, folders: List<String>, seasonAt: Int, before: String): Pair<String, Int?> {
        val own = title(before)
        val sorted = if (seasonAt < 0) null else folders[seasonAt].let(::seasonOf)?.first ?: folders.getOrNull(seasonAt - 1) ?: root
        val folder = (sorted ?: folders.lastOrNull() ?: root).let(::title)
        return when {
            folder.first.isNotEmpty() && (sorted != null || own.first.isEmpty()) -> folder
            own.first.isEmpty() -> root to null
            // The folder may know the year of the same show.
            own.second == null && key(folder.first) == key(own.first) -> own.first to folder.second
            else -> own
        }
    }

    private fun episodeName(after: String): String? {
        val cut = RELEASE.find(after)?.range?.first ?: after.length
        val name = after.substring(0, cut).substringBefore('[').trim(*TRIM)
        return spaced(EDITION.replace(name, "")).takeIf { it.any(Char::isLetterOrDigit) }
    }

    /** The title in [name] without what a release adds to it, and its year. */
    private fun title(name: String): Pair<String, Int?> {
        val plain = GROUP.replace(ID_TAG.replace(name, " "), "").trim()
        val limit = Calendar.getInstance().get(Calendar.YEAR) + 1
        val release = RELEASE.find(plain)?.range?.first ?: plain.length
        // The last one before the release, and never what the title begins with: `2012.2009.1080p`, `1917 (2019)`.
        fun year(pattern: Regex) = pattern.findAll(plain).lastOrNull { it.range.first in 1 until release && it.groupValues[1].toInt() <= limit }
        val year = year(YEAR_IN_BRACKETS) ?: year(YEAR)
        var title = plain.substring(0, minOf(year?.range?.first ?: release, release)).trim(*TRIM)
        if (year != null || release < plain.length) while (true) title = EDITION.replace(title, "").trim(*TRIM).takeIf { it.isNotEmpty() && it != title } ?: break
        return spaced(title).ifEmpty { spaced(plain) } to year?.groupValues?.get(1)?.toInt()
    }

    /** Dots and underscores stand for spaces in a name that has none. */
    private fun spaced(name: String): String {
        val dotted = ' ' !in name.trim()
        val text = if (!dotted) name else {
            val kept = ACRONYM.findAll(name).flatMapTo(HashSet()) { m -> m.range.filter { name[it] == '.' } }
            // The dot behind an acronym ends it and begins the next word.
            val ends = ACRONYM.findAll(name).mapTo(HashSet()) { it.range.last }.filterTo(HashSet()) { name[it] == '.' }
            buildString { name.forEachIndexed { i, c -> if (c != '.') append(c) else { if (i in kept) append('.'); if (i !in kept || i in ends) append(' ') } } }
        }
        return text.replace('_', ' ').replace(Regex("""\s+"""), " ").trim(*TRIM)
    }

    private fun quality(name: String): Int? = QUALITY.findAll(name).firstNotNullOfOrNull { m ->
        val height = m.groupValues[1].ifEmpty { m.groupValues[2] }.toIntOrNull() ?: 2160
        height.takeIf { it in 100..4320 }
    }

    private val TRIM = charArrayOf(' ', '-', '_', ',', '(', '[', '{', '–', '.')
    private val MARKS = Regex("""\p{M}+""")
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")

    /** What is left of a [title] for comparing: no case, accents, spaces or signs. */
    fun key(title: String): String =
        NOT_WORD.replace(MARKS.replace(Normalizer.normalize(title.lowercase().replace("&", "and"), Normalizer.Form.NFD), ""), "")
}
