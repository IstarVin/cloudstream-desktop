package desktop.device

import desktop.api.DownloadDto
import desktop.device.download.DownloadNetwork
import desktop.download.DownloadRow

/** What the download queue has to do, as a notification tells it. */
data class DownloadWork(
    val running: Int,
    val waiting: Int,
    /** The title of what runs, when that is all of one title. Null too for what isn't to be named on a lock screen. */
    val title: String?,
    /** Bytes of those that run; [total] is 0 when the size of any isn't known. */
    val done: Long,
    val total: Long,
    /** Why the waiting ones don't start, when it isn't just their turn. */
    val why: String?,
    /** Whether they have to have Wi-Fi. */
    val wifiOnly: Boolean,
    /** Finished ones on their way to the folder picked for them. */
    val moving: Int = 0,
    /** They only wait for a later try, which nobody has to stay awake for, see [desktop.download.DownloadManager.resting]. */
    val resting: Boolean = false,
    /** Which episodes of [title] run, such as "S2 E4, E5". */
    val episodes: String? = null,
    /** The picture of [title]. */
    val poster: String? = null,
    /** Bytes a second of all that run. */
    val speed: Long = 0,
    /** Seconds until all that run now are done, when that is known for each. */
    val eta: Long? = null,
    /** How many of this round ([DownloadRound]) are finished. */
    val finished: Int = 0,
    /** How far the whole round is, 0 to 1. Null while that can't be told, as for a single one of unknown size. */
    val fraction: Float? = null,
    /** The only download there is in the round. */
    val only: Long? = null,
) {
    /** How many downloads the round has. */
    val all: Int get() = finished + running + waiting

    companion object {
        /** [why] they wait when the device is on no Wi-Fi, or on no network at all. */
        const val NO_WIFI = DownloadNetwork.NO_WIFI
        const val NO_NETWORK = DownloadNetwork.NO_NETWORK

        /** Whether [d] is running or waiting its turn. */
        fun isGoing(d: DownloadDto) = d.status in DownloadRow.ACTIVE || d.status == DownloadRow.PENDING

        /**
         * Null when nothing in [all] is going and none is [moving]; [named] are those that may be named, and [round] the ids of those
         * that belong together with what is going.
         */
        fun of(all: List<DownloadDto>, named: List<DownloadDto>, wifiOnly: Boolean, moving: Int = 0, resting: Boolean = false, round: Set<Long> = emptySet()): DownloadWork? {
            val (waiting, running) = all.filter(::isGoing).also { if (it.isEmpty() && moving == 0) return null }.partition { it.status == DownloadRow.PENDING }
            val one = running.oneTitle(named)
            val finished = all.count { it.status == DownloadRow.DONE && it.id in round }
            val count = finished + running.size + waiting.size
            return DownloadWork(
                running.size, waiting.size,
                title = one?.title,
                done = running.sumOf { it.bytesDone },
                total = if (running.any { it.bytesTotal <= 0 }) 0 else running.sumOf { it.bytesTotal },
                why = waiting.firstNotNullOfOrNull { it.error }, wifiOnly = wifiOnly, moving = moving,
                resting = resting && running.isEmpty() && moving == 0,
                episodes = one?.let { running.episodes() }, poster = one?.poster,
                speed = running.sumOf { it.speed },
                eta = running.map { it.eta ?: -1 }.takeIf { all -> all.isNotEmpty() && all.all { it > 0 } }?.max(),
                finished = finished,
                fraction = when {
                    running.isEmpty() -> null
                    count == 1 -> running.single().part()
                    else -> (finished + running.sumOf { (it.part() ?: 0f).toDouble() }.toFloat()) / count
                },
                only = running.singleOrNull()?.id.takeIf { count == 1 },
            )
        }
    }
}

/** How far it is, 0 to 1, when its size is known. */
internal fun DownloadDto.part(): Float? = if (bytesTotal > 0) (bytesDone.toDouble() / bytesTotal).coerceIn(0.0, 1.0).toFloat() else null

/** Any of these when they are all of one title, and may all be [named]. */
internal fun List<DownloadDto>.oneTitle(named: List<DownloadDto>): DownloadDto? {
    if (isEmpty() || distinctBy { it.provider to it.url }.size > 1) return null
    val may = named.mapTo(HashSet()) { it.id }
    return first().takeIf { all { d -> d.id in may } }
}

/** "S2 E4, E5" for episodes of one title, with the season again only where it changes. Null when any isn't an episode. */
internal fun List<DownloadDto>.episodes(): String? {
    if (isEmpty() || any { it.episode == null }) return null
    var season: Int? = null
    // Both versions of an episode can be downloaded.
    return sortedWith(compareBy({ it.season ?: 0 }, { it.episode })).map { d ->
        listOfNotNull(d.season?.takeIf { it != season }?.let { "S$it" }, "E${d.episode}").joinToString(" ").also { season = d.season }
    }.distinct().joinToString(", ")
}
