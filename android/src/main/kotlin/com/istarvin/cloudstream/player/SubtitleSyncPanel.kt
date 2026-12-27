package com.istarvin.cloudstream.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.ui.ChosenFill
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.SheetRowShape
import com.istarvin.cloudstream.ui.formatTime
import com.istarvin.cloudstream.ui.tvFocusIndicator
import desktop.player.SubtitleLine
import desktop.player.SubtitleLines
import kotlinx.coroutines.delay

/** How long the list stays where a finger left it before it follows the video again. */
private const val FOLLOW_AGAIN_MS = 4_000L

/** How often the panel looks where the video is. */
private const val CLOCK_MS = 200L

/**
 * Shows the subtitle's lines beside the running video: pressing the one that is being said has it start now. The buttons
 * under them move all lines by a little. Everything takes effect at once.
 */
@Composable
internal fun SubtitleSyncPanel(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val tv = LocalTv.current
    val timing by vm.timing.collectAsState()
    val shift = timing?.delay ?: 0
    // Null until they were asked for.
    var lines by remember { mutableStateOf<List<SubtitleLine>?>(null) }
    var clock by remember { mutableLongStateOf(vm.subtitleClock()) }
    var paused by remember { mutableStateOf(vm.paused) }

    DisposableEffect(vm) {
        vm.listSubtitleLines(true)
        onDispose { vm.listSubtitleLines(false) }
    }
    LaunchedEffect(vm) {
        while (true) {
            clock = vm.subtitleClock()
            paused = vm.paused
            delay(CLOCK_MS)
        }
    }
    LaunchedEffect(timing?.format?.id, timing?.subtitle) {
        lines = null
        // Those in the stream come in as the video loads. A file is there as a whole, soon after the video starts.
        while (timing != null) {
            val now = vm.subtitleLines()
            if (now != lines) lines = now
            if (timing?.subtitle != null && now.isNotEmpty()) break
            delay(2_000)
        }
    }

    val list = lines.orEmpty()
    val state = rememberLazyListState()
    val current by remember(list, shift) { derivedStateOf { SubtitleLines.at(list, clock - shift) } }
    val start = remember { FocusRequester() }
    var opened by remember { mutableStateOf(false) }
    var touchedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state) {
        state.interactionSource.interactions.collect { if (it is DragInteraction) touchedAt = System.currentTimeMillis() }
    }
    LaunchedEffect(current, list.isNotEmpty()) {
        if (list.isEmpty()) return@LaunchedEffect
        val at = current.coerceAtLeast(0)
        if (!opened) {
            withFrameNanos { }
            state.scrollToItem(at, -state.third())
            withFrameNanos { }
            if (tv) runCatching { start.requestFocus() }
            opened = true
        } else if (!tv && !state.shows(at) && System.currentTimeMillis() - touchedAt > FOLLOW_AGAIN_MS) {
            // A remote's place in the list isn't moved from under it.
            state.animateScrollToItem(at, -state.third())
        }
    }

    SidePanel(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Sync subtitles", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Palette.text,
                modifier = Modifier.weight(1f).padding(start = PanelEdge),
            )
            IconButton(onClick = { if (vm.paused) vm.resume() else vm.pause(); paused = vm.paused }, modifier = Modifier.tvFocusIndicator()) {
                Icon(if (paused) Lucide.Play else Lucide.Pause, if (paused) "Play video" else "Pause video", tint = Palette.text)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.X, "Close panel", tint = Palette.text) }
        }
        Text(
            when {
                timing == null -> "Turn on a subtitle to sync it."
                list.isNotEmpty() -> if (tv) "Select the line you hear." else "Tap the line you hear."
                lines == null -> "Reading the subtitle…"
                timing?.subtitle == null -> "Lines appear here as the video loads. The buttons below work without them."
                else -> "This subtitle has no lines to list. Use the buttons below."
            },
            style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.padding(start = PanelEdge, end = PanelEdge, bottom = 6.dp),
        )
        Box(Modifier.weight(1f)) {
            LazyColumn(state = state) {
                itemsIndexed(list) { i, line ->
                    val said = SubtitleLines.progress(line, clock - shift)
                    Line(
                        line, shift, now = i == current && said != null, passed = i <= current && said == null, said,
                        modifier = if (i == current.coerceAtLeast(0)) Modifier.focusRequester(start) else Modifier,
                    ) {
                        touchedAt = 0
                        vm.syncSubtitle(line)
                    }
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            // From the delay as it is, not as last drawn: presses can come faster.
            fun move(by: Long) = vm.setSubtitleDelay((vm.timing.value?.delay ?: 0) + by)
            Nudge(Lucide.ChevronLeft, "1 second earlier", timing != null) { move(-1_000) }
            Nudge(Lucide.Minus, "0.1 seconds earlier", timing != null) { move(-100) }
            // Pressing the delay takes it away. A remote's place stays when it is gone.
            TextButton(onClick = { if (shift != 0L) vm.setSubtitleDelay(0) }, enabled = timing != null && (tv || shift != 0L), modifier = Modifier.weight(1f).tvFocusIndicator()) {
                Text(
                    SubtitleLines.describe(shift) + if (shift != 0L) "\nReset" else "",
                    color = if (shift != 0L) Palette.text else Palette.muted, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                )
            }
            Nudge(Lucide.Plus, "0.1 seconds later", timing != null) { move(100) }
            Nudge(Lucide.ChevronRight, "1 second later", timing != null) { move(1_000) }
        }
    }
}

private fun LazyListState.third() = layoutInfo.viewportSize.height / 3

/** Whether the line at [index] can be read, with some of what follows it. */
private fun LazyListState.shows(index: Int): Boolean {
    val line = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    return line.offset >= 0 && line.offset + line.size <= layoutInfo.viewportSize.height * 3 / 4
}

@Composable
private fun Nudge(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.tvFocusIndicator()) {
        Icon(icon, label, tint = if (enabled) Palette.text else Palette.muted)
    }
}

/** [line] with the time it is shown at, which a delay moves, and while it is being said how much of it was. */
@Composable
private fun Line(line: SubtitleLine, shift: Long, now: Boolean, passed: Boolean, said: Float?, modifier: Modifier, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 8.dp).then(modifier).fillMaxWidth().heightIn(min = 48.dp).clip(SheetRowShape).tvFocusIndicator(SheetRowShape)
            .background(if (now) ChosenFill else Color.Transparent).clickable(onClick = onClick).semantics { selected = now }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime((line.start + shift) / 1000.0), style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.widthIn(min = 44.dp))
            Text(line.text, color = if (passed) Palette.muted else Palette.text, fontWeight = if (now) FontWeight.SemiBold else null, modifier = Modifier.weight(1f))
        }
        // In the space under the words, so that no line moves when it comes and goes.
        if (said != null) Said(said, Modifier.align(Alignment.BottomStart).padding(bottom = 7.dp))
    }
}

@Composable
private fun Said(progress: Float, modifier: Modifier) {
    // Runs on between two readings of the clock.
    val drawn by animateFloatAsState(progress, tween(CLOCK_MS.toInt(), easing = LinearEasing), label = "said")
    Box(
        modifier.testTag("said").fillMaxWidth().height(3.dp).clip(CircleShape).background(Palette.accent.copy(alpha = 0.2f))
            .drawBehind { drawRect(Palette.accent, size = size.copy(width = size.width * drawn)) },
    )
}
