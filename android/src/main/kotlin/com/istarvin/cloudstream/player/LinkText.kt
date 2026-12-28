package com.istarvin.cloudstream.player

import java.util.Locale

// How the player and the remote word what the server and the stream say in ids and shorthand. All but the last match
// web/src/lib/link-text.ts.

private val STREAMS = mapOf("M3U8" to "HLS", "VIDEO" to "Direct file", "DASH" to "DASH", "TORRENT" to "Torrent", "MAGNET" to "Torrent")

/** The language a tag stands for, with its variant; one nobody has named is shown as it came. */
fun languageName(tag: String): String = Locale.forLanguageTag(tag.replace('_', '-')).getDisplayName(Locale.ENGLISH).ifBlank { tag }

/** "Stereo", "5.1": the speakers a channel count stands for. */
fun speakerLayout(channels: Int): String? = when {
    channels <= 0 -> null
    channels == 1 -> "Mono"
    channels == 2 -> "Stereo"
    channels == 6 -> "5.1"
    channels == 8 -> "7.1"
    else -> "$channels channels"
}

/** How a link streams; a type that isn't known is shown as it came. */
fun streamType(type: String): String = STREAMS[type] ?: type

/** A source's record with this provider, readable on its own. */
fun recordText(successes: Int, failures: Int): String {
    val total = successes + failures
    return if (total > 0) "Worked $successes of $total times" else "Not tried yet"
}

/**
 * What a link's name adds under its source's heading: the name without the source in front, or nothing when it is only
 * the source.
 */
fun linkLabel(source: String, name: String): String {
    if (!name.startsWith(source)) return name
    val rest = name.removePrefix(source)
    val between = { c: Char -> c.isWhitespace() || c in "·:|-" }
    // A longer word that merely begins like the source stays whole.
    return if (rest.isEmpty() || between(rest.first())) rest.trimStart(between) else name
}

/** "1 link", "3 links". */
fun count(n: Int, noun: String): String = "$n $noun${if (n == 1) "" else "s"}"

/** An audio or subtitle track: its language in words and what the file calls it, else "Audio 2". Never blank. */
fun trackName(label: String?, language: String?, number: Int, kind: String = "Audio"): String {
    fun known(text: String?) = text?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
    val tag = known(language)
    // With its variant, so "Spanish (Spain)" and "Spanish (Latin America)" don't read the same.
    val words = tag?.let(::languageName)
    val own = known(label)
    return when {
        words == null -> own ?: "$kind $number"
        own == null || own.equals(tag, ignoreCase = true) || words.contains(own, ignoreCase = true) -> words
        own.contains(words.substringBefore(" ("), ignoreCase = true) -> own
        else -> "$words · $own"
    }
}

/** Speakers, and the surround format when it has a name people know; codec ids say nothing to anybody. */
fun audioDetail(mime: String?, channels: Int): String? {
    val layout = speakerLayout(channels)
    val format = when (mime) {
        "audio/ac3", "audio/eac3" -> "Dolby Digital"
        "audio/eac3-joc" -> "Dolby Atmos"
        "audio/ac4" -> "Dolby AC-4"
        "audio/true-hd" -> "Dolby TrueHD"
        "audio/vnd.dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd;profile=p2" -> "DTS"
        else -> null
    }
    return listOfNotNull(layout, format).joinToString(" · ").ifEmpty { null }
}
