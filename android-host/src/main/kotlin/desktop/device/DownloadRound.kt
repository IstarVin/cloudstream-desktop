package desktop.device

import desktop.api.DownloadDto
import desktop.download.DownloadRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How a round of downloads stands, as far as [DownloadWork] doesn't tell it. */
sealed interface DownloadRest {
    /** Something is downloading, waiting its turn or being moved. */
    data object Going : DownloadRest

    /**
     * Nothing goes, and there is nothing new to tell. [paused] says whether the queue has any that could go on, and [kept] whether
     * what the last [Ended] told of is still there.
     */
    data class Quiet(val paused: Boolean, val kept: Boolean = false) : DownloadRest

    /** All that is left of the round is paused. */
    data class Paused(
        val ids: List<Long>,
        /** As in [DownloadWork]. */
        val title: String?,
        val episodes: String?,
        val poster: String?,
        val done: Long,
        val total: Long,
        /** How many of the round are finished. */
        val finished: Int,
        val fraction: Float?,
    ) : DownloadRest

    /** The round is over. */
    data class Ended(
        /** As in [DownloadWork], of all that finished, or of all that failed if none did. */
        val title: String?,
        val episodes: String?,
        val poster: String?,
        val finished: Int,
        val failed: Int,
        /** Bytes of those that finished. */
        val bytes: Long,
        /** Why the only one failed. */
        val error: String?,
        /** The first to watch, when they are all of one title, which may be one not to be named. */
        val first: DownloadDto?,
        val ids: Set<Long>,
    ) : DownloadRest
}

/**
 * Which downloads belong together: all that have been in the queue since it last had nothing to do, so that "4 of 8" can be said of a
 * season. Kept in memory, so what was finished before the process began doesn't count. One caller at a time may [look].
 */
class DownloadRound {
    private val _ids = MutableStateFlow<Set<Long>>(emptySet())
    val ids: StateFlow<Set<Long>> = _ids
    /** What the last round came to, until there is another. */
    private var last: DownloadRest.Ended? = null
    /** What the last round that ended told of, also once there is another. */
    private var told: Set<Long> = emptySet()

    /** Takes in the queue as it is now; the arguments are those of [DownloadWork.of]. */
    fun look(all: List<DownloadDto>, named: List<DownloadDto>, moving: Int): DownloadRest {
        val going = all.filter(DownloadWork::isGoing)
        val round = all.filter { d -> DownloadWork.isGoing(d) || d.id in _ids.value && d.status in KEPT }
        if (going.isNotEmpty() || moving > 0) {
            _ids.value = round.mapTo(HashSet()) { it.id }
            last = null
            return DownloadRest.Going
        }
        val paused = round.filter { it.status == DownloadRow.PAUSED }
        val done = round.filter { it.status == DownloadRow.DONE }
        if (paused.isNotEmpty()) {
            _ids.value = round.mapTo(HashSet()) { it.id }
            val one = paused.oneTitle(named)
            val count = paused.size + done.size
            return DownloadRest.Paused(
                paused.map { it.id }, one?.title, one?.let { paused.episodes() }, one?.poster,
                done = paused.sumOf { it.bytesDone }, total = if (paused.any { it.bytesTotal <= 0 }) 0 else paused.sumOf { it.bytesTotal },
                finished = done.size,
                fraction = if (count == 1) paused.single().part() else (done.size + paused.sumOf { (it.part() ?: 0f).toDouble() }.toFloat()) / count,
            )
        }
        _ids.value = emptySet()
        val failed = round.filter { it.status == DownloadRow.FAILED }
        if (done.isNotEmpty() || failed.isNotEmpty()) {
            val news = done.ifEmpty { failed }
            val one = news.oneTitle(named)
            told = news.mapTo(HashSet()) { it.id }
            last = DownloadRest.Ended(
                one?.title, one?.let { news.episodes() }, one?.poster, done.size, failed.size, done.sumOf { it.bytesDone },
                error = failed.singleOrNull()?.error, first = done.takeIf { it.oneTitle(done) != null }?.minWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 })),
                ids = told,
            )
        }
        // Deleted since.
        if (all.none { it.id in told }) { last = null; told = emptySet() }
        return last ?: DownloadRest.Quiet(paused = all.any { it.status == DownloadRow.PAUSED }, kept = told.isNotEmpty())
    }

    private companion object {
        /** A stopped one is out of it. */
        val KEPT = setOf(DownloadRow.PAUSED, DownloadRow.DONE, DownloadRow.FAILED)
    }
}
