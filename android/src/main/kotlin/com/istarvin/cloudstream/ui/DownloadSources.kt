package com.istarvin.cloudstream.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.Api
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.alreadyRunning
import com.istarvin.cloudstream.data.error
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.link
import com.istarvin.cloudstream.data.running
import com.istarvin.cloudstream.data.subtitle
import com.istarvin.cloudstream.player.count
import com.istarvin.cloudstream.player.recordText
import com.istarvin.cloudstream.player.streamType
import desktop.api.LinkDto
import desktop.api.SubtitleDto
import desktop.links.LinkRanking
import desktop.player.SourceProfile
import kotlinx.coroutines.CancellationException

/** One episode's links and subtitles, which fill in as the server finds them. */
internal class LinkList {
    var links by mutableStateOf(emptyList<LinkDto>())
        private set
    var subtitles by mutableStateOf(emptyList<SubtitleDto>())
        private set
    var done by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** How often they were asked for again; the server then runs the plugin's loadLinks again. */
    var reloads by mutableIntStateOf(0)
        private set

    fun reload() { reloads++ }

    suspend fun load(api: Api, provider: String, data: String) {
        links = emptyList(); subtitles = emptyList(); error = null; done = false
        try {
            api.links(provider, data, fresh = reloads > 0).collect { ev ->
                when (ev.event) {
                    "link" -> links = links + ev.link()
                    "subtitle" -> subtitles = subtitles + ev.subtitle()
                    "error" -> error = ev.error()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
        done = true
    }
}

@Composable
internal fun rememberLinkList(provider: String, data: String): LinkList {
    val api = LocalContext.current.app.api
    val list = remember(provider, data) { LinkList() }
    LaunchedEffect(list, list.reloads) { list.load(api, provider, data) }
    return list
}

/** Cloudstream's "download mirror": plain files and HLS without DRM can be downloaded. */
internal fun LinkDto.downloadable() =
    playable && !drm && source != SourceProfile.DOWNLOADED_SOURCE && (type == "VIDEO" || type == "M3U8")

/** What can be picked, in the order [profile] would try them. */
internal fun List<LinkDto>.toDownload(profile: SourceProfile): List<LinkDto> = filter { it.downloadable() }.sortedWith(LinkRanking.comparator(profile))

/** The one of [ranked] that a download without a choice would take. A link that the profile hides can only be picked by hand. */
internal fun SourceProfile.bestDownload(ranked: List<LinkDto>): LinkDto? = ranked.firstOrNull { visible(it.id, priority(it), emptySet(), null) }

/** The sources of an episode or movie called [label], one of which is downloaded when pressed. */
@Composable
internal fun DownloadSourcesSheet(provider: String, url: String, data: String, label: String, ui: DownloadUi, onDismiss: () -> Unit) {
    val app = LocalContext.current.app
    val downloads = app.downloads
    val onDevice = LocalOnDevice.current
    val found = rememberLinkList(provider, data)
    var settings by remember { mutableStateOf(ServerSettings()) }
    LaunchedEffect(Unit) {
        try {
            settings = app.api.settings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The usual order will do.
        }
    }
    val profile = settings.downloadProfile
    val links = remember(found.links, profile) { found.links.toDownload(profile) }
    val best = profile.bestDownload(links)?.id
    val unusable = found.links.count { !it.downloadable() && it.source != SourceProfile.DOWNLOADED_SOURCE }
    /** The link whose download is being asked for, and why the last one was refused. */
    var starting by remember { mutableStateOf<String?>(null) }
    var refusal by remember { mutableStateOf<String?>(null) }
    /** The link waiting for a yes to replace the file that's already there. */
    var replacing by remember { mutableStateOf<LinkDto?>(null) }
    // Closed meanwhile, the page says what became of it.
    val open = remember { object { var now = true } }
    fun close() { open.now = false; onDismiss() }

    fun send(l: LinkDto, replace: Boolean = false) {
        if (starting != null) return
        starting = l.id
        refusal = null
        downloads.launch {
            try {
                val d = downloads.start(provider, url, data, l.id, replace)
                when {
                    // Finished before the list here had heard of it: the server kept the file, so ask now.
                    d.status == "done" && !replace -> if (open.now) replacing = l else ui.say("Already downloaded")
                    d.running() -> if (open.now) refusal = d.alreadyRunning() else ui.say(d.alreadyRunning())
                    else -> {
                        if (open.now) close()
                        ui.sayWithView("Downloading ${d.label()} from ${l.source}" + if (onDevice) "" else " on the server")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (open.now) refusal = e.userMessage() else ui.say(e.userMessage())
            } finally {
                starting = null
            }
        }
    }
    fun pick(l: LinkDto) {
        val d = downloads.current(provider, data)
        when {
            d != null && d.running() -> refusal = d.alreadyRunning()
            d != null && d.status == "done" && !d.missing -> replacing = l
            else -> send(l)
        }
    }

    AdaptiveSheet(::close) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = if (LocalTv.current) 16.dp else 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Download from", style = MaterialTheme.typography.titleLarge)
                Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            // A remote keeps its place while the links reload.
            IconButton(onClick = { if (found.done) found.reload() }, enabled = LocalTv.current || found.done, modifier = Modifier.tvFocusIndicator()) {
                Icon(Lucide.RefreshCw, "Reload links")
            }
            IconButton(onClick = ::close, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.X, "Close sources") }
        }
        if (!found.done) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        refusal?.let {
            Text(
                it, style = MaterialTheme.typography.bodyMedium, color = Palette.danger,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        LazyColumn(
            Modifier.weight(1f, fill = false).heightIn(max = 560.dp),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val note = when {
                !found.done -> if (links.isEmpty()) "Finding sources…" else null
                links.isNotEmpty() -> null
                found.links.isNotEmpty() -> "None of these links can be downloaded. Only video files and HLS streams without DRM can."
                else -> null
            }
            if (note != null) item { Text(note, style = MaterialTheme.typography.bodyMedium, color = Palette.muted, modifier = Modifier.padding(12.dp)) }
            if (found.done && (found.error != null || found.links.isEmpty())) item {
                Text(
                    found.error ?: "No links found. Reload to ask the source again.", style = MaterialTheme.typography.bodyMedium,
                    color = if (found.error != null) Palette.danger else Palette.muted, modifier = Modifier.padding(12.dp),
                )
            }
            items(links, key = { it.id }) { l ->
                SourceRow(
                    l.source,
                    listOfNotNull(
                        // The name often starts with the source, which stands above it.
                        l.name.removePrefix(l.source).removePrefix(" · ").trim().ifEmpty { null }, streamType(l.type), l.host.takeIf { it.isNotEmpty() },
                        recordText(l.successes, l.failures),
                    ).joinToString(" · "),
                    selected = false, dim = false, quality = l.qualityLabel, badge = "Best".takeIf { l.id == best },
                    // What a release is called is what it's picked by.
                    detailLines = 4,
                    action = {
                        if (starting == l.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Lucide.Download, null, Modifier.size(18.dp), tint = Palette.muted)
                    },
                ) { pick(l) }
            }
            if (found.done && links.isNotEmpty() && unusable > 0) item {
                Text("${count(unusable, "link")} can't be downloaded", style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.padding(12.dp))
            }
            item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
        }
    }
    replacing?.let { l ->
        ConfirmDialog(
            "Replace the downloaded file?", "The current file is deleted before this source starts downloading.", "Replace file",
            onDismiss = { replacing = null },
        ) { replacing = null; send(l, replace = true) }
    }
}
