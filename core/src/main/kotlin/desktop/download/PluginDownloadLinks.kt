package desktop.download

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import desktop.api.Catalog
import desktop.config.Settings
import desktop.links.ClientStreams
import desktop.links.LinkHeaders
import desktop.links.LinkService
import desktop.links.ResolvedLink
import desktop.links.StreamProxy
import desktop.plugins.PluginHost
import desktop.player.SourceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/** Where an engine reaches this server, and what it has to send along. Asked for at every attempt, since it can change. */
class ServerAddress(val url: String, val headers: Map<String, String> = emptyMap())

/**
 * [DownloadLinks] over the plugins: metadata from `load`, links from [LinkService] (shared with playback, so a mirror
 * picked in the sources sheet is the same link), ranked with the download profile and limited to what Cloudstream
 * downloads (`LOADTYPE_INAPP_DOWNLOAD`: plain files and HLS, no DRM).
 *
 * HLS always goes through the server's own proxy: it applies the provider's interceptor and headers, keeps
 * single-use playlists for the second fetch yt-dlp makes, and decrypts SAMPLE-AES. Plain files go straight to the
 * host unless the link needs the proxy (an interceptor, or a host only this machine can reach).
 */
class PluginDownloadLinks(
    private val host: PluginHost,
    private val catalog: Catalog,
    private val links: LinkService,
    private val proxy: StreamProxy,
    private val clientStreams: ClientStreams,
    private val settings: Settings,
    private val self: suspend () -> ServerAddress,
) : DownloadLinks {
    override suspend fun ready() = host.ready.await()

    override val resolveWaitMs get() = LINK_WAIT_MS

    override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean): DownloadRow {
        // Not the stand-in made from the downloads themselves: with the provider gone nothing could be downloaded, and
        // replacing a finished download would only delete it.
        val details = catalog.details(provider, url, showNsfw, offline = false)
        require(details.downloadable) { "It is a file on the server already" }
        require(details.kind != "live") { "Live streams can't be downloaded" }
        val base = DownloadRow(provider = details.provider, url = details.url, data = data, title = details.name, poster = details.poster,
            type = details.type, nsfw = details.nsfw)
        if (details.movieData == data) return base
        val ep = details.episodes.firstOrNull { it.data == data }
            ?: throw IllegalArgumentException("That episode isn't in ${details.name} any more; reload the title")
        return base.copy(season = ep.season, episode = ep.episode, episodeName = ep.name, poster = details.poster ?: ep.poster, dub = ep.dub)
    }

    override fun pinned(linkId: String): Triple<String, String, Int> {
        val link = links.link(linkId) ?: throw ClientStreams.Gone("Those links have expired; load them again")
        require(downloadable(link)) { "This link can't be downloaded (only plain video files and HLS without DRM can)" }
        return Triple(link.link.source, link.link.name, link.link.quality)
    }

    override suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved {
        val provider = runCatching { catalog.provider(row.provider, true) }.getOrNull()
            ?: throw IllegalStateException("The provider ${row.provider} isn't loaded; enable its plugin and retry")
        val set = links.resolve(provider, row.data, fresh)
        // Like Cloudstream's downloadEpisodeWithoutLinks: wait for every link before ranking, but not forever: a hung
        // provider ends the wait and the download goes on with whatever has resolved by then.
        val finished = withTimeoutOrNull(LINK_WAIT_MS) { set.version.first { set.done }; true } ?: false
        val profile = settings.downloadSourceProfile()
        // The profile only picks for someone who hasn't: a link chosen by hand counts even when the profile hides it.
        val picked = { l: ExtractorLink -> row.mode == DownloadRow.MODE_MIRROR && l.source == row.pinnedSource && l.quality == row.pinnedQuality }
        val ranked = links.ranked(set, profile).filter { downloadable(it) }
            .filter { picked(it.link) || profile.visible(it.id, profile.priority(it.link.source, it.link.quality, it.link.name), emptySet(), null) }
        // Not those saved with an earlier download of it: replacing that deletes them.
        val subtitles = set.subtitles.filter { it.file == null }.map { sub ->
            SubtitleCandidate(sub.sub.lang) {
                val (format, bytes) = clientStreams.subtitle(sub.id)
                format.extension to bytes
            }
        }
        val error = set.error ?: "Timed out waiting for ${row.provider} to return links".takeIf { !finished && ranked.isEmpty() }
        // Plugins mostly return nothing instead of saying that the network was the problem, so that is found out here.
        val unreachable = set.links.none { it.link.source != SourceProfile.DOWNLOADED_SOURCE } && !answers(provider.api.mainUrl)
        return Resolved(ranked.map { candidate(provider.api, it, proxy, self) }, subtitles, if (unreachable) "${row.provider}'s site can't be reached" else error, unreachable)
    }

    /** Whether the site at [url] says anything at all; an error page counts, being online is all that matters. */
    private suspend fun answers(url: String): Boolean = withContext(Dispatchers.IO) {
        val request = runCatching { Request.Builder().url(url).build() }.getOrNull() ?: return@withContext true
        val client = app.baseClient.newBuilder().callTimeout(SITE_WAIT_MS, TimeUnit.MILLISECONDS).build()
        try { client.newCall(request).execute().close(); true } catch (_: IOException) { false }
    }

    private fun downloadable(link: ResolvedLink): Boolean {
        val l = link.link
        // The "Downloaded" link is a finished download of this very episode: nothing to fetch again.
        return l !is DrmExtractorLink && l.source != SourceProfile.DOWNLOADED_SOURCE && l.url.startsWith("http") && l.type in setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8)
    }

    private companion object {
        /** How long [resolve] waits for a provider to finish listing its links. */
        const val LINK_WAIT_MS = 60_000L
        const val SITE_WAIT_MS = 15_000L
    }
}

/**
 * [link] as the download tools get it: through [proxy] on this server, [self], whose address opens by itself, or straight from
 * the host with the headers it wants. yt-dlp passes headers on to ffmpeg's command line, which others on this machine can read.
 */
fun candidate(api: MainAPI, link: ResolvedLink, proxy: StreamProxy, self: suspend () -> ServerAddress): Candidate {
    val l = link.link
    val hls = l.type == ExtractorLinkType.M3U8
    return Candidate(
        source = l.source, name = l.name, quality = l.quality, type = l.type.name,
        host = l.url.toHttpUrlOrNull()?.let { it.topPrivateDomain() ?: it.host }.orEmpty(),
        prepare = {
            val headers = LinkHeaders.of(l)
            if (hls || needsProxy(link)) {
                val path = proxy.register(l.url, headers.all, link.interceptor, decryptHls = hls, decryptAes128 = hls, signed = true)
                val at = self()
                at.url + path to at.headers
            } else l.url to headers.all
        },
        verifier = l.extractorData?.let { extra -> { api.extractorVerifierJob(extra) } },
    )
}

private fun needsProxy(link: ResolvedLink): Boolean {
    if (link.proxied || link.link.headers.values.any { '\n' in it || '\r' in it }) return true
    val h = runCatching { URI(link.link.url).host }.getOrNull() ?: return true
    return h == "localhost" || runCatching { InetAddress.getByName(h).isLoopbackAddress }.getOrDefault(false)
}
