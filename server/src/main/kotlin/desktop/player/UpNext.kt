package desktop.player

import desktop.api.Catalog
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Labels
import desktop.db.Finished
import desktop.db.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the episode after the one a title was left at, so that Continue watching goes on with it. That takes asking the
 * title's source, which can be slow or down, so it happens in the background and the answer is kept in the [store].
 */
class UpNext(private val scope: CoroutineScope, private val catalog: Catalog, private val store: Store) {
    private val log = LoggerFactory.getLogger(UpNext::class.java)
    private val running = ConcurrentHashMap<Finished, Job>()
    private val failedAt = ConcurrentHashMap<Finished, Long>()
    private val sources = Semaphore(3)

    /**
     * Looks up what is missing. Returns at once; asking again while that runs, or soon after a source failed, does nothing.
     * Titles of plugins that aren't loaded (yet) wait until they are.
     */
    fun refresh() {
        val now = System.currentTimeMillis()
        failedAt.values.removeIf { now - it >= RETRY_MS }
        for (title in store.wantingUpNext(RECHECK_MS).filter { catalog.isLoaded(it.provider) && !failedAt.containsKey(it) }.take(TITLES)) {
            val job = scope.launch(start = CoroutineStart.LAZY) { sources.withPermit { find(title) } }
            if (running.putIfAbsent(title, job) != null) {
                job.cancel()
                continue
            }
            job.invokeOnCompletion { running.remove(title, job) }
            job.start()
        }
    }

    /** Waits for the lookups that run now. */
    internal suspend fun settle() = running.values.toList().joinAll()

    private suspend fun find(title: Finished) {
        try {
            // Not from downloads alone: the episode after this one may not be among them.
            val details = catalog.details(title.provider, title.url, nsfw = false, offline = false)
            val next = after(details, title.data, System.currentTimeMillis())
            store.setUpNext(
                title, next?.value?.data, next?.let { Labels.episode(it.value, it.index) }, next?.value?.poster,
                final = details.nsfw || details.kind !in EPISODIC,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedAt[title] = System.currentTimeMillis()
            log.info("Couldn't look up the next episode of {} on {}: {}", title.url, title.provider, e.message)
        }
    }

    companion object {
        /** How many titles are looked up at a time: as many as Continue watching shows. */
        private const val TITLES = 30
        private const val RETRY_MS = 15 * 60_000L
        /** A show without a next episode may get one, or a new season. */
        private const val RECHECK_MS = 12 * 3600_000L
        private val EPISODIC = setOf("series", "anime")

        /**
         * The first episode after [data] that wasn't watched, in play order and so into the next season, with its place among
         * those of the same audio version. Null when there is none, or it airs only after [now].
         */
        internal fun after(details: Details, data: String, now: Long): IndexedValue<Episode>? {
            // Audio versions may share their episodes' data and so their progress: then it is the one the title opens in.
            val dub = NextUp.defaultDub(details.episodes)
            val current = details.episodes.firstOrNull { it.data == data && it.dub == dub } ?: details.episodes.firstOrNull { it.data == data } ?: return null
            return details.episodes.filter { it.dub == current.dub }.withIndex()
                .dropWhile { it.value.data != data }.drop(1)
                .firstOrNull { it.value.progress?.watched != true && it.value.data != data }
                ?.takeIf { (it.value.date ?: 0) <= now }
        }
    }
}
