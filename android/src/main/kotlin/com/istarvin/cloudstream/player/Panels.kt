@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import desktop.api.LinkDto
import desktop.api.SubtitleDto
import desktop.player.SourceProfile
import desktop.player.SubtitlePreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.tvFocusIndicator
import com.istarvin.cloudstream.ui.episodeTitle
import com.istarvin.cloudstream.ui.userMessage

/** A panel over the right of the video, with a scrim that closes it. */
@Composable
private fun SidePanel(onDismiss: () -> Unit, widthFraction: Float = 0.5f, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    val scrim = remember { MutableInteractionSource() }
    val panel = remember { MutableInteractionSource() }
    val tv = LocalTv.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(tv) { if (tv) { withFrameNanos { }; focus.requestFocus() } }
    val body: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
            .padding(12.dp)
            .background(Color.Black.copy(alpha = 0.2f))
            .focusProperties { canFocus = false }.clickable(scrim, null, onClick = onDismiss)) {
            Column(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    .width(if (widthFraction <= 0.5f) maxWidth.coerceAtMost(360.dp) else maxWidth * widthFraction)
                    .background(Palette.surface.copy(alpha = 0.94f), RoundedCornerShape(16.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                    .focusProperties { canFocus = false }
                    .clickable(panel, null) {}
                    .focusRequester(focus).focusGroup()
                    .padding(vertical = 8.dp),
                content = content,
            )
        }
    }
    if (tv) Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) { body() }
    else body()
}

@Composable
private fun PanelTitle(text: String, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Palette.text,
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp))
        if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) {
            Icon(Icons.Rounded.Close, "Close panel", tint = Palette.text)
        }
    }
}

@Composable
private fun Choice(title: String, detail: String? = null, selected: Boolean, badges: List<Pair<String, Color>> = emptyList(), dim: Boolean = false, onDownload: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 48.dp).tvFocusIndicator().clickable(onClick = onClick)
            .background(if (selected) Palette.accent.copy(alpha = 0.14f) else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = if (dim) Palette.muted else Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                badges.forEach { (text, color) ->
                    Text(text, style = MaterialTheme.typography.labelSmall, color = color,
                        modifier = Modifier.background(color.copy(alpha = 0.15f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                }
            }
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Rounded.Check, null, tint = Palette.accent)
        if (onDownload != null) IconButton(onClick = onDownload, modifier = Modifier.tvFocusIndicator()) {
            Icon(Icons.Rounded.Download, "Download this link on the server: $title", tint = Palette.muted)
        }
    }
}

/** Cloudstream's "download mirror": plain files and HLS without DRM can be downloaded on the server. */
private fun LinkDto.downloadable() =
    playable && !drm && source != SourceProfile.DOWNLOADED_SOURCE && (type == "VIDEO" || type == "M3U8")

fun sourceRecord(l: LinkDto): String {
    val total = l.successes + l.failures
    return if (total > 0) "worked ${l.successes} of $total" else "new"
}

/**
 * Cloudstream's source picker: links on the left (ranked as auto-play tries them, filling in while they resolve),
 * subtitles on the right, applied together.
 */
@Composable
fun SourcesPanel(vm: PlayerViewModel, s: Session, onDismiss: () -> Unit) {
    var showHidden by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(s.current?.id) }
    var subtitle by remember { mutableStateOf(if (s.subtitlesOff) OFF else s.subtitle) }
    val ranked = vm.ranked(s)
    val hidden = vm.hiddenCount(s)
    val links = if (showHidden) s.links.filter { it.playable }.sortedWith(desktop.links.LinkRanking.comparator(vm.profile)) else ranked
    val unplayable = s.links.filter { !it.playable }
    val best = ranked.firstOrNull()?.id
    val context = LocalContext.current
    val downloads = context.app.downloads
    val tools by downloads.tools.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (!downloads.available) downloads.refreshTools() }
    val item = s.item
    fun download(l: LinkDto) {
        val details = item?.details ?: return
        scope.launch {
            val text = try {
                val d = downloads.start(details.provider, details.url, item.data, l.id)
                if (d.status == "done") "Already downloaded" else "Downloading on the server"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.userMessage()
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }

    SidePanel(onDismiss, widthFraction = 0.8f) {
        Row(Modifier.weight(1f)) {
            Column(Modifier.weight(1.4f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelTitle("Sources", Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) {
                        Icon(Icons.Rounded.Close, "Close panel", tint = Palette.text)
                    }
                    IconButton(onClick = { link = s.current?.id; vm.reloadLinks() }, enabled = s.linksDone, modifier = Modifier.tvFocusIndicator()) {
                        Icon(Icons.Rounded.Refresh, "Reload links", tint = Palette.muted)
                    }
                    if (hidden > 0) TextButton(onClick = { showHidden = !showHidden }, modifier = Modifier.tvFocusIndicator()) {
                        Text(if (showHidden) "Hide $hidden" else "$hidden hidden by profile")
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(links, key = { it.id }) { l ->
                        val badges = buildList {
                            if (l.id == s.current?.id) add("playing" to Palette.accent)
                            if (l.id == best) add("best" to Palette.good)
                            if (l.id in s.failed) add("failed" to Palette.danger)
                            if (l.drm) add("DRM" to Palette.muted)
                            if (l.proxied) add("proxied" to Palette.muted)
                        }
                        Choice(
                            "${l.source} · ${l.qualityLabel}",
                            detail = listOf(l.name.takeIf { it != l.source }, "priority ${vm.priority(l)}", sourceRecord(l), l.host.takeIf { it.isNotEmpty() })
                                .filterNotNull().joinToString(" · "),
                            selected = l.id == link,
                            badges = badges,
                            dim = l.id in s.failed,
                            onDownload = if (tools?.available == true && l.downloadable() && item != null) ({ download(l) }) else null,
                            onClick = { link = l.id },
                        )
                    }
                    if (!s.linksDone) item {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                            Text("Resolving more links…", color = Palette.muted)
                        }
                    } else if (links.isEmpty()) item { Text("No playable links.", color = Palette.muted, modifier = Modifier.padding(16.dp)) }
                    if (unplayable.isNotEmpty()) {
                        item { Text("Can't play here", style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.padding(start = 16.dp, top = 12.dp)) }
                        items(unplayable, key = { "u" + it.id }) { l ->
                            Choice("${l.source} · ${l.qualityLabel}", detail = l.type.lowercase() + if (l.drm) " · DRM" else "", selected = false, dim = true) {}
                        }
                    }
                }
            }
            VerticalDivider()
            Column(Modifier.weight(1f)) {
                PanelTitle("Subtitles")
                s.subtitleError?.let { Text(it, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                LazyColumn(Modifier.weight(1f)) {
                    subtitleChoices(vm, s, selected = subtitle, onPick = { subtitle = it })
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) { Text("Cancel") }
            Button(onClick = {
                val chosen = s.links.firstOrNull { it.id == link }
                if (chosen != null && chosen.id != s.current?.id) {
                    val pos = vm.player.currentPosition / 1000.0
                    vm.play(chosen, from = pos.takeIf { it > 5 })
                }
                applySubtitle(vm, s, subtitle)
                onDismiss()
            }, modifier = Modifier.tvFocusIndicator()) { Text("Apply") }
        }
    }
}

private const val OFF = "off"
private const val EMBEDDED = "embedded:"

private fun applySubtitle(vm: PlayerViewModel, s: Session, choice: String?) {
    when {
        choice == null -> {}
        choice == OFF -> if (!s.subtitlesOff) vm.subtitlesOff()
        choice.startsWith(EMBEDDED) -> {
            val (g, i) = choice.removePrefix(EMBEDDED).split(':').map { it.toInt() }
            vm.player.currentTracks.groups.getOrNull(g)?.let { vm.selectEmbedded(it, i) }
        }
        choice != s.subtitle || s.subtitleError != null -> s.subtitles.firstOrNull { it.id == choice }?.let(vm::selectSubtitle)
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp))
}

/**
 * "Off", the stream's own text tracks, then the provider's subtitle files by language (English first, other
 * languages by name), each with this link's source first, as the web player orders them.
 */
private fun LazyListScope.subtitleChoices(vm: PlayerViewModel, s: Session, selected: String?, onPick: (String) -> Unit) {
    item { Choice("Off", selected = selected == OFF, onClick = { onPick(OFF) }) }
    val embedded = buildList {
        vm.player.currentTracks.groups.forEachIndexed { g, group ->
            if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (i in 0 until group.length) {
                val f = group.getTrackFormat(i)
                if (f.id?.contains("cs-sub-") == true) continue
                add(Triple("$EMBEDDED$g:$i", f, group.isTrackSelected(i)))
            }
        }
    }
    if (embedded.isNotEmpty()) {
        item(key = "h-embedded") { SectionHeader("In the stream") }
        embedded.forEachIndexed { n, (key, f, active) ->
            item(key = key) {
                Choice(f.label ?: f.language ?: "Track ${n + 1}", detail = f.sampleMimeType?.substringAfter('/'),
                    selected = selected == key || (selected == null && active), onClick = { onPick(key) })
            }
        }
    }
    val current = s.current
    val sections = SubtitlePreference.sections(s.subtitles, current?.source.orEmpty(), current?.name.orEmpty()) { it.lang }
    listOf("English" to sections.preferred, "Other languages" to sections.other).forEach { (title, subs) ->
        if (subs.isEmpty()) return@forEach
        item(key = "h-$title") { SectionHeader(title) }
        items(subs, key = { it.id }) { sub: SubtitleDto ->
            val (language, label) = SubtitlePreference.split(sub.lang)
            val here = current != null && SubtitlePreference.matchesSource(sub.lang, current.source, current.name)
            Choice(language, detail = listOfNotNull(label, sub.format?.uppercase()).joinToString(" · ").ifEmpty { null },
                selected = selected == sub.id, badges = if (here) listOf("this source" to Palette.good) else emptyList(), onClick = { onPick(sub.id) })
        }
    }
    if (!s.linksDone) item { Text("More may arrive while links resolve…", color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp)) }
}

/** Subtitles and audio tracks, picked immediately. */
@Composable
fun TracksPanel(vm: PlayerViewModel, s: Session, onDismiss: () -> Unit) {
    var tracks by remember { mutableStateOf(vm.player.currentTracks) }
    DisposableEffect(vm.player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        vm.player.addListener(listener)
        onDispose { vm.player.removeListener(listener) }
    }
    SidePanel(onDismiss, widthFraction = 0.75f) {
        Row(Modifier.weight(1f)) {
            Column(Modifier.weight(1f)) {
                PanelTitle("Subtitles")
                s.subtitleError?.let { Text(it, color = Palette.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                LazyColumn {
                    subtitleChoices(vm, s, selected = if (s.subtitlesOff) OFF else s.subtitle) { choice ->
                        applySubtitle(vm, s, choice)
                        onDismiss()
                    }
                }
            }
            VerticalDivider()
            Column(Modifier.weight(1f)) {
                PanelTitle("Audio", onDismiss = onDismiss)
                LazyColumn {
                    tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { group ->
                        for (i in 0 until group.length) {
                            val f = group.getTrackFormat(i)
                            item {
                                Choice(
                                    f.label ?: f.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "Track ${i + 1}",
                                    detail = listOfNotNull(f.sampleMimeType?.substringAfter('/'), f.channelCount.takeIf { it > 0 }?.let { "$it ch" }).joinToString(" · "),
                                    selected = group.isTrackSelected(i),
                                ) { vm.selectAudio(group, i) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VideoTracksPanel(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val player = vm.player
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(currentTracks: Tracks) { tracks = currentTracks }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    val automatic = player.trackSelectionParameters.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }
    SidePanel(onDismiss) {
        PanelTitle("Video quality", onDismiss = onDismiss)
        LazyColumn {
            item {
                Choice("Auto", selected = automatic) { vm.selectVideo(); onDismiss() }
            }
            var trackNumber = 0
            groups.forEach { group ->
                for (i in 0 until group.length) {
                    if (!group.isTrackSupported(i)) continue
                    val format = group.getTrackFormat(i)
                    val title = format.label ?: format.height.takeIf { it > 0 }?.let { "${it}p" }
                        ?: "Track ${++trackNumber}"
                    val detail = listOfNotNull(
                        if (format.width > 0 && format.height > 0) "${format.width} × ${format.height}" else null,
                        format.frameRate.takeIf { it > 0 }?.let { "${formatSpeed(it)} fps" },
                        format.bitrate.takeIf { it > 0 }?.let { "${formatSpeed(it / 1_000_000f)} Mbps" },
                        format.codecs ?: format.sampleMimeType?.substringAfter('/'),
                    ).joinToString(" · ").ifEmpty { null }
                    item {
                        Choice(title, detail = detail, selected = !automatic && group.isTrackSelected(i)) {
                            vm.selectVideo(group, i)
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EpisodesPanel(vm: PlayerViewModel, s: Session, onDismiss: () -> Unit) {
    val item = s.item ?: return
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (item.index - 2).coerceAtLeast(0))
    SidePanel(onDismiss, widthFraction = 0.5f) {
        PanelTitle("Episodes", onDismiss = onDismiss)
        LazyColumn(state = state) {
            items(item.episodes.size) { i ->
                val e = item.episodes[i]
                Choice(
                    episodeTitle(e, i),
                    detail = e.progress?.let { p -> if (p.watched) "✓ watched" else if (p.position > 30) "in progress" else null },
                    selected = i == item.index,
                    dim = e.progress?.watched == true,
                ) {
                    vm.episode(i)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
fun SpeedPanel(player: Player, onDismiss: () -> Unit) {
    val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    SidePanel(onDismiss, widthFraction = 0.35f) {
        PanelTitle("Speed", onDismiss = onDismiss)
        LazyColumn {
            items(speeds) { v ->
                Choice("${formatSpeed(v)}×", selected = player.playbackParameters.speed == v) {
                    player.playbackParameters = PlaybackParameters(v)
                    onDismiss()
                }
            }
        }
    }
}
