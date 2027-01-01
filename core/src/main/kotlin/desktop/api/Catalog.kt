package desktop.api

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import desktop.db.Store
import desktop.download.DownloadRow
import desktop.plugins.PluginHost
import desktop.plugins.Slots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class NotFound(message: String) : Exception(message)

/** A provider call that failed; the message is already user-facing (see [describe]). */
class PluginFailure(message: String, cause: Throwable) : Exception(message, cause)

/** Home pages, search and details, with NSFW filtering applied here so filtered data never reaches the browser. */
class Catalog(
    private val providers: () -> List<PluginHost.Provider>,
    private val lookup: (String) -> PluginHost.Provider?,
    private val noteFailure: (PluginHost.Provider, Throwable) -> Unit,
    /** When a provider's plugin was installed, for [ProviderDto.installedAt]. */
    private val installedSince: (pluginId: String) -> Long?,
    private val store: Store,
    /** Whether the plugins were loaded for the first time, see [awaitProvider]. */
    private val started: () -> Boolean = { true },
    /** How many providers may start searching at once. Null when the host can take them all. */
    private val searches: Slots? = null,
) {
    constructor(host: PluginHost, store: Store, searches: Slots? = null) : this(
        host::providers, host::provider, host::noteFailure,
        { id -> (host.source as? desktop.plugins.RepoSource)?.installed(id)?.since }, store,
        { host.ready.isCompleted }, searches,
    )

    /**
     * Where finished downloads come from (set once the download manager exists, which needs this catalog): the title's
     * finished rows by (provider, title url), and the one for an episode's (provider, data).
     */
    @Volatile var downloadsForTitle: (provider: String, url: String) -> List<DownloadRow> = { _, _ -> emptyList() }
    @Volatile var downloadFor: (provider: String, data: String) -> DownloadRow? = { _, _ -> null }

    private class Cached(val response: LoadResponse, val at: Long)

    private val loadCache = ConcurrentHashMap<Pair<String, String>, Cached>()
    private val LOAD_TTL = 10 * 60_000L
    private val START_WAIT_MS = 30_000L

    /** Provider `load()` calls in progress, so concurrent requests for one title share a single call. */
    private val inFlight = ConcurrentHashMap<Pair<String, String>, Deferred<LoadResponse>>()
    /** Owns the shared calls: one caller giving up (a closed tab) must not cancel the load the others wait on. */
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** [nsfw] is the calling client's own "show NSFW" choice; the server keeps no global one. */
    fun visibleProviders(nsfw: Boolean): List<PluginHost.Provider> = providers().filter { nsfw || !it.nsfw }

    fun provider(name: String, nsfw: Boolean): PluginHost.Provider {
        val p = lookup(name) ?: throw NotFound("No provider $name")
        if (p.nsfw && !nsfw) throw NotFound("No provider $name")
        return p
    }

    /**
     * [provider], once its plugin had the time to load: the server answers before its plugins are in, and a player that goes on
     * after a restart would take "No provider" for the last word on its title.
     */
    suspend fun awaitProvider(name: String, nsfw: Boolean): PluginHost.Provider {
        withTimeoutOrNull(START_WAIT_MS) { while (!isLoaded(name) && !started()) delay(100) }
        return provider(name, nsfw)
    }

    fun providerDtos(nsfw: Boolean) = visibleProviders(nsfw).map { p ->
        ProviderDto(
            name = p.id,
            plugin = p.plugin.id,
            mainUrl = p.api.mainUrl,
            lang = p.api.lang,
            types = p.api.supportedTypes.map { it.name },
            nsfw = p.nsfw,
            hasMainPage = p.api.hasMainPage,
            iconUrl = p.plugin.info.iconUrl,
            installedAt = installedSince(p.plugin.id),
        )
    }.sortedBy { it.name.lowercase() }

    fun homeSections(name: String, nsfw: Boolean): List<HomeSection> {
        val api = provider(name, nsfw).api
        if (!api.hasMainPage) return emptyList()
        // Providers that override getMainPage without mainPageOf get one request with empty data.
        return api.mainPage.ifEmpty { listOf(com.lagradost.cloudstream3.MainPageData("", "", false)) }
            .mapIndexed { i, d -> HomeSection(i, d.name, d.horizontalImages) }
    }

    suspend fun home(name: String, section: Int, page: Int, nsfw: Boolean): HomePage {
        val p = provider(name, nsfw)
        val api = p.api
        val data = api.mainPage.getOrNull(section) ?: com.lagradost.cloudstream3.MainPageData("", "", false)
        val res = guarded(p) {
            withTimeout(api.getMainPageTimeoutMs ?: 30_000) {
                api.getMainPage(page, MainPageRequest(data.name, data.data, data.horizontalImages))
            }
        } ?: return HomePage(emptyList(), false)
        return HomePage(res.items.map { Mapper.homeRow(p.id, it, nsfw) }, res.hasNext)
    }

    /** Searches every visible provider (or [only]) in parallel, as far as [searches] lets it, calling [emit] as each one finishes. */
    suspend fun search(
        query: String,
        only: Set<String>?,
        nsfw: Boolean,
        emit: suspend (provider: String, items: List<SearchItem>?, error: String?) -> Unit,
    ) = coroutineScope {
        visibleProviders(nsfw).filter { only == null || it.id in only }.map { p ->
            async {
                val api = p.api
                val ask = suspend {
                    withTimeout(api.searchTimeoutMs ?: 20_000) {
                        api.search(query, 1)?.items ?: api.search(query).orEmpty()
                    }
                }
                // The time a provider gets starts with its turn.
                val result = runCatching { if (searches == null) ask() else searches.use(ask) }
                result.fold(
                    onSuccess = { list -> emit(p.id, list.filter { nsfw || !Mapper.isNsfw(it) }.map { Mapper.searchItem(p.id, it) }, null) },
                    onFailure = { e ->
                        if (e is VirtualMachineError) throw e
                        // Whoever searched has left, which is no failure of the provider.
                        ensureActive()
                        noteFailure(p, e)
                        emit(p.id, null, describe(e))
                    },
                )
            }
        }.forEach { it.await() }
    }

    /**
     * `load()` through a 10-minute cache keyed by (provider, url); expired entries are dropped on each call. Concurrent
     * misses for one key share a single call; a failure is passed to everyone waiting on it and is not cached.
     */
    suspend fun loadRaw(name: String, url: String, nsfw: Boolean): Pair<PluginHost.Provider, LoadResponse> {
        val p = awaitProvider(name, nsfw)
        val key = name to url
        val now = System.currentTimeMillis()
        loadCache.values.removeIf { now - it.at >= LOAD_TTL }
        loadCache[key]?.let { return p to it.response }
        var started = false
        val call = inFlight.computeIfAbsent(key) {
            started = true
            loadScope.async(start = CoroutineStart.LAZY) {
                // A call that finished between this caller's cache check and computeIfAbsent has already cached the answer.
                loadCache[key]?.takeIf { System.currentTimeMillis() - it.at < LOAD_TTL }?.let { return@async it.response }
                val r = guarded(p) { withTimeout(p.api.loadTimeoutMs ?: 30_000) { p.api.load(url) } }
                    ?: throw NotFound("$name returned nothing for $url")
                loadCache[key] = Cached(r, System.currentTimeMillis())
                r
            }
        }
        if (started) {
            // The cache entry is written before this runs, so a caller arriving after the removal hits the cache.
            call.invokeOnCompletion { inFlight.remove(key, call) }
            call.start()
        }
        return p to call.await()
    }

    /** Forgets what [name] answered, which isn't so any more. */
    fun forget(name: String) {
        loadCache.keys.removeIf { it.first == name }
    }

    /** The title as its source gave it in the last 10 minutes, or null; never asks the source. */
    fun cachedDetails(name: String, url: String, nsfw: Boolean): Details? {
        val p = runCatching { provider(name, nsfw) }.getOrNull() ?: return null
        val cached = loadCache[name to url]?.takeIf { System.currentTimeMillis() - it.at < LOAD_TTL } ?: return null
        return runCatching { Mapper.details(p.id, cached.response, p.nsfw, nsfw) }.getOrNull()
    }

    /** Runs a call into [p]'s plugin, recording linkage errors, and rethrows failures as [PluginFailure]. */
    private suspend fun <T> guarded(p: PluginHost.Provider, block: suspend () -> T): T =
        try {
            block()
        } catch (e: TimeoutCancellationException) {
            throw PluginFailure("${p.id} took too long", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: Throwable) {
            noteFailure(p, e)
            throw PluginFailure(describe(e), e)
        }

    /** Finished downloads of the title that the caller may see; a row's own NSFW flag stands in for the provider's, which can't be checked when the plugin is gone. */
    private fun offlineRows(provider: String, url: String, nsfw: Boolean): List<DownloadRow> =
        downloadsForTitle(provider, url).filter { nsfw || !it.nsfw }

    /** The finished download of (provider, [data]) when the caller may see it. */
    fun offlineRow(provider: String, data: String, nsfw: Boolean): DownloadRow? =
        downloadFor(provider, data)?.takeIf { nsfw || !it.nsfw }

    /**
     * A minimal title built from its finished downloads, for when the provider's plugin or site isn't available: only
     * the downloaded episodes (so next-up works among them), and a plot saying so. Null when nothing was downloaded
     * (or all of it is hidden from the caller). Never cached.
     */
    fun offlineDetails(provider: String, url: String, nsfw: Boolean): Details? {
        val rows = offlineRows(provider, url, nsfw).ifEmpty { return null }
        val first = rows.first()
        val movie = rows.size == 1 && first.season == null && first.episode == null && first.episodeName == null
        val episodes = if (movie) emptyList() else rows.map { Episode(it.data, it.episodeName, it.season, it.episode, null, null, null, null, dub = it.dub) }
        val type = first.type
        return Details(
            provider = provider, url = url, name = first.title, type = type ?: if (movie) "Movie" else "TvSeries",
            kind = when {
                movie -> "movie"
                type == "Anime" || type == "OVA" || type == "AnimeMovie" -> "anime"
                else -> "series"
            },
            poster = rows.firstNotNullOfOrNull { it.poster }, background = null, logo = null,
            plot = "Showing downloaded episodes only: couldn't reach ${provider.substringBefore('@')}.",
            year = null, tags = emptyList(), score = null, duration = null, contentRating = null, showStatus = null,
            actors = emptyList(), trailers = emptyList(), recommendations = emptyList(),
            seasons = episodes.mapNotNull { it.season }.distinct().sorted().map { Season(it, null, it) },
            episodes = episodes, movieData = first.data.takeIf { movie }, nsfw = rows.any { it.nsfw },
        )
    }

    /**
     * The offline title at [url] when [data] is its movie or one of its episodes, else null. Visibility is checked per
     * title, so [data] from another title must not play through this one.
     */
    fun offlinePlayable(provider: String, url: String, data: String): Details? =
        offlineDetails(provider, url, nsfw = true)?.takeIf { d -> d.movieData == data || d.episodes.any { it.data == data } }

    /**
     * Whether the caller may play [url] of [name]: the provider's own visibility when it's loaded, otherwise whether a
     * downloaded copy of the title is visible. Returns whether the title is NSFW; throws [NotFound] when neither applies.
     */
    fun checkPlayable(name: String, url: String, nsfw: Boolean): Boolean {
        if (lookup(name) != null) return provider(name, nsfw).nsfw
        val rows = offlineRows(name, url, nsfw).ifEmpty { throw NotFound("No provider $name") }
        return rows.any { it.nsfw }
    }

    /**
     * The title for playing the downloaded [data] of it at once, without waiting for the source, which can take half a
     * minute to fail when there is no internet: [offlineDetails], marked [Details.partial]. Null when [data] isn't
     * downloaded or is hidden from the caller, and when the source's answer is still at hand.
     */
    fun downloadedDetails(name: String, url: String, data: String, nsfw: Boolean): Details? {
        if (loadCache[name to url]?.let { System.currentTimeMillis() - it.at < LOAD_TTL } == true) return null
        if (!nsfw && lookup(name)?.nsfw == true) return null
        if (offlineRow(name, data, nsfw) == null) return null
        return offlineDetails(name, url, nsfw)
            ?.takeIf { d -> d.movieData == data || d.episodes.any { it.data == data } }
            ?.copy(plot = null, partial = true)
    }

    /** Whether [name] is loaded (visibility aside). */
    fun isLoaded(name: String) = lookup(name) != null

    /**
     * Details through [loadRaw]; when the provider isn't loaded or its `load()` fails, a minimal title from the finished
     * downloads ([offlineDetails]) if there are any and [offline] allows it, else the original error. The fallback isn't cached.
     * A caller about to [play] a downloaded episode (its data) is answered from the downloads at once ([downloadedDetails]).
     */
    suspend fun details(name: String, url: String, nsfw: Boolean, offline: Boolean = true, play: String? = null): Details {
        val d = play?.let { downloadedDetails(name, url, it, nsfw) } ?: try {
            val (p, r) = loadRaw(name, url, nsfw)
            Mapper.details(p.id, r, p.nsfw, nsfw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (offline) offlineDetails(name, url, nsfw) ?: throw e else throw e
        }
        val progress = store.progressFor(d.provider)
        return d.copy(
            episodes = d.episodes.map { e -> progress[e.data]?.let { e.copy(progress = it) } ?: e },
            // A live channel goes on without its viewer: there is no place to resume.
            movieProgress = d.movieData?.takeIf { d.kind != "live" }?.let { progress[it] },
            bookmarked = store.bookmarkList(d.provider, url),
        )
    }
}
