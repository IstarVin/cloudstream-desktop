package desktop.player

import kotlinx.serialization.Serializable

/**
 * When auto-play picks a link, as in Cloudstream: as soon as a link reaches the profile's [SourceProfile.autoPlayPriority], or
 * right away on fallback. Otherwise it keeps waiting while links resolve, and takes the best one once they're all in.
 */
object AutoPlay {
    fun ready(fallback: Boolean, done: Boolean, bestPriority: Int, profile: SourceProfile): Boolean =
        fallback || done || bestPriority >= profile.autoPlayPriority
}

/** Source labels are supplied by some aggregate providers as a suffix, e.g. "English (Reanime)". */
object SubtitlePreference {
    private val sourceLabel = Regex("[\\(\\[]([^()\\[\\]]+)[)\\]]\\s*$")

    fun matchesSource(language: String, source: String, name: String): Boolean {
        val label = sourceLabel.find(language)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return listOf(source, name).any { value ->
            value.equals(label, ignoreCase = true) ||
                (value.startsWith(label, ignoreCase = true) && value.getOrNull(label.length)?.isLetterOrDigit() == false)
        }
    }

    /** "English (Reanime)" as "English" and "Reanime"; the source is null when the label has no such suffix. */
    fun split(language: String): Pair<String, String?> {
        val match = sourceLabel.find(language) ?: return language to null
        val label = match.groupValues[1].trim().takeIf { it.isNotEmpty() } ?: return language to null
        return (language.substring(0, match.range.first).trim().ifEmpty { language }) to label
    }

    /**
     * English first, then this link's source within each language group; other sources only once [done].
     * web/src/lib/player/rules.ts (orderSubtitles) repeats this rule; keep them in step.
     */
    fun <T> order(subtitles: List<T>, source: String, name: String, done: Boolean, lang: (T) -> String): List<T> {
        val matching = subtitles.filter { matchesSource(lang(it), source, name) }
        val ordered = if (done) matching + subtitles.filterNot { it in matching } else matching
        return ordered.sortedBy { if (preferredLanguage(lang(it))) 0 else 1 }
    }

    /** Subtitles split for a picker: the preferred language, then every other language by name. */
    data class Sections<T>(val preferred: List<T>, val other: List<T>)

    /** Within each section this link's source comes first, then the order the provider gave (others by language). */
    fun <T> sections(subtitles: List<T>, source: String, name: String, lang: (T) -> String): Sections<T> {
        val (preferred, other) = order(subtitles, source, name, true, lang).partition { preferredLanguage(lang(it)) }
        return Sections(preferred, other.sortedBy { split(lang(it)).first.lowercase() }
            .sortedBy { if (matchesSource(lang(it), source, name)) 0 else 1 })
    }

    /** In a preferred language (English for now), by label or tag. */
    fun preferredLanguage(lang: String, tag: String? = null): Boolean =
        Languages.normalize(lang) == "en" || Languages.normalize(tag) == "en"
}

/** A part of an episode the player can skip: an opening, ending or recap. */
@Serializable
data class SkipRange(
    /** op | ed | recap */
    val type: String,
    val start: Double,
    val end: Double,
) {
    val label get() = when (type) { "op" -> "Opening"; "ed" -> "Ending"; else -> "Recap" }
}

/** Which range the position is in, and when auto-skip seeks past one (once per range per file). */
object SkipRule {
    /** The range [pos] is inside, ignoring its last second so a seek to the end doesn't count. */
    fun current(ranges: List<SkipRange>, pos: Double): SkipRange? = ranges.firstOrNull { pos >= it.start && pos < it.end - 1 }

    /** The range auto mode should skip now, or null; [skipped] holds the ranges already skipped in this file. */
    fun autoSkip(ranges: List<SkipRange>, pos: Double, skipped: Set<SkipRange>): SkipRange? = current(ranges, pos)?.takeIf { it !in skipped }

    /**
     * Whether skip times can be looked up: anime with a MAL/AniList id (AniSkip), or TV series with an IMDb id
     * (IntroDB). Anime never use IntroDB, since their absolute episode numbers rarely match IMDb's seasons.
     * web/src/lib/web-player.svelte.ts (loadSkips) repeats this rule; keep them in step.
     */
    fun eligible(kind: String, malId: Int?, aniListId: Int?, imdbId: String?): Boolean =
        (kind == "anime" && (malId != null || aniListId != null)) || (kind == "series" && imdbId != null)
}

/** Progress rules shared by the mpv session and the phone's player. */
object Watched {
    /** Played this far, an episode counts as watched. */
    const val FRACTION = 0.9

    /** Near the end the next episode's links are resolved ahead. */
    const val PREFETCH_FRACTION = 0.85

    /** A link that has played this long counts as a success for its source. */
    const val SUCCESS_AFTER_SECONDS = 15.0

    fun watched(position: Double, duration: Double) = duration > 0 && position >= duration * FRACTION

    /**
     * Whether a file that stopped at [position] broke off there rather than ended: mpv reports a stream the host cut short as an
     * ordinary end of file. Without a [duration] nobody can tell. web/src/lib/player/rules.ts (endedEarly) repeats this rule.
     */
    fun endedEarly(position: Double, duration: Double) = duration > 0 && !watched(position, duration)
}

/**
 * Stream addresses expire, so a link that stops working after a while says little about its source.
 * web/src/lib/player/rules.ts (shouldRenewLinks) repeats this rule; keep them in step.
 */
object LinkExpiry {
    /** Links resolved longer ago than this are resolved again before the next play. */
    const val TTL_MS = 5 * 60_000L

    /** How long the source that was playing is waited for in a list resolved again, before any link will do. */
    const val SAME_SOURCE_WAIT_MS = 10_000L

    /**
     * Whether a failed link calls for resolving the episode's links again instead of trying the next one: the list is old
     * ([ageMs] since it was resolved), and either this very link is [wanted], because it had been playing or the viewer picked
     * it, or no other is [left] to try.
     */
    fun renew(ageMs: Long, wanted: Boolean, left: Boolean): Boolean = ageMs > TTL_MS && (wanted || !left)
}

/** Which episode "Play" starts from a title. web/src/lib/next-up.ts mirrors it; testdata/next-up-cases.json keeps the two in step. */
object NextUp {
    /** Far enough in to resume; a few seconds of an episode opened by mistake don't count. */
    private fun inProgress(p: desktop.api.Progress) = !p.watched && p.position > 30

    /** The audio version a title opens in: the one last watched, else "Subbed", else the first; null when episodes have none. */
    fun defaultDub(episodes: List<desktop.api.Episode>): String? {
        fun lastWatched(dub: String): Long =
            episodes.filter { it.dub == dub }.mapNotNull { it.progress }.filter { it.watched || inProgress(it) }.maxOfOrNull { it.updated } ?: -1
        // The first of equals wins: nothing is watched yet, or the versions share their episodes' data and so their progress.
        return episodes.mapNotNull { it.dub }.distinct().sortedByDescending { it == "Subbed" }.maxByOrNull { lastWatched(it) }
    }

    /** The last episode in progress, else the first unwatched one after the last watched one, else the first. */
    fun pick(episodes: List<desktop.api.Episode>): desktop.api.Episode? {
        episodes.lastOrNull { e -> e.progress?.let(::inProgress) == true }?.let { return it }
        val lastWatched = episodes.indexOfLast { it.progress?.watched == true }
        return episodes.getOrNull(lastWatched + 1) ?: episodes.firstOrNull()
    }

    /** The `data` to play for a title: the movie's, else the next-up episode's in the audio version the title opens in. */
    fun data(details: desktop.api.Details): String? {
        if (details.episodes.isEmpty()) return details.movieData
        val dub = defaultDub(details.episodes)
        return pick(details.episodes.filter { dub == null || it.dub == dub })?.data
    }
}
