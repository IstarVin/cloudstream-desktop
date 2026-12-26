@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.istarvin.cloudstream.ui.MoveToDeviceButton
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.TabularNumbers
import com.istarvin.cloudstream.ui.formatTime

/** From the sides to the title, the time and the ends of the timeline. */
private val Edge = 16.dp

/** `12:34 / 45:00`, or with [timeLeft] `12:34 / −32:26`; the position alone while the length is unknown. */
internal fun timeLabel(position: Long, duration: Long, timeLeft: Boolean): String {
    val at = formatTime(position / 1000.0)
    if (duration <= 0) return at
    return "$at / " + if (timeLeft) "−" + formatTime((duration - position).coerceAtLeast(0) / 1000.0) else formatTime(duration / 1000.0)
}

/** Bigger words and icons take a window that is wide and high: a phone on its side is only wide. */
internal fun largePlayer(width: Dp, height: Dp) = width >= 900.dp && height >= 480.dp

/** A window lower than this is short of room: a phone on its side, or less. */
internal val LowHeight = 480.dp
/** As far as words grow with the system's font size where a low window has no room for more. */
internal const val LowFontScale = 1.3f

internal fun Density.capFontScale(max: Float) = if (fontScale > max) Density(density, max) else this

/** The controls on a phone or tablet. A TV has its own. */
@Composable
internal fun TouchControls(
    vm: PlayerViewModel,
    s: Session,
    busy: Boolean,
    /** The loading screen is up: the middle and the timeline make way for its logo and words. */
    loading: Boolean,
    position: () -> Long,
    duration: Long,
    buffered: () -> Long,
    playing: Boolean,
    speed: Float,
    resizeLabel: String,
    timeLeft: Boolean,
    onTimeLeft: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSheet: (Sheet) -> Unit,
    sheetButtons: Map<Sheet, FocusRequester>,
    onBarHeight: (Int) -> Unit,
    onLock: () -> Unit,
    onResize: () -> Unit,
    onInteract: () -> Unit,
    onScrub: (Long, Boolean) -> Unit,
) {
    val item = s.item
    val video = rememberVideoInfo(vm.player)
    BoxWithConstraints(Modifier.fillMaxSize().drawBehind { drawPlayerScrims() }) {
        val large = largePlayer(maxWidth, maxHeight)
        val low = maxHeight < LowHeight
        // "Up next" brings its own "Play now" and "Cancel": of the middle row only play stays, where the card can't reach.
        val upNext = s.upNext != null
        val beside = upNext && (low || maxWidth < 700.dp)
        // An error's card needs the room that the title and the timeline have in a low window.
        val cleared = loading || low && s.status == "error"
        // Why nothing plays yet, or what is being tried: it takes the second line's place under the title.
        val message = s.message.takeIf { busy && s.status != "playing" }
        Bars(
            low,
            top = {
                // Back and what concerns the screen. The title is down by the timeline.
                // The buttons at the ends reach past the words' edges, so that what they show lines up with them.
                Row(
                    Modifier.fillMaxWidth().safeDrawingPadding().padding(start = Edge - 12.dp, end = Edge - 16.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                    Spacer(Modifier.weight(1f))
                    MoveToDeviceButton(vm, onMoved = onBack, onInteract = onInteract)
                    TextButton(
                        onClick = { onInteract(); onResize() },
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.AspectRatio, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(resizeLabel, color = Color.White)
                    }
                }
            },
            middle = {
                // Previous, play/pause, next.
                if (s.status != "error" && !loading) Row(
                    if (!beside) Modifier else Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(end = UpNextWidth + PromptMargin),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (low && maxWidth < 600.dp) 24.dp else 48.dp, Alignment.CenterHorizontally),
                ) {
                    val side = if (large) 30.dp else 26.dp
                    if (!upNext) CenterButton(Icons.Rounded.SkipPrevious, "Previous episode", side, 56.dp, enabled = item?.hasPrev == true) { onInteract(); vm.prev() }
                    CenterButton(
                        if (s.status == "ended" && s.upNext == null) Icons.Rounded.Replay else if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (s.status == "ended") "Replay" else if (playing) "Pause" else "Play",
                        if (large) 44.dp else 34.dp,
                        if (large) 72.dp else 64.dp,
                        busy = busy,
                    ) {
                        onInteract()
                        if (vm.paused) vm.resume() else vm.pause()
                    }
                    if (!upNext) CenterButton(Icons.Rounded.SkipNext, "Next episode", side, 56.dp, enabled = item?.hasNext == true) { onInteract(); vm.next() }
                }
            },
            bottom = {
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { onBarHeight(it.height) }.safeDrawingPadding().padding(vertical = 8.dp),
                ) {
                    if (!cleared) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides if (low) density.capFontScale(LowFontScale) else density) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = Edge), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
                                // The title takes what the time leaves.
                                Column(Modifier.weight(1f)) {
                                    val title = MaterialTheme.typography.titleLarge.copy(
                                        fontSize = if (large) 28.sp else 18.sp, lineHeight = if (large) 32.sp else 22.sp, fontWeight = FontWeight.Bold,
                                    )
                                    Text(item?.details?.name.orEmpty(), color = Color.White, style = title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val line = message ?: subLine(s, video.size)
                                    if (line.isNotEmpty()) Text(
                                        line, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = if (message != null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                                    )
                                }
                                TimeToggle(position, duration, timeLeft) { onInteract(); onTimeLeft(!timeLeft) }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        TouchTimeline(position, duration, buffered, s.skips, onScrub, Modifier.fillMaxWidth().padding(horizontal = Edge))
                    }
                    ActionRow(item, speed, video.hasQualities, sheetButtons, onSheet, onLock, edge = Edge)
                }
            },
        )
    }
}

/**
 * The top row, the middle and the foot, in the order a keyboard goes through them. The middle stands at the window's
 * centre; in a [low] one it is centred in what the other two leave free, so that the title doesn't run through it.
 */
@Composable
private fun Bars(low: Boolean, top: @Composable () -> Unit, middle: @Composable () -> Unit, bottom: @Composable () -> Unit) {
    Layout(listOf(top, middle, bottom), Modifier.fillMaxSize()) { (tops, middles, bottoms), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val head = tops.map { it.measure(loose) }
        val center = middles.map { it.measure(loose) }
        val foot = bottoms.map { it.measure(loose) }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val from = if (low) head.maxOfOrNull { it.height } ?: 0 else 0
        val to = if (low) height - (foot.maxOfOrNull { it.height } ?: 0) else height
        layout(width, height) {
            head.forEach { it.placeRelative(0, 0) }
            center.forEach { it.placeRelative((width - it.width) / 2, (from + to - it.height) / 2) }
            foot.forEach { it.placeRelative(0, height - it.height) }
        }
    }
}

/**
 * Black over the top, for the buttons, and over the bottom, for the words and the timeline; the picture between them is
 * left alone. Less of it in a low window. Two colours to a gradient: the emulator's renderer crashes on more.
 */
private fun DrawScope.drawPlayerScrims() {
    val clear = Color.Black.copy(alpha = 0f)
    val top = minOf(160.dp.toPx(), size.height * 0.35f)
    drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), clear), startY = 0f, endY = top), size = Size(size.width, top))
    val from = size.height - minOf(260.dp.toPx(), size.height * 0.55f)
    drawRect(
        Brush.verticalGradient(listOf(clear, Color.Black.copy(alpha = 0.8f)), startY = from, endY = size.height),
        topLeft = Offset(0f, from), size = Size(size.width, size.height - from),
    )
}

/** An icon alone over the picture, with a soft shadow round it so that it stays visible over a bright one. */
@Composable
private fun CenterButton(
    icon: ImageVector,
    label: String,
    iconSize: Dp,
    target: Dp,
    enabled: Boolean = true,
    /** Shows a spinner in place of the icon. */
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(target).drawBehind {
            drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0f))))
        },
    ) {
        if (busy) CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" }, color = Palette.accent)
        else Icon(icon, label, tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f), modifier = Modifier.size(iconSize))
    }
}

/** The time, which a press switches between the length and what is left. It reads the position, so only it follows it. */
@Composable
private fun TimeToggle(position: () -> Long, duration: Long, timeLeft: Boolean, onToggle: () -> Unit) {
    val time = timeLabel(position(), duration, timeLeft)
    val press = if (duration <= 0) Modifier else Modifier.clip(RoundedCornerShape(8.dp))
        .clickable(role = Role.Button, onClick = onToggle)
        .semantics {
            contentDescription = if (timeLeft) "Show total duration" else "Show time remaining"
            // The name takes the place of the words for a screen reader, so the time is said as the state.
            stateDescription = time
        }
        .heightIn(min = 48.dp).widthIn(min = 48.dp)
    // At the foot of its target, level with the second line beside it.
    Box(press, contentAlignment = Alignment.BottomEnd) {
        Text(
            time, color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), maxLines = 1, softWrap = false,
        )
    }
}
