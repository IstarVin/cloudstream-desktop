package com.istarvin.cloudstream.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.background
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

val LocalTv = staticCompositionLocalOf { false }

/** UI mode, rather than screen width: a landscape tablet still uses touch controls. */
@Composable
fun isTelevision(): Boolean =
    LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

/** Activity launch can precede window focus; request only once the window can accept remote input. */
@Composable
fun InitialTvFocus(requester: FocusRequester) {
    val tv = LocalTv.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(tv, windowFocused) {
        if (tv && windowFocused && !placed) {
            withFrameNanos { }
            placed = requester.requestFocus()
        }
    }
}

/**
 * Draw inside the bounds so lazy lists and clipped artwork cannot cut off the focus outline. A dark line inside the ring
 * keeps it apart from artwork. A filled button is as white as the ring, so there the dark line is the ring: pass [onAccent].
 */
fun Modifier.tvFocusIndicator(shape: Shape? = null, onAccent: Boolean = false): Modifier = composed {
    if (!LocalTv.current) return@composed this
    var focused by remember { mutableStateOf(false) }
    val outline = shape ?: MaterialTheme.shapes.control
    onFocusChanged { focused = it.isFocused }.then(
        if (focused) Modifier.border(3.dp, Palette.accent, outline).border(if (onAccent) 6.dp else 5.dp, Palette.bg, outline)
        else Modifier,
    )
}

/**
 * The ring around a row inside a card: clear of the card's edge, with corners that follow the card's round ones, so that
 * the first and last rows look like those between them.
 */
internal fun Modifier.tvRowFocus(): Modifier = composed {
    if (!LocalTv.current) return@composed this
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }.drawWithContent {
        drawContent()
        if (!focused) return@drawWithContent
        fun ring(from: Dp, width: Dp, color: Color) {
            val at = (from + width / 2).toPx()
            drawRoundRect(
                color, Offset(at, at), Size(size.width - at * 2, size.height - at * 2),
                CornerRadius((RowRingCorner - from - width / 2).toPx()), Stroke(width.toPx()),
            )
        }
        ring(4.dp, 3.dp, Palette.accent)
        ring(7.dp, 2.dp, Palette.bg)
    }
}

/** The corner of the cards that [tvRowFocus] is drawn in. */
private val RowRingCorner = 24.dp

/**
 * The key that opened a dialog can still be held down in it, as after a long press. Its repeats and its release press
 * nothing there: only a key that goes down in the dialog does.
 */
internal fun Modifier.ignoresHeldKey(): Modifier = composed {
    val own = remember { object { var down = false } }
    onPreviewKeyEvent { event ->
        if (event.key !in PressKeys) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) own.down = true
        val mine = own.down
        if (event.type == KeyEventType.KeyUp) own.down = false
        !mine
    }
}

private val PressKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/**
 * The room the floating rail takes at the start of a TV's screen. Zero where the screen is already kept clear of it: it
 * is for those whose pictures and shelves pass under the rail, and which keep their words clear of it themselves.
 */
internal val LocalRailSpace = staticCompositionLocalOf { 0.dp }

/** Reaches out of a page's own start padding, under the rail. A shelf or picture is that much wider than its place. */
internal fun Modifier.underRail(): Modifier = composed {
    val space = LocalRailSpace.current
    if (space == 0.dp) return@composed this
    layout { measurable, constraints ->
        val by = space.roundToPx()
        val wide = constraints.copy(minWidth = if (constraints.minWidth > 0) constraints.minWidth + by else 0, maxWidth = constraints.maxWidth + by)
        val placeable = measurable.measure(wide)
        layout((placeable.width - by).coerceAtLeast(0), placeable.height) { placeable.placeRelative(-by, 0) }
    }
}

/**
 * Which item of a screen had the remote's focus. Each screen of the app has one, saved with its place in the back stack,
 * so going back lands on the card that was opened instead of on the navigation rail.
 */
@Stable
class FocusMemory(internal var key: String? = null) {
    /** Until an item has taken focus, the screen still has to place it. */
    internal var placed by mutableStateOf(false)

    /** The item that had it last, while it is there, and what to start on before any had it: where the rail leads back to. */
    internal var last: FocusRequester? = null
    internal var start: FocusRequester? = null

    companion object {
        val Saver: Saver<FocusMemory, String> = Saver(save = { it.key }, restore = { FocusMemory(it) })
    }
}

val LocalFocusMemory = staticCompositionLocalOf<FocusMemory?> { null }

/** Remembers this item, by a [key] unique on its screen, while it has the remote's focus, and takes focus again on return. */
fun Modifier.tvRemembersFocus(key: String): Modifier = composed {
    val memory = LocalFocusMemory.current
    if (!LocalTv.current || memory == null) return@composed this
    val requester = remember { FocusRequester() }
    if (!memory.placed && memory.key == key) FocusWhenReady(requester, memory)
    DisposableEffect(memory, requester) { onDispose { if (memory.last === requester) memory.last = null } }
    focusRequester(requester).onFocusChanged {
        if (it.hasFocus) {
            memory.key = key
            memory.last = requester
            memory.placed = true
        }
    }
}

/** Takes the remote's focus when its screen opens, unless the screen is being returned to ([tvRemembersFocus]). */
fun Modifier.tvInitialFocus(): Modifier = composed {
    val memory = LocalFocusMemory.current
    if (!LocalTv.current || memory == null) return@composed this
    val requester = remember { FocusRequester() }
    if (!memory.placed && memory.key == null) FocusWhenReady(requester, memory)
    focusRequester(requester)
}

@Composable
private fun FocusWhenReady(requester: FocusRequester, memory: FocusMemory) {
    LaunchedEffect(requester) {
        // The item has to be laid out before it can take focus.
        withFrameNanos { }
        if (requester.requestFocus()) memory.placed = true
    }
}

/** A focus-contained picker in the middle of a TV's screen; a floating bottom sheet on phones and tablets. They look the same. */
@Composable
fun AdaptiveSheet(
    onDismissRequest: () -> Unit,
    sheetGesturesEnabled: Boolean = true,
    /** What a remote starts on; the first control when null. */
    initialFocus: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalTv.current) {
        Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            val focus = remember { FocusRequester() }
            val availableHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
            InitialTvFocus(initialFocus ?: focus)
            // For the menus that open from the sheet.
            val behind = rememberBackdrop()
            Column(
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                    .padding(24.dp).widthIn(max = 600.dp).fillMaxWidth().ignoresHeldKey()
                    .backdropSource(behind).clip(SheetShape).background(Palette.surface).edgeLine(SheetShape)
                    .heightIn(max = (availableHeight - 48.dp).coerceAtLeast(0.dp))
                    .focusRequester(focus).focusGroup(),
            ) {
                CompositionLocalProvider(LocalInSheet provides true, LocalContentColor provides Palette.text, LocalMenuBackdrop provides behind) { content() }
            }
        }
    } else FloatingSheet(onDismissRequest, sheetGesturesEnabled, content)
}

/** Material sliders use Up/Down to change values; a remote needs those keys to leave the row. */
fun Modifier.tvSliderNavigation(): Modifier = composed {
    if (!LocalTv.current) return@composed this
    val focus = LocalFocusManager.current
    onPreviewKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown) focus.moveFocus(direction)
        // Consume even at an edge, so vertical navigation never changes the value.
        true
    }
}
