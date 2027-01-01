package desktop.links

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.CLEARKEY_UUID
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import desktop.api.LinkDto
import desktop.api.Mapper
import desktop.api.SubtitleDto
import desktop.api.SubtitleFormat
import desktop.api.describe
import desktop.db.LinkStat
import desktop.db.Store
import desktop.download.SavedFile
import desktop.local.LocalProvider
import desktop.plugins.PluginHost
import desktop.player.LinkExpiry
import desktop.player.SourceProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** A copy of an episode on this server's disk, offered as a link of its own; [url] is served by this server, and may be its path alone where the client is the one to play it. [subtitles] are the files saved with it, by language. */
class LocalMedia(val url: String, val quality: Int, val headers: Map<String, String>, val subtitles: List<Pair<String, SavedFile>> = emptyList())

class ResolvedLink(
    val id: String,
    val provider: String,
    val link: ExtractorLink,
    /** The provider's `getVideoInterceptor`; when set, mpv must go through the proxy. */
    val interceptor: Interceptor?,
    val order: Int,
    /** When the list this link is in was made. */
    private val listed: Long = System.currentTimeMillis(),
) {
    /** From a list so old that the link's address may have expired, see [LinkSet.stale]. */
    val stale get() = System.currentTimeMillis() - listed > LinkService.TTL

    /** For a ClearKey DASH link with one key, the key in hex: mpv's DASH demuxer decrypts with it. */
    val clearKey: String? = (link as? DrmExtractorLink)?.let { ClearKey.hexKey(it, served = interceptor != null) }
    /** A file of this server that it names by its path alone: a finished download ([LocalMedia]) or one of the library. */
    val ownFile = (link.source == SourceProfile.DOWNLOADED_SOURCE || provider == LocalProvider.ID) && link.url.startsWith("/")

    val playable = (link !is DrmExtractorLink || clearKey != null) && (link.url.startsWith("http") || ownFile) &&
        link.type in setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8, ExtractorLinkType.DASH)
    val proxied = interceptor != null

    fun dto(stat: LinkStat? = null) = LinkDto(
        id = id,
        source = link.source,
        name = link.name,
        quality = link.quality,
        qualityLabel = Mapper.qualityLabel(link.quality),
        type = link.type.name,
        drm = link is DrmExtractorLink,
        playable = playable,
        proxied = proxied,
        host = runCatching { URI(link.url).host }.getOrNull().orEmpty(),
        order = order,
        score = (stat ?: LinkStat(0, 0)).score,
        successes = stat?.successes ?: 0,
        failures = stat?.failures ?: 0,
    )
}

/** ClearKey (not Widevine) links mpv can play: FFmpeg's DASH demuxer decrypts CENC with a known key. */
object ClearKey {
    private val HEX = Regex("^[0-9a-fA-F]{32}$")

    /**
     * The key of [link] as 32 hex digits when it's a single-key ClearKey DASH link with a real manifest URL; null
     * otherwise. Keys come as hex or base64url (the JWK form plugins use). A manifest carried inline in
     * `extractorData` (StreamCorner's NBA replays) works when the provider's video interceptor serves it at the link's
     * URL ([served]); the proxy then hands it to mpv.
     */
    fun hexKey(link: DrmExtractorLink, served: Boolean = false): String? {
        // `uuid` is a kotlin Uuid, CLEARKEY_UUID a java UUID: they're never equal, so compare the text.
        if (link.uuid.toString() != CLEARKEY_UUID.toString() || link.type != ExtractorLinkType.DASH) return null
        val inline = link.extractorData
        if (!inline.isNullOrEmpty() && !(served && inline.startsWith("<?xml"))) return null
        return toHex(link.key ?: return null)
    }

    fun toHex(key: String): String? {
        val k = key.trim()
        if (HEX.matches(k)) return k.lowercase()
        val bytes = runCatching { java.util.Base64.getUrlDecoder().decode(k.replace('+', '-').replace('/', '_').trimEnd('=')) }.getOrNull()
        return bytes?.takeIf { it.size == 16 }?.joinToString("") { "%02x".format(it) }
    }
}

class ResolvedSubtitle(
    val id: String,
    val sub: SubtitleFile,
    /** The subtitle's file, for one saved with a download; it is read from here instead of the URL. */
    val file: SavedFile? = null,
    /** Resolved lazily because a provider can emit subtitles before its video links. */
    val interceptor: () -> Interceptor? = { null },
) {
    internal val requestLock = Mutex()
    internal var cached: Pair<SubtitleFormat, ByteArray>? = null
    fun dto() = SubtitleDto(id, sub.lang, sub.url, SubtitleFormat.fromUrl(sub.url)?.extension)
}

/** The links of one `loadLinks(data)` call, filling in as the callbacks fire. */
class LinkSet(val provider: String, val data: String) {
    val links = CopyOnWriteArrayList<ResolvedLink>()
    val subtitles = CopyOnWriteArrayList<ResolvedSubtitle>()
    @Volatile var done = false
    @Volatile var error: String? = null
    /** Only tests change it. */
    @Volatile var created = System.currentTimeMillis()
    lateinit var job: Job

    /** Old enough that [LinkService.resolve] would run `loadLinks` again (stream URLs expire). */
    val stale get() = System.currentTimeMillis() - created > LinkService.TTL

    /** Bumped on every new link, subtitle or completion, so listeners can wait for changes. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    internal fun bump() { _version.value++ }
}

/**
 * Runs `loadLinks` and keeps the results for a few minutes, keyed by (provider, data), so the sources sheet, the mpv
 * source picker and automatic fallback all see the same list. Every link and subtitle gets a short id.
 */
class LinkService(
    private val scope: CoroutineScope,
    private val store: Store,
    /** Called when a provider's `loadLinks` fails; the server records linkage errors on the plugin. */
    private val noteFailure: (PluginHost.Provider, Throwable) -> Unit,
) {
    constructor(scope: CoroutineScope, store: Store, host: PluginHost) : this(scope, store, host::noteFailure)

    private val log = LoggerFactory.getLogger(LinkService::class.java)
    private val sets = ConcurrentHashMap<Pair<String, String>, LinkSet>()
    private val links = ConcurrentHashMap<String, ResolvedLink>()
    private val subtitles = ConcurrentHashMap<String, ResolvedSubtitle>()
    /**
     * Sets out of [sets], replaced by a newer one (and maybe still running) or too old to be offered again. A player may still be
     * showing them, so their link and subtitle ids stay resolvable until [expire] purges them.
     */
    private val retired = ConcurrentLinkedQueue<LinkSet>()
    /** Starts anywhere: a player left open over a restart must not find another title's link under the id it still has. */
    private val counter = AtomicInteger(Random.nextInt(1 shl 30))

    /**
     * Looks up a downloaded copy of (provider, data). Set once the download manager exists (it needs this service to
     * resolve links, so it can't be a constructor argument).
     */
    @Volatile var local: (provider: String, data: String) -> LocalMedia? = { _, _ -> null }

    /** The file behind a subtitle's address, for a source that keeps them on this server; null for an address to be fetched. */
    @Volatile var subtitleFile: (url: String) -> SavedFile? = { null }

    private fun newId(prefix: String) = prefix + Integer.toString(counter.incrementAndGet(), 36)

    fun link(id: String) = links[id]
    fun subtitle(id: String) = subtitles[id]
    fun existing(provider: String, data: String) = sets[provider to data]

    /** Returns the cached set for (provider, data), or starts `loadLinks` for it. */
    fun resolve(provider: PluginHost.Provider, data: String, fresh: Boolean = false): LinkSet {
        expire()
        val key = provider.id to data
        // Two players asking at once get the same set. The provider is only started once the lock is gone.
        val set = synchronized(sets) {
            sets[key]?.takeIf { s -> !fresh && !s.stale && !(s.done && s.links.none { it.playable }) }
                ?: LinkSet(provider.id, data).also { set ->
                    set.job = scope.launch(start = CoroutineStart.LAZY) { load(provider, set) }
                    // The replaced set keeps running: the player session and open streams may still be waiting on it.
                    sets.put(key, set)?.let(retired::add)
                }
        }
        // First, so it is link 0 and a client sees it before anything the plugin has to fetch. For a set that was there already
        // it is a download that finished since.
        addLocal(set)
        set.job.start()
        return set
    }

    private suspend fun load(provider: PluginHost.Provider, set: LinkSet) {
        val api = provider.api
        try {
            withTimeout(api.loadLinksTimeoutMs ?: 60_000) {
                api.loadLinks(set.data, false, { sub -> addSubtitle(set, sub) }) { link -> addLink(provider, set, link) }
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            noteFailure(provider, e)
            if (set.links.isEmpty()) set.error = describe(e)
            log.info("loadLinks for {} ended: {}", provider.id, e.toString())
        } finally {
            set.done = true
            set.bump()
        }
    }

    /**
     * A finished set holding only the downloaded copy of (provider, data), for when the provider isn't loaded; null when
     * there is none. Not registered under its key (a later [resolve] with the plugin back starts a normal set), but its
     * link id stays resolvable until [expire] purges it.
     */
    fun resolveLocal(provider: String, data: String): LinkSet? {
        expire()
        val set = LinkSet(provider, data)
        addLocal(set)
        if (set.links.isEmpty()) return null
        set.done = true
        set.bump()
        retired.add(set)
        return set
    }

    /** Adds the downloaded copy of the set's episode, once, when there is one. The remote links still load as the fallback. */
    private fun addLocal(set: LinkSet) {
        synchronized(set) {
            if (set.links.any { it.link.source == SourceProfile.DOWNLOADED_SOURCE }) return
            val media = runCatching { local(set.provider, set.data) }.getOrNull() ?: return
            // newExtractorLink and newSubtitleFile suspend, and nothing here can.
            @Suppress("DEPRECATION")
            val link = ExtractorLink(
                SourceProfile.DOWNLOADED_SOURCE, "Downloaded copy", media.url, "", media.quality, media.headers, null, ExtractorLinkType.VIDEO, emptyList(),
            )
            val r = ResolvedLink(newId("l"), set.provider, link, null, set.links.size, set.created)
            links[r.id] = r
            set.links.add(r)
            for ((lang, file) in media.subtitles) {
                // Labelled with this link's source, so players take them for this copy before the provider's own (SubtitlePreference).
                @Suppress("DEPRECATION")
                val s = ResolvedSubtitle(newId("s"), SubtitleFile("$lang (${SourceProfile.DOWNLOADED_SOURCE})", file.name), file = file)
                subtitles[s.id] = s
                set.subtitles.add(s)
            }
            set.bump()
        }
    }

    private fun addLink(provider: PluginHost.Provider, set: LinkSet, link: ExtractorLink) {
        val interceptor = runCatching { provider.api.getVideoInterceptor(link) }.getOrNull()
        val r = ResolvedLink(newId("l"), provider.id, link, interceptor, set.links.size, set.created)
        links[r.id] = r
        set.links.add(r)
        set.bump()
    }

    private fun addSubtitle(set: LinkSet, sub: SubtitleFile) {
        if (set.subtitles.any { it.sub.url == sub.url }) return
        val r = ResolvedSubtitle(newId("s"), sub, if (set.provider == LocalProvider.ID) subtitleFile(sub.url) else null) { set.links.firstOrNull { it.interceptor != null }?.interceptor }
        subtitles[r.id] = r
        set.subtitles.add(r)
        set.bump()
    }

    /** [link] for the UI, with its source's success history. */
    fun dto(link: ResolvedLink): LinkDto = link.dto(store.linkStats(link.provider)[link.link.source])

    /** Counts how [link] did in a player for its source. That an old one failed says nothing: its address has probably expired. */
    fun report(link: ResolvedLink, success: Boolean) {
        if (success || !link.stale) store.recordLink(link.provider, link.link.source, success)
    }

    /** Playable links, best first (see [LinkRanking]). */
    fun ranked(set: LinkSet, profile: SourceProfile = SourceProfile()): List<ResolvedLink> {
        val stats = store.linkStats(set.provider)
        return set.links.filter { it.playable }
            .map { it to it.dto(stats[it.link.source]) }
            .sortedWith(compareBy(LinkRanking.comparator(profile)) { it.second })
            .map { it.first }
    }

    /**
     * Retires finished sets older than three TTLs and drops the subtitles read for them, which can be read again. The link and
     * subtitle ids go after [KEEP_MS]: what plays now came from such a set, and its viewer can still pick another of them.
     */
    fun expire(now: Long = System.currentTimeMillis()) {
        fun over(s: LinkSet, age: Long) = s.done && now - s.created > age
        for ((key, s) in sets) if (over(s, TTL * 3) && sets.remove(key, s)) retired.add(s)
        for (s in retired) if (over(s, TTL * 3)) s.subtitles.forEach { it.cached = null }
        retired.removeIf { s -> over(s, KEEP_MS).also { gone -> if (gone) forget(s) } }
    }

    private fun forget(s: LinkSet) {
        s.links.forEach { links.remove(it.id) }
        s.subtitles.forEach { subtitles.remove(it.id) }
    }

    companion object {
        /** Stream URLs often expire; after this a new play re-resolves. */
        const val TTL = LinkExpiry.TTL_MS
        /** How long ids can be looked up, which is as long as [StreamProxy] keeps a stream that nobody reads. */
        private const val KEEP_MS = 12 * 3600_000L
    }
}
