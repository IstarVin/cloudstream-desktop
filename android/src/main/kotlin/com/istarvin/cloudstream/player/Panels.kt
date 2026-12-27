@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import com.istarvin.cloudstream.ui.AnswerShape
import com.istarvin.cloudstream.ui.SheetShape
import com.istarvin.cloudstream.ui.answerStyle
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import desktop.api.DownloadDto
import desktop.api.LinkDto
import desktop.api.SubtitleDto
import desktop.player.SourceProfile
import desktop.player.SubtitlePreference
import kotlinx.coroutines.CancellationException
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.ui.ConfirmDialog
import com.istarvin.cloudstream.ui.ChosenFill
import com.istarvin.cloudstream.ui.DialogButtons
import com.istarvin.cloudstream.ui.LocalInSheet
import com.istarvin.cloudstream.ui.SheetRowShape
import com.istarvin.cloudstream.ui.edgeLine
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.ProfilePicker
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.tvFocusIndicator
import com.istarvin.cloudstream.ui.episodeTitle
import com.istarvin.cloudstream.ui.userMessage

/** A panel over the right of the video, with a scrim that closes it. A remote starts on [initialFocus], the current choice. */
@Composable
internal fun SidePanel(onDismiss: () -> Unit, widthFraction: Float = 0.5f, initialFocus: FocusRequester? = null, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    val scrim = remember { MutableInteractionSource() }
    val panel = remember { MutableInteractionSource() }
    val tv = LocalTv.current
    val focus = remember { FocusRequester() }
    val body: @Composable () -> Unit = {
        // Inside the TV's dialog, so that it waits for that window to take the remote.
        if (tv) PanelFocus(initialFocus, focus)
        BoxWithConstraints(Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.2f))
            .focusProperties { canFocus = false }.clickable(scrim, null, onClick = onDismiss)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
            // Floats as a sheet does.
            .padding(if (tv) 16.dp else 10.dp)) {
            Column(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight()
                    .width(if (widthFraction <= 0.5f) maxWidth.coerceAtMost(360.dp) else maxWidth * widthFraction)
                    // Solid: the controls behind it would show through its own.
                    .clip(SheetShape).background(Palette.surface).edgeLine(SheetShape)
                    .focusProperties { canFocus = false }
                    .clickable(panel, null) {}
                    .focusRequester(focus).focusGroup()
                    .padding(vertical = 8.dp),
            ) { CompositionLocalProvider(LocalInSheet provides true) { content() } }
        }
    }
    if (tv) Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) { body() }
    else body()
}

@Composable
private fun PanelFocus(initial: FocusRequester?, panel: FocusRequester) {
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(windowFocused) {
        if (!windowFocused || placed) return@LaunchedEffect
        // The current choice is in a lazy list, which takes a frame or two to lay out.
        if (initial != null) repeat(5) {
            withFrameNanos { }
            if (runCatching { initial.requestFocus() }.getOrDefault(false) == true) {
                placed = true
                return@LaunchedEffect
            }
        }
        withFrameNanos { }
        placed = panel.requestFocus()
    }
}

/** A list that opens with the choice at [index] in view. */
@Composable
private fun rememberListAt(index: Int) = rememberLazyListState(initialFirstVisibleItemIndex = (index - 2).coerceAtLeast(0))

/** Where the words in a panel start: headings, labels and rows alike. A row is 8 in with 12 of its own. */
internal val PanelEdge = 20.dp

@Composable
private fun PanelTitle(text: String, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    // As tall with a button as without, so two titles side by side line up.
    Row(modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Palette.text,
            modifier = Modifier.weight(1f).padding(horizontal = PanelEdge, vertical = 8.dp))
        if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) {
            Icon(Lucide.X, "Close panel", tint = Palette.text)
        }
    }
}

@Composable
private fun Choice(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    selected: Boolean,
    badges: List<Pair<String, Color>> = emptyList(),
    dim: Boolean = false,
    onDownload: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    // Lower where the window is, as on a phone on its side, so that more of a list shows.
    val height = if (with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp) 48.dp else 56.dp
    // The download button sits beside the row, not inside it, so a remote reaches both.
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).then(modifier).heightIn(min = height).clip(SheetRowShape).tvFocusIndicator(SheetRowShape)
                .background(if (selected) ChosenFill else Color.Transparent).clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = if (height < 56.dp) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = if (dim) Palette.muted else Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    badges.forEach { (text, color) ->
                        Text(text, style = MaterialTheme.typography.labelSmall, color = color,
                            modifier = Modifier.background(color.copy(alpha = 0.15f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                    }
                }
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (selected) Icon(Lucide.Check, "Selected", Modifier.size(20.dp), tint = Palette.accent)
        }
        if (onDownload != null) IconButton(onClick = onDownload, modifier = Modifier.tvFocusIndicator()) {
            Icon(Lucide.Download, "Download this link: $title", tint = Palette.muted)
        }
    }
}

/** Cloudstream's "download mirror": plain files and HLS without DRM can be downloaded. */
private fun LinkDto.downloadable() =
    playable && !drm && source != SourceProfile.DOWNLOADED_SOURCE && (type == "VIDEO" || type == "M3U8")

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
    // The profiles can have been edited on another device since the title was opened.
    LaunchedEffect(Unit) { vm.loadSettings() }
    // Apply mustn't switch to a link that the profile chosen since has taken off the list.
    LaunchedEffect(vm.profile) { if (links.none { it.id == link }) link = s.current?.id }
    val unplayable = s.links.filter { !it.playable }
    val best = ranked.firstOrNull()?.id
    val context = LocalContext.current
    val downloads = context.app.downloads
    val tools by downloads.tools.collectAsState()
    val scope = rememberCoroutineScope()
    // Followed while the panel is up, to know whether this already has a download.
    LifecycleStartEffect(Unit) {
        val release = downloads.use(scope)
        onStopOrDispose { release() }
    }
    val item = s.item
    /** The download waiting for a yes to replace the file that's already there. Not once the player has moved on to another episode. */
    var replacing by remember(item?.details?.provider, item?.data) { mutableStateOf<Pair<Item, LinkDto>?>(null) }
    fun say(text: String) = Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
    /** The server leaves a running download on the link it has; one that is still waiting changes to the one picked. */
    fun running(d: DownloadDto) = d.status == "resolving" || d.status == "downloading"
    fun sayRunning(d: DownloadDto) = say("Already downloading" + (d.source?.takeIf { it.isNotEmpty() }?.let { " from $it" } ?: "") + ". Stop it first to switch.")
    fun send(target: Item, l: LinkDto, replace: Boolean = false) {
        downloads.launch {
            try {
                val d = downloads.start(target.details.provider, target.details.url, target.data, l.id, replace)
                when {
                    // Finished before the list here had heard of it: the server kept the file, so ask now.
                    d.status == "done" && !replace -> replacing = target to l
                    running(d) -> sayRunning(d)
                    else -> say(if (context.app.api.onDevice) "Downloading to this device" else "Downloading on the server")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.userMessage())
            }
        }
    }
    fun download(l: LinkDto) {
        val target = item ?: return
        val d = downloads.current(target.details.provider, target.data)
        when {
            d != null && running(d) -> sayRunning(d)
            d != null && d.status == "done" && !d.missing -> replacing = target to l
            else -> send(target, l)
        }
    }

    val tv = LocalTv.current
    val current = remember { FocusRequester() }
    val entries = subtitleEntries(vm, s, selected = subtitle)
    // Apply is under both lists: a remote would have to walk past every row left, so a pick takes it there.
    val applyButton = remember { FocusRequester() }
    fun toApply() { if (tv) applyButton.requestFocus() }

    SidePanel(onDismiss, widthFraction = 0.8f, initialFocus = current) {
        Row(Modifier.weight(1f)) {
            Column(Modifier.weight(1.4f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelTitle("Sources", Modifier.weight(1f))
                    // A remote keeps its place while the links reload.
                    IconButton(onClick = { if (s.linksDone) { link = s.current?.id; vm.reloadLinks() } }, enabled = tv || s.linksDone, modifier = Modifier.tvFocusIndicator()) {
                        Icon(Lucide.RefreshCw, "Reload links", tint = Palette.muted)
                    }
                    // On touch it is in the panel's corner instead, as in the other panels.
                    if (tv) IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) {
                        Icon(Lucide.X, "Close panel", tint = Palette.text)
                    }
                }
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { ProfilePicker(vm.profiles, s.links.map { it.source }) }
                    if (hidden > 0) TextButton(onClick = { showHidden = !showHidden }, modifier = Modifier.tvFocusIndicator()) {
                        Text(if (showHidden) "Hide $hidden" else "Show $hidden hidden")
                    }
                }
                LazyColumn(Modifier.weight(1f), state = rememberListAt(links.indexOfFirst { it.id == link })) {
                    items(links, key = { it.id }) { l ->
                        val badges = buildList {
                            if (l.id == s.current?.id) add("Playing" to Palette.accent)
                            if (l.id == best) add("Best" to Palette.good)
                            if (l.id in s.failed) add("Failed" to Palette.danger)
                        }
                        Choice(
                            "${l.source} · ${l.qualityLabel}",
                            detail = listOfNotNull(
                                l.name.takeIf { it != l.source },
                                "${streamType(l.type)} · ${recordText(l.successes, l.failures)}",
                                listOfNotNull(
                                    l.host.takeIf { it.isNotEmpty() }, "proxied".takeIf { l.proxied }, "ClearKey".takeIf { l.drm }, "priority ${vm.priority(l)}",
                                ).joinToString(" · "),
                            ).joinToString("\n"),
                            selected = l.id == link,
                            badges = badges,
                            dim = l.id in s.failed,
                            onDownload = if (tools?.available == true && l.downloadable() && item != null && item.details.kind != "live") ({ download(l) }) else null,
                            modifier = if (l.id == link) Modifier.focusRequester(current) else Modifier,
                            onClick = { link = l.id; toApply() },
                        )
                    }
                    if (!s.linksDone) item {
                        Row(Modifier.padding(horizontal = PanelEdge, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                            Text("Resolving more links…", color = Palette.muted)
                        }
                    } else if (links.isEmpty()) item { Text(if (hidden > 0) "This profile hides every link. Choose another one or show the hidden links." else "No playable links. Reload to ask the source again.", color = Palette.muted, modifier = Modifier.padding(horizontal = PanelEdge, vertical = 16.dp)) }
                    if (unplayable.isNotEmpty()) {
                        item { Text("Can't play here", style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.padding(start = PanelEdge, top = 12.dp)) }
                        items(unplayable, key = { "u" + it.id }) { l ->
                            Choice("${l.source} · ${l.qualityLabel}", detail = streamType(l.type) + if (l.drm) " · DRM (unsupported)" else "", selected = false, dim = true) {}
                        }
                    }
                }
            }
            VerticalDivider()
            Column(Modifier.weight(1f)) {
                PanelTitle("Subtitles", onDismiss = onDismiss.takeIf { !tv })
                s.subtitleError?.let { Text(it, color = Palette.muted, modifier = Modifier.padding(horizontal = PanelEdge, vertical = 8.dp)) }
                LazyColumn(Modifier.weight(1f)) {
                    subtitleChoices(entries, s.linksDone, onPick = { subtitle = it; toApply() })
                }
            }
        }
        HorizontalDivider()
        fun applyChoices() {
            val chosen = s.links.firstOrNull { it.id == link }
            if (chosen != null && chosen.id != s.current?.id) {
                val pos = vm.player.currentPosition / 1000.0
                vm.play(chosen, from = pos.takeIf { it > 5 })
            }
            applySubtitle(vm, s, subtitle)
            onDismiss()
        }
        Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.CenterEnd) {
            // A dialog's answers, and no wider than a dialog has them.
            DialogButtons(Modifier.widthIn(max = 420.dp)) {
                Answer("Cancel", Palette.surface3, Palette.text, onDismiss)
                Answer("Apply", Palette.accent, Palette.accentInk, ::applyChoices, Modifier.focusRequester(applyButton))
            }
        }
    }
    replacing?.let { (target, l) ->
        ConfirmDialog(
            "Replace the downloaded file?", "The current file is deleted before this source starts downloading.", "Replace file",
            onDismiss = { replacing = null },
        ) { replacing = null; send(target, l, replace = true) }
    }
}

/** A filled button as a dialog's answers are. */
@Composable
private fun Answer(label: String, fill: Color, ink: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick, modifier = modifier.heightIn(min = 48.dp).tvFocusIndicator(AnswerShape, onAccent = fill == Palette.accent), shape = AnswerShape,
        colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(label, style = answerStyle())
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
    Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.padding(start = PanelEdge, top = 12.dp, bottom = 2.dp))
}

/** A line of the subtitle list: a section's [header], or a choice; [key] is what picking it selects. */
private class SubtitleEntry(
    val key: String,
    val header: String? = null,
    val title: String = "",
    val detail: String? = null,
    val selected: Boolean = false,
    val thisSource: Boolean = false,
)

/**
 * "Off", the stream's own text tracks, then the provider's subtitle files by language (English first, other
 * languages by name), each with this link's source first, as the web player orders them.
 */
private fun subtitleEntries(vm: PlayerViewModel, s: Session, selected: String?): List<SubtitleEntry> = buildList {
    var embedded = 0
    vm.player.currentTracks.groups.forEachIndexed { g, group ->
        if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
        for (i in 0 until group.length) {
            val f = group.getTrackFormat(i)
            if (f.id?.contains("cs-sub-") == true) continue
            if (embedded == 0) add(SubtitleEntry("h-embedded", header = "In the stream"))
            val key = "$EMBEDDED$g:$i"
            add(SubtitleEntry(
                key, title = trackName(f.label, f.language, ++embedded, "Subtitle"),
                detail = "Forced".takeIf { f.selectionFlags and C.SELECTION_FLAG_FORCED != 0 },
                selected = selected == key || (selected == null && group.isTrackSelected(i)),
            ))
        }
    }
    val current = s.current
    val sections = SubtitlePreference.sections(s.subtitles, current?.source.orEmpty(), current?.name.orEmpty()) { it.lang }
    listOf("English" to sections.preferred, "Other languages" to sections.other).forEach { (title, subs) ->
        if (subs.isEmpty()) return@forEach
        add(SubtitleEntry("h-$title", header = title))
        subs.forEach { sub: SubtitleDto ->
            val (language, label) = SubtitlePreference.split(sub.lang)
            add(SubtitleEntry(
                sub.id, title = language.ifBlank { "Subtitle" }, detail = label?.takeIf { it.isNotBlank() }, selected = selected == sub.id,
                thisSource = current != null && SubtitlePreference.matchesSource(sub.lang, current.source, current.name),
            ))
        }
    }
    // Nothing chosen and nothing showing in the stream is off, too.
    add(0, SubtitleEntry(OFF, title = "Off", selected = selected == OFF || selected == null && none { it.selected }))
}

private fun LazyListScope.subtitleChoices(entries: List<SubtitleEntry>, linksDone: Boolean, current: Modifier = Modifier, onPick: (String) -> Unit) {
    items(entries, key = { it.key }) { e ->
        if (e.header != null) SectionHeader(e.header)
        else Choice(
            e.title, detail = e.detail, selected = e.selected, badges = if (e.thisSource) listOf("This source" to Palette.good) else emptyList(),
            modifier = if (e.selected) current else Modifier, onClick = { onPick(e.key) },
        )
    }
    if (!linksDone) item { Text("More may arrive while links resolve…", color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = PanelEdge, vertical = 16.dp)) }
}

/** Subtitles and audio tracks, picked immediately. */
@Composable
fun TracksPanel(vm: PlayerViewModel, s: Session, onSync: () -> Unit, onDismiss: () -> Unit) {
    var tracks by remember { mutableStateOf(vm.player.currentTracks) }
    DisposableEffect(vm.player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        vm.player.addListener(listener)
        onDispose { vm.player.removeListener(listener) }
    }
    val timing by vm.timing.collectAsState()
    val current = remember { FocusRequester() }
    val entries = subtitleEntries(vm, s, selected = if (s.subtitlesOff) OFF else s.subtitle)
    SidePanel(onDismiss, widthFraction = 0.75f, initialFocus = current) {
        Row(Modifier.weight(1f)) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelTitle("Subtitles", Modifier.weight(1f))
                    if (timing != null) TextButton(onClick = onSync, modifier = Modifier.padding(end = 8.dp).tvFocusIndicator()) { Text("Sync") }
                }
                s.subtitleError?.let { Text(it, color = Palette.muted, modifier = Modifier.padding(horizontal = PanelEdge, vertical = 8.dp)) }
                LazyColumn(state = rememberListAt(entries.indexOfFirst { it.selected })) {
                    subtitleChoices(entries, s.linksDone, Modifier.focusRequester(current)) { choice ->
                        applySubtitle(vm, s, choice)
                        onDismiss()
                    }
                }
            }
            VerticalDivider()
            Column(Modifier.weight(1f)) {
                PanelTitle("Audio", onDismiss = onDismiss)
                LazyColumn {
                    var number = 0
                    tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { group ->
                        for (i in 0 until group.length) {
                            val f = group.getTrackFormat(i)
                            val n = ++number
                            item {
                                Choice(
                                    trackName(f.label, f.language, n),
                                    detail = audioDetail(f.sampleMimeType, f.channelCount),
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
    val current = remember { FocusRequester() }
    SidePanel(onDismiss, initialFocus = current) {
        PanelTitle("Video quality", onDismiss = onDismiss)
        LazyColumn {
            item {
                Choice("Auto", selected = automatic, modifier = if (automatic) Modifier.focusRequester(current) else Modifier) { vm.selectVideo(); onDismiss() }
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
                    ).joinToString(" · ").ifEmpty { null }
                    val picked = !automatic && group.isTrackSelected(i)
                    item {
                        Choice(title, detail = detail, selected = picked, modifier = if (picked) Modifier.focusRequester(current) else Modifier) {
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
    val state = rememberListAt(item.index)
    val current = remember { FocusRequester() }
    SidePanel(onDismiss, widthFraction = 0.5f, initialFocus = current) {
        PanelTitle("Episodes", onDismiss = onDismiss)
        LazyColumn(state = state) {
            items(item.episodes.size) { i ->
                val e = item.episodes[i]
                Choice(
                    episodeTitle(e, i),
                    detail = e.progress?.let { p -> if (p.watched) "Watched" else if (p.position > 30) "In progress" else null },
                    selected = i == item.index,
                    dim = e.progress?.watched == true,
                    modifier = if (i == item.index) Modifier.focusRequester(current) else Modifier,
                ) {
                    vm.episode(i)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
fun SpeedPanel(player: Player, onPick: () -> Unit, onDismiss: () -> Unit) {
    val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    val current = remember { FocusRequester() }
    val speed = player.playbackParameters.speed
    SidePanel(onDismiss, widthFraction = 0.35f, initialFocus = current) {
        PanelTitle("Speed", onDismiss = onDismiss)
        LazyColumn(state = rememberListAt(speeds.indexOf(speed))) {
            items(speeds) { v ->
                Choice("${formatSpeed(v)}×", selected = speed == v, modifier = if (speed == v) Modifier.focusRequester(current) else Modifier) {
                    player.playbackParameters = PlaybackParameters(v)
                    onPick()
                    onDismiss()
                }
            }
        }
    }
}
