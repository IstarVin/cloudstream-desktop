package desktop.player

import desktop.api.LinkDto
import desktop.api.Quality
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Cloudstream's source + nearest-quality priority model. Source names are exact, case-sensitive labels. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SourceProfile(
    val id: Int = 1,
    val name: String = "Profile $id",
    val sourcePriorities: Map<String, Int> = emptyMap(),
    val qualityPriorities: Map<Int, Int> = emptyMap(),
    /** Added once per keyword found (case-insensitively) in a link's name or source, e.g. `x265` +5, `REMUX` -5. */
    val keywordPriorities: Map<String, Int> = emptyMap(),
    val hideFailedSources: Boolean = false,
    val hideNegativeSources: Boolean = false,
    /**
     * The total at which a link is auto-played without waiting for the others. Left out of the JSON at its default: servers from
     * before it refuse a profile with a field they don't know.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val autoPlayPriority: Int = AUTO_PLAY_PRIORITY,
) {
    fun priority(source: String, quality: Int, name: String = ""): Int {
        if (source == DOWNLOADED_SOURCE) return DOWNLOADED_PRIORITY
        val nearest = Quality.entries.minBy { abs(it.value.toLong() - quality) }
        return (sourcePriorities[source] ?: 1) + (qualityPriorities[nearest.value] ?: nearest.defaultPriority) + keywordPriority(source, name)
    }

    fun priority(link: LinkDto) = priority(link.source, link.quality, link.name)

    /** The sum of the scores of the keywords that appear in the link's name or source, ignoring case. */
    fun keywordPriority(source: String, name: String): Int {
        if (keywordPriorities.isEmpty()) return 0
        return keywordPriorities.entries.sumOf { (k, n) -> if (k.isNotBlank() && (name.contains(k.trim(), true) || source.contains(k.trim(), true))) n else 0 }
    }

    fun visible(id: String, priority: Int, failed: Set<String>, current: String?): Boolean =
        id == current || ((!hideNegativeSources || priority >= 0) && (!hideFailedSources || id !in failed))

    fun validate() {
        require(id >= 1) { "Profile id must be at least 1" }
        require(name.trim().length in 1..80) { "Profile name must contain 1 to 80 characters" }
        require(sourcePriorities.keys.all { it.isNotBlank() && it.length <= 200 }) { "Invalid source name" }
        require(keywordPriorities.size <= MAX_KEYWORDS) { "At most $MAX_KEYWORDS keywords" }
        require(keywordPriorities.keys.all { it.isNotBlank() && it.length <= 100 }) { "Invalid keyword" }
        require(qualityPriorities.keys.all { q -> Quality.entries.any { it.value == q } }) { "Unknown quality" }
        require((sourcePriorities.values + qualityPriorities.values + keywordPriorities.values + autoPlayPriority).all { it in -1000..1000 }) { "Priority must be between -1000 and 1000" }
    }

    companion object {
        /** How many profiles there are to begin with. More can be added, up to [MAX_COUNT]. */
        const val INITIAL_COUNT = 3
        const val MAX_COUNT = 20
        const val MAX_KEYWORDS = 50
        /** The usual [autoPlayPriority], as in Cloudstream. */
        const val AUTO_PLAY_PRIORITY = 10

        /** The source of the link the server adds for an episode it has downloaded; plays from disk, not a remote host. */
        const val DOWNLOADED_SOURCE = "Downloaded"

        /** Beats any profile (source priorities stop at 1000), so a downloaded copy is tried first and auto-play takes it at once. */
        const val DOWNLOADED_PRIORITY = 10_000
        fun defaults() = (1..INITIAL_COUNT).map { SourceProfile(id = it) }

        /** A new profile to add to [profiles], with the usual priorities. */
        fun new(profiles: List<SourceProfile>) = SourceProfile(id = (profiles.maxOfOrNull { it.id } ?: 0) + 1)
    }
}
