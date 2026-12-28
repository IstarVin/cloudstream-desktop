@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.focus.focusRequester
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.tvFocusIndicator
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.zIndex
import androidx.media3.common.util.UnstableApi
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.MoveToDeviceButton
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.TabularNumbers
import com.istarvin.cloudstream.ui.formatTime

/** Overscan margins: TVs may cut off what is nearer an edge than this. */
internal val TvEdgeX = 48.dp
internal val TvEdgeY = 27.dp

/** From the sides to the title, the times and the ends of the timeline. */
internal val playerEdge: Dp
    @Composable @ReadOnlyComposable get() = if (LocalTv.current) TvEdgeX else 16.dp

/** What stands at the timeline's end: the length, or with [timeLeft] `−32:26`; nothing while the length is unknown. */
internal fun endTime(position: Long, duration: Long, timeLeft: Boolean): String = when {
    duration <= 0 -> ""
    timeLeft -> "−" + formatTime((duration - position).coerceAtLeast(0) / 1000.0)
    else -> formatTime(duration / 1000.0)
}

/** Bigger words and icons take a window that is wide and high: a phone on its side is only wide. */
internal fun largePlayer(width: Dp, height: Dp) = width >= 900.dp && height >= 480.dp

/** A window lower than this is short of room: a phone on its side, or less. */
internal val LowHeight = 480.dp
/** As far as words grow with the system's font size where a low window has no room for more. */
internal const val LowFontScale = 1.3f

internal fun Density.capFontScale(max: Float) = if (fontScale > max) Density(density, max) else this

/**
 * How far the buttons at the foot reach up into the empty bottom of the timeline's touch area, under a finger. The
 * timeline stays on top there, and the icons start lower than that. Not on a TV, where their focus rings would meet.
 */
internal val TimelineOverlap = 12.dp

/** What only a remote needs of the controls: where its focus goes, and how far Left and Right move the timeline. */
internal class RemoteControls(val play: FocusRequester, val seekStep: Int)

/** The controls over the video. On a TV nothing in them is for a finger: no lock, and the time is only told. */
@Composable
internal fun PlayerControls(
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
    picture: PictureSize,
    timeLeft: Boolean,
    onTimeLeft: (Boolean) -> Unit,
    /** The name is shown whole, however many lines it takes. */
    titleOpen: Boolean,
    onTitleOpen: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSheet: (Sheet) -> Unit,
    sheetButtons: Map<Sheet, FocusRequester>,
    remote: RemoteControls,
    onBarHeight: (Int) -> Unit,
    /** How high the top row is, with the title and the system's inset. */
    onTopHeight: (Int) -> Unit,
    onLock: () -> Unit,
    onResize: () -> Unit,
    onInteract: () -> Unit,
    onScrub: (Long, Boolean) -> Unit,
) {
    val item = s.item
    val video = rememberVideoInfo(vm.player)
    val tv = LocalTv.current
    val edge = playerEdge
    // What the buttons show is as far in as a TV asks for; the buttons themselves reach 12 past it.
    val edgeY = if (tv) TvEdgeY - 12.dp else 8.dp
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
        // A phone held upright has no room for the title between the buttons, and height to spare under them.
        val ownRow = !tv && maxWidth < 600.dp && maxHeight >= LowHeight
        Bars(
            top = {
                // Back, what is playing, and what concerns the screen. The buttons at the ends reach past the words'
                // edges, so that what they show lines up with them.
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { onTopHeight(it.height) }.safeDrawingPadding()
                        .padding(start = edge - 12.dp, end = edge - 16.dp, top = if (tv) edgeY else 16.dp, bottom = 8.dp),
                ) {
                    val title: @Composable (Modifier) -> Unit = { modifier ->
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides if (low) density.capFontScale(LowFontScale) else density) {
                            TitleBlock(
                                item?.details?.name.orEmpty(), message ?: subLine(s, video.size), video.media.joinToString(" · "), waiting = message != null,
                                large = large, ownRow = ownRow, open = titleOpen,
                                onOpen = { onInteract(); onTitleOpen(it) }, modifier = modifier,
                            )
                        }
                    }
                    // The loading screen names the title itself.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Top) {
                        IconButton(onClick = onBack, modifier = Modifier.tvFocusIndicator(CircleShape)) { Icon(Lucide.ArrowLeft, "Back", tint = Color.White) }
                        // On a TV the first line stands level with the arrow, which keeps the words inside the overscan margin.
                        if (ownRow || loading) Spacer(Modifier.weight(1f))
                        else title(Modifier.weight(1f).padding(start = 4.dp, top = if (tv) 12.dp else 0.dp, end = 8.dp))
                        if (!tv) MoveToDeviceButton(vm, onMoved = onBack, onInteract = onInteract)
                        TextButton(
                            onClick = { onInteract(); onResize() },
                            modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(CircleShape),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Icon(picture.icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(picture.label, color = Color.White)
                        }
                    }
                    if (ownRow && !loading) title(Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, end = 16.dp))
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
                    if (!upNext) CenterButton(Lucide.SkipBackFilled, "Previous episode", side, 56.dp, enabled = item?.hasPrev == true) { onInteract(); vm.prev() }
                    CenterButton(
                        if (s.status == "ended" && s.upNext == null) Lucide.RotateCcw else if (playing) Lucide.PauseFilled else Lucide.PlayFilled,
                        if (s.status == "ended") "Replay" else if (playing) "Pause" else "Play",
                        if (large) 44.dp else 34.dp,
                        if (large) 72.dp else 64.dp,
                        Modifier.focusRequester(remote.play),
                        busy = busy,
                    ) {
                        onInteract()
                        if (vm.paused) vm.resume() else vm.pause()
                    }
                    if (!upNext) CenterButton(Lucide.SkipForwardFilled, "Next episode", side, 56.dp, enabled = item?.hasNext == true) { onInteract(); vm.next() }
                }
            },
            bottom = {
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { onBarHeight(it.height) }.safeDrawingPadding().padding(top = 8.dp, bottom = edgeY),
                ) {
                    if (!cleared) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides if (low) density.capFontScale(LowFontScale) else density) {
                            Times(position, duration, timeLeft || tv, if (tv) null else ({ onInteract(); onTimeLeft(!timeLeft) }), Modifier.padding(horizontal = edge))
                        }
                        val overlap = if (tv) 0.dp else TimelineOverlap
                        Timeline(
                            position, duration, buffered, s.skips, onScrub,
                            Modifier.fillMaxWidth().zIndex(1f).layout { measurable, constraints ->
                                val line = measurable.measure(constraints)
                                layout(line.width, (line.height - overlap.roundToPx()).coerceAtLeast(0)) { line.place(0, 0) }
                            }.padding(horizontal = edge),
                            remoteStep = if (tv) remote.seekStep else null,
                        )
                    }
                    ActionRow(item, speed, video.hasQualities, sheetButtons, onSheet, onLock.takeUnless { tv }, edge = edge)
                }
            },
        )
    }
}

/** The foot's top padding and the times, which stand only at its ends: the middle may share their height. */
private val AboveTimeline = 56.dp

/**
 * The empty top of the foot, and of a swipe's timeline: the times are low in a row as high as a finger needs. Subtitles
 * come down into it, to stand just above the times' text.
 */
internal val BlankAboveTimes = 36.dp

/**
 * The top row, the middle and the foot, in the order a keyboard goes through them. The middle stands at the window's
 * centre whatever the top row holds, so that opening a long title doesn't move it; only a window too low for that
 * pushes it up, clear of the timeline.
 */
@Composable
private fun Bars(top: @Composable () -> Unit, middle: @Composable () -> Unit, bottom: @Composable () -> Unit) {
    Layout(listOf(top, middle, bottom), Modifier.fillMaxSize()) { (tops, middles, bottoms), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val head = tops.map { it.measure(loose) }
        val center = middles.map { it.measure(loose) }
        val foot = bottoms.map { it.measure(loose) }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val timeline = height - (foot.maxOfOrNull { it.height } ?: 0) + AboveTimeline.roundToPx()
        layout(width, height) {
            head.forEach { it.placeRelative(0, 0) }
            center.forEach { it.placeRelative((width - it.width) / 2, minOf((height - it.height) / 2, timeline - it.height).coerceAtLeast(0)) }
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
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Shows a spinner in place of the icon. */
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = { if (enabled) onClick() },
        // A remote loses its place on a button that turns disabled, such as "Next" on the last episode.
        enabled = enabled || LocalTv.current,
        modifier = modifier.size(target).tvFocusIndicator(CircleShape).drawBehind {
            drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0f))))
        },
    ) {
        if (busy) CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" }, color = Palette.accent)
        else Icon(icon, label, tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f), modifier = Modifier.size(iconSize))
    }
}

/** The words over the video, larger from across a room. */
@Composable
internal fun wordStyle() = if (LocalTv.current) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium

/** How far the times reach down into the empty top of the timeline's touch area, to sit by its line. */
private val TimesOverlap = 6.dp

/**
 * The position at the timeline's start, and at its end the length or what is left, which a press switches between. They
 * overlap the timeline, which is placed after them and so stays on top: all of its touch area is still its own. They
 * read the position, so only they follow it.
 */
@Composable
private fun Times(position: () -> Long, duration: Long, timeLeft: Boolean, onToggle: (() -> Unit)?, modifier: Modifier = Modifier) {
    val style = wordStyle().merge(TabularNumbers)
    val color = Color.White.copy(alpha = 0.85f)
    val end = endTime(position(), duration, timeLeft)
    val press = if (duration <= 0 || onToggle == null) Modifier else Modifier.clip(RoundedCornerShape(8.dp))
        .clickable(role = Role.Button, onClick = onToggle)
        .semantics {
            contentDescription = if (timeLeft) "Show total duration" else "Show time remaining"
            // The name takes the place of the words for a screen reader, so the time is said as the state.
            stateDescription = end
        }
        // Taller by the overlap, which the timeline takes.
        .heightIn(min = 48.dp + TimesOverlap).widthIn(min = 48.dp)
    Row(
        modifier.fillMaxWidth().layout { measurable, constraints ->
            val row = measurable.measure(constraints)
            layout(row.width, (row.height - TimesOverlap.roundToPx()).coerceAtLeast(0)) { row.place(0, 0) }
        },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(formatTime(position() / 1000.0), color = color, style = style, maxLines = 1, softWrap = false)
        Box(press, contentAlignment = Alignment.BottomEnd) { Text(end, color = color, style = style, maxLines = 1, softWrap = false) }
    }
}

/**
 * The name and the line under it. On a touch screen a name that is cut short opens on a tap, growing downwards, and
 * closes on another.
 */
@Composable
private fun TitleBlock(
    name: String,
    line: String,
    /** What the picture and the sound are, under [line]; empty while unknown. */
    media: String,
    /** The line says what is waited for, and is read out as it changes. */
    waiting: Boolean,
    large: Boolean,
    /** It has a row to itself, under the buttons, where the name takes two lines. */
    ownRow: Boolean,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tv = LocalTv.current
    var cut by remember(name) { mutableStateOf(false) }
    // From across a room a large title stays larger.
    val (size, height) = if (!large) 18 to 22 else if (tv) 28 to 32 else 22 to 28
    // Beside the buttons, one line of each stands level with them. The room above that takes is fixed, and not left to
    // centring, so that a name grows downwards only when it is opened.
    val words = wordStyle()
    val above = if (ownRow || tv) 0.dp else with(LocalDensity.current) {
        ((48.dp - height.sp.toDp() - if (line.isNotEmpty()) words.lineHeight.toDp() else 0.dp) / 2).coerceAtLeast(0.dp)
    }
    Box(modifier) {
        Column(Modifier.heightIn(min = if (ownRow || tv) 0.dp else 48.dp).padding(top = above)) {
            Text(
                name, color = Color.White,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = size.sp, lineHeight = height.sp, fontWeight = FontWeight.Bold),
                maxLines = if (open) Int.MAX_VALUE else if (ownRow) 2 else 1, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) cut = it.hasVisualOverflow },
            )
            if (line.isNotEmpty()) Text(
                line, color = Color.White.copy(alpha = 0.75f), style = words, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (waiting) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            )
            if (media.isNotEmpty()) Text(
                media, color = Color.White.copy(alpha = 0.75f), style = if (tv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // Over both rather than around them, so that they stay plain text. No ripple, as on the title page.
        if (!tv && (cut || open)) Box(
            Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null, role = Role.Button) { onOpen(!open) }
                .semantics { contentDescription = if (open) "Shorten the title" else "Show the whole title" },
        )
    }
}
