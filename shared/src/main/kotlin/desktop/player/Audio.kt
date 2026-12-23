package desktop.player

/**
 * Language names and codes as they appear on tracks and subtitles ("ja", "jpn", "Japanese", "ja-JP", "JA · Japanese"),
 * reduced to one ISO 639-1 code. web/src/lib/player/audio.ts repeats this table; keep them in step
 * (testdata/audio-cases.json covers both).
 */
object Languages {
    /** Code → the other codes and names it goes by. Names are matched as whole words inside labels. */
    private val table: Map<String, List<String>> = mapOf(
        "en" to listOf("eng", "english"),
        "ja" to listOf("jpn", "jp", "japanese", "nihongo"),
        "zh" to listOf("zho", "chi", "cmn", "yue", "chinese", "mandarin", "cantonese", "putonghua"),
        "ko" to listOf("kor", "korean", "hangul"),
        "hi" to listOf("hin", "hindi"),
        "ta" to listOf("tam", "tamil"),
        "te" to listOf("tel", "telugu"),
        "ml" to listOf("mal", "malayalam"),
        "kn" to listOf("kan", "kannada"),
        "bn" to listOf("ben", "bengali", "bangla"),
        "mr" to listOf("mar", "marathi"),
        "pa" to listOf("pan", "punjabi"),
        "gu" to listOf("guj", "gujarati"),
        "ur" to listOf("urd", "urdu"),
        "es" to listOf("spa", "spanish", "castilian", "latino"),
        "pt" to listOf("por", "portuguese"),
        "fr" to listOf("fre", "fra", "french"),
        "de" to listOf("ger", "deu", "german"),
        "it" to listOf("ita", "italian"),
        "ru" to listOf("rus", "russian"),
        "tr" to listOf("tur", "turkish"),
        "ar" to listOf("ara", "arabic"),
        "fa" to listOf("per", "fas", "persian", "farsi"),
        "th" to listOf("tha", "thai"),
        "vi" to listOf("vie", "vietnamese"),
        "id" to listOf("ind", "indonesian"),
        "ms" to listOf("may", "msa", "malay"),
        "tl" to listOf("fil", "tgl", "tagalog", "filipino"),
        "pl" to listOf("pol", "polish"),
        "nl" to listOf("dut", "nld", "dutch"),
        "sv" to listOf("swe", "swedish"),
        "da" to listOf("dan", "danish"),
        "no" to listOf("nor", "nob", "nno", "norwegian"),
        "fi" to listOf("fin", "finnish"),
        "cs" to listOf("cze", "ces", "czech"),
        "el" to listOf("gre", "ell", "greek"),
        "he" to listOf("heb", "iw", "hebrew"),
        "hu" to listOf("hun", "hungarian"),
        "ro" to listOf("rum", "ron", "romanian"),
        "uk" to listOf("ukr", "ukrainian"),
    )

    private val codes = table.keys
    private val aliases: Map<String, String> = table.flatMap { (code, names) -> names.map { it to code } }.toMap()
    private val words = Regex("[\\p{L}\\p{N}]+")
    /** Ends the code in a tag or label: "en-US", "en - CC", "en (SDH)", "en.forced". */
    private val codeEnd = Regex("[-_.,/|·(\\[]")
    /** The number that tells same-language entries apart ("EN 2"). */
    private val counter = Regex("\\s*[0-9]+$")

    /** The ISO 639-1 code for a language [code] ("jpn", "ja-JP", "zh_Hans", "Japanese") and/or a free-text [label]. */
    fun normalize(code: String?, label: String? = null): String? {
        val tag = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "und" && it != "mul" && it != "zxx" }
        if (tag != null) {
            val primary = tag.split(codeEnd, 2).first().trim().replace(counter, "")
            if (primary in codes) return primary
            aliases[primary]?.let { return it }
            // A whole name or a label ("Japanese (Dub)") given as the language.
            fromWords(tag)?.let { return it }
        }
        return label?.let { fromWords(it.lowercase()) }
    }

    /** The first word of [text] that is a language name; short or ambiguous aliases ("mar", "ind", "fil") never count in a sentence. */
    private fun fromWords(text: String): String? =
        words.findAll(text).map { it.value }.firstNotNullOfOrNull { t -> aliases[t]?.takeIf { t.length > 3 || t in strongShort } }

    private val strongShort = setOf("eng", "jpn", "kor", "chi", "zho", "cmn", "yue", "hin", "jp", "spa", "fre", "fra", "ger", "deu", "rus")
}

/** One audio track as a player reports it. */
data class AudioTrackInfo(
    val lang: String? = null,
    val label: String? = null,
    /** The stream marks it as its default (HLS DEFAULT, Matroska default flag, ExoPlayer SELECTION_FLAG_DEFAULT). */
    val default: Boolean = false,
    /** The stream's role says main content (DASH `main`, ExoPlayer ROLE_FLAG_MAIN). */
    val main: Boolean = false,
    /** The stream's role says a dub (DASH `dub`, ExoPlayer ROLE_FLAG_DUB). */
    val dub: Boolean = false,
    /** A commentary or audio-description track, never a good default. */
    val auxiliary: Boolean = false,
)

/**
 * Which audio track to start with: the one in the title's original language, as films are meant to be heard, unless
 * the viewer chose the dub. web/src/lib/player/audio.ts (pickAudio) repeats this rule; keep them in step.
 */
object AudioPreference {
    private val animeTypes = setOf("anime", "animemovie", "ova")

    /** Tag words that name the country or language a title comes from. */
    private val originHints: List<Pair<Regex, String>> = listOf(
        "donghua|chinese|c-?drama|mandarin|cantonese|hong kong|taiwan|mainland china" to "zh",
        "korean|k-?drama|korea|manhwa|aeni" to "ko",
        "japanese|j-?drama|japan|tokusatsu" to "ja",
        "bollywood|hindi" to "hi",
        "tollywood|telugu" to "te",
        "kollywood|tamil" to "ta",
        "mollywood|malayalam" to "ml",
        "thai|thailand" to "th",
        "turkish|turkey" to "tr",
        "spanish|spain|latin american" to "es",
        "french|france" to "fr",
        "german|germany" to "de",
        "italian|italy" to "it",
        "russian|russia" to "ru",
        "filipino|philippines" to "tl",
    ).map { (words, code) -> Regex("(^|[^\\p{L}])($words)([^\\p{L}]|$)", RegexOption.IGNORE_CASE) to code }

    /** Languages Asian dramas are made in; used when nothing says which. */
    private val asianOriginals = setOf("ko", "zh", "ja", "th", "vi", "id", "ms", "tl")

    /** Languages that are mostly heard as dubs of foreign shows and films. */
    private val dubTargets = setOf(
        "hi", "ta", "te", "ml", "kn", "bn", "mr", "pa", "gu", "ur", "ru", "pt", "de", "tr", "ar", "id", "vi", "pl", "fa", "ms", "tl", "uk", "it",
    )

    private val originalLabel = Regex("(^|[^\\p{L}])(original|orig|vo)([^\\p{L}]|$)", RegexOption.IGNORE_CASE)
    private val dubLabel = Regex("(^|[^\\p{L}])(dub|dubbed|dubbing|dublado|doblaje)([^\\p{L}]|$)", RegexOption.IGNORE_CASE)
    /** Tags that name the languages a release was dubbed into ("Hindi Dubbed", "Dual Audio Hindi"), not where it comes from. */
    private val dubTag = Regex("(^|[^\\p{L}])(dub|dubbed|dubbing|dublado|doblaje|dual|multi)([^\\p{L}]|$)", RegexOption.IGNORE_CASE)
    private val auxiliaryLabel = Regex("commentary|audio description|descriptive|visually impaired|(^|[^\\p{L}])ad([^\\p{L}]|$)", RegexOption.IGNORE_CASE)

    /** The language a title was made in, as far as its type and tags say; null when they don't. */
    fun originalLanguage(type: String?, tags: List<String>): String? {
        val hinted = tags.filterNot(dubTag::containsMatchIn).firstNotNullOfOrNull { tag -> originHints.firstOrNull { (re, _) -> re.containsMatchIn(tag) }?.second }
        if (hinted != null) return hinted
        return if (type?.lowercase() in animeTypes) "ja" else null
    }

    fun isAnime(type: String?, kind: String?) = kind == "anime" || type?.lowercase() in animeTypes

    /**
     * The index of the track to play, or null when there is nothing to choose between. [original] is the title's
     * [originalLanguage]; [dubbed] is a viewer who picked the dubbed version of an episode; [chosen] is the language
     * the viewer picked by hand earlier for this title.
     */
    fun pick(tracks: List<AudioTrackInfo>, original: String?, type: String? = null, dubbed: Boolean = false, chosen: String? = null): Int? {
        if (tracks.size < 2) return null
        val scores = tracks.map { score(it, original, type, dubbed, chosen) }
        val best = scores.max()
        return scores.indexOf(best)
    }

    private fun score(t: AudioTrackInfo, original: String?, type: String?, dubbed: Boolean, chosen: String?): Int {
        val lang = Languages.normalize(t.lang, t.label)
        val label = t.label.orEmpty()
        var s = 0
        if (t.auxiliary || auxiliaryLabel.containsMatchIn(label)) s -= 10_000
        if (chosen != null && lang == chosen) s += 20_000
        if (dubbed && lang == "en") s += 5_000
        if (!dubbed) {
            if (originalLabel.containsMatchIn(label)) s += 300
            if (t.dub || dubLabel.containsMatchIn(label)) s -= 300
        }
        if (t.main) s += 60
        if (t.default) s += 150
        s += when {
            lang == null -> 0
            !dubbed && original != null && lang == original -> 1_000
            original == null && type?.lowercase() == "asiandrama" && lang in asianOriginals -> 700
            lang == "en" -> 400
            lang in setOf("ja", "ko", "zh") -> 300
            lang in dubTargets -> 0
            else -> 150
        }
        return s
    }
}

/** An in-stream (HLS/DASH rendition or muxed) subtitle track. */
data class EmbeddedSubInfo(val lang: String? = null, val label: String? = null, val default: Boolean = false, val forced: Boolean = false)

object EmbeddedSubtitlePreference {
    private val sdh = Regex("sdh|(^|[^\\p{L}])cc([^\\p{L}]|$)|hearing|caption", RegexOption.IGNORE_CASE)
    private val signs = Regex("signs|songs|karaoke|commentary", RegexOption.IGNORE_CASE)

    /**
     * The index of the English track to show, or null. A full track is timed to the very file being played, so it
     * beats any side-loaded one; for a dub only a forced one (signs and songs) is wanted. web/src/lib/player/audio.ts
     * (pickEmbeddedSub) repeats this rule; keep them in step.
     */
    fun pick(tracks: List<EmbeddedSubInfo>, dubbed: Boolean): Int? {
        val english = tracks.withIndex().filter { (_, t) -> Languages.normalize(t.lang, t.label) == "en" }
        val pool = if (dubbed) english.filter { it.value.forced } else english.filter { !it.value.forced && !signs.containsMatchIn(it.value.label.orEmpty()) }
        return pool.maxByOrNull { (i, t) ->
            (if (t.default) 100 else 0) + (if (sdh.containsMatchIn(t.label.orEmpty())) 0 else 50) - i
        }?.index
    }
}
