package desktop.device

import desktop.api.DownloadDto
import desktop.download.DownloadRow

/** What the download queue has to do, as a notification tells it. */
data class DownloadWork(
    val running: Int,
    val waiting: Int,
    /** The title of the only one that runs. Null for several, and for one that isn't to be named on a lock screen. */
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
) {
    companion object {
        /** Whether [d] is running or waiting its turn. */
        fun isGoing(d: DownloadDto) = d.status in DownloadRow.ACTIVE || d.status == DownloadRow.PENDING

        /** Null when nothing in [all] is going and none is [moving]; [named] are those that may be named. */
        fun of(all: List<DownloadDto>, named: List<DownloadDto>, wifiOnly: Boolean, moving: Int = 0, resting: Boolean = false): DownloadWork? {
            val (waiting, running) = all.filter(::isGoing).also { if (it.isEmpty() && moving == 0) return null }.partition { it.status == DownloadRow.PENDING }
            return DownloadWork(
                running.size, waiting.size,
                title = running.singleOrNull()?.id?.let { id -> named.firstOrNull { it.id == id } }?.title,
                done = running.sumOf { it.bytesDone },
                total = if (running.any { it.bytesTotal <= 0 }) 0 else running.sumOf { it.bytesTotal },
                why = waiting.firstNotNullOfOrNull { it.error }, wifiOnly = wifiOnly, moving = moving,
                resting = resting && running.isEmpty() && moving == 0,
            )
        }
    }
}
