package com.istarvin.cloudstream.player

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.tvFocusIndicator
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.istarvin.cloudstream.ui.FirstPicture
import com.istarvin.cloudstream.ui.DialogButtons
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.episodeTitle
import desktop.player.SkipRange

/** How long "Skip" offers itself over the bare video. */
internal const val SKIP_PROMPT_MS = 10_000L

/** How much of its time the button has left, from 1 to 0, [elapsed] after it had [from] of it. */
internal fun skipLeft(elapsed: Long, from: Float = 1f): Float = (from - elapsed.toFloat() / SKIP_PROMPT_MS).coerceIn(0f, 1f)

/** "Skip" is there with the controls; without them until its time is up, and for as long as someone is on it. */
internal fun skipVisible(controlsShown: Boolean, timeUp: Boolean, held: Boolean) = controlsShown || !timeUp || held

@Stable
internal class SkipCountdown {
    var left by mutableFloatStateOf(1f)
}

/**
 * Counts from when [range] is first offered; showing and hiding the controls doesn't start it again. Counted by frames
 * rather than animated, because with the system's animations off an animation would end at once. [held] stops the
 * count where it is: in picture in picture, where nobody sees the button.
 */
@Composable
internal fun rememberSkipCountdown(range: SkipRange?, held: Boolean): SkipCountdown {
    val countdown = remember(range) { SkipCountdown() }
    LaunchedEffect(countdown, held) {
        if (range == null || held) return@LaunchedEffect
        val from = countdown.left
        val start = withFrameMillis { it }
        while (countdown.left > 0f) withFrameMillis { countdown.left = skipLeft(it - start, from) }
    }
    return countdown
}

/** How "Up next" is laid out: as designed, smaller, or with the buttons beside the words. */
internal enum class UpNextSize { Full, Small, Row }

/**
 * The largest layout of "Up next" that fits in [room]. Full has two lines of the episode's name beside the picture and
 * the buttons below, Small one line and a smaller picture; where not even that fits, everything goes in one row.
 */
internal fun upNextSize(room: Dp, fontScale: Float) = when {
    room >= 80.dp + max(54.dp, 52.dp * fontScale) -> UpNextSize.Full
    room >= 68.dp + max(36.dp, 34.dp * fontScale) -> UpNextSize.Small
    else -> UpNextSize.Row
}

/** How wide "Up next" is at most, and how far the prompts stand from the sides. */
internal val UpNextWidth = 292.dp
internal val PromptMargin = 16.dp
private val TvUpNextWidth = 344.dp

/**
 * The prompts: "Skip" at the left and "Up next" at the right, over the control bar while it shows ([barHeight] pixels of
 * it) and near the bottom edge without it. A remote goes to [skipFocus] and [nextFocus] when they appear.
 */
@Composable
internal fun Prompts(
    s: Session,
    skip: SkipRange?,
    countdown: SkipCountdown,
    upNext: Int?,
    controlsShown: Boolean,
    barHeight: Int,
    topHeight: Int,
    skipFocus: FocusRequester,
    nextFocus: FocusRequester,
    onSkip: (SkipRange) -> Unit,
    onNext: () -> Unit,
    onCancel: () -> Unit,
) {
    val tv = LocalTv.current
    val density = LocalDensity.current
    val inset = WindowInsets.safeDrawing.getBottom(density)
    // The bar's height has the system's inset in it.
    val above = with(density) { if (controlsShown) barHeight.toDp() + 12.dp else inset.toDp() + if (tv) TvEdgeY else 24.dp }
    val bottom by animateDpAsState(above, tween(200), label = "prompts")
    // What the top row takes while the controls show, without the room under it.
    val top = with(density) { maxOf(topHeight.toDp() - 8.dp, WindowInsets.safeDrawing.getTop(density).toDp() + 56.dp) }
    BoxWithConstraints(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = if (tv) TvEdgeX else PromptMargin),
    ) {
        val low = maxHeight < LowHeight
        // Without much height the words stop growing, so that the card stays clear of the top row and "Skip" of the middle.
        val card = if (maxHeight < 600.dp) density.capFontScale(LowFontScale) else density
        val size = upNextSize(maxHeight - above - top, card.fontScale)
        // There the picture is in the way of large words.
        val picture = !low || density.fontScale <= LowFontScale
        // Never both: "Skip" gives way to "Up next".
        skip?.let { range ->
            CompositionLocalProvider(LocalDensity provides card) {
                SkipPrompt("Skip ${range.label.lowercase()}", controlsShown, countdown, Modifier.align(Alignment.BottomStart).padding(bottom = bottom).focusRequester(skipFocus)) { onSkip(range) }
            }
        }
        upNext?.let {
            CompositionLocalProvider(LocalDensity provides card) {
                UpNextCard(s, it, size, picture, nextFocus, onNext, onCancel, Modifier.align(Alignment.BottomEnd).padding(bottom = bottom))
            }
        }
    }
}

@Composable
private fun SkipPrompt(label: String, controlsShown: Boolean, countdown: SkipCountdown, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val tv = LocalTv.current
    val timeUp by remember(countdown) { derivedStateOf { countdown.left <= 0f } }
    // A remote is always on it, so there that doesn't hold it.
    if (!skipVisible(controlsShown, timeUp, !tv && (focused || hovered || pressed))) return
    // Over the bare video it is filled, to be seen; among the controls it is as quiet as they are.
    val filled = !controlsShown
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).tvFocusIndicator(MaterialTheme.shapes.large, onAccent = filled),
        shape = MaterialTheme.shapes.large,
        color = if (filled) Palette.accent else Color.Black.copy(alpha = 0.6f),
        contentColor = if (filled) Palette.accentInk else Color.White,
        border = if (filled) null else BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        interactionSource = interaction,
    ) {
        Box(
            Modifier.drawBehind {
                if (!filled) return@drawBehind
                val height = 3.dp.toPx()
                drawRect(Palette.accentInk.copy(alpha = 0.5f), Offset(0f, size.height - height), Size(size.width * countdown.left, height))
            }.padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontSize = if (tv) 16.sp else 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The frame of a card over the video. */
private fun Modifier.promptCard(): Modifier {
    val shape = RoundedCornerShape(16.dp)
    return clip(shape).background(Color(0xFF191919).copy(alpha = 0.89f)).border(1.dp, Palette.line, shape)
}

@Composable
private fun UpNextCard(
    s: Session,
    seconds: Int,
    size: UpNextSize,
    picture: Boolean,
    playFocus: FocusRequester,
    onNext: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    val item = s.item
    val next = item?.episodes?.getOrNull(item.index + 1)
    val full = size == UpNextSize.Full
    val tv = LocalTv.current
    val frame = modifier.widthIn(max = if (tv) TvUpNextWidth else UpNextWidth).fillMaxWidth().promptCard().padding(if (full) 12.dp else 8.dp)
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            Text("Up next in $seconds", color = Palette.muted, style = if (tv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (next != null) Text(
                episodeTitle(next, item.index + 1), color = Color.White, maxLines = if (full) 2 else 1, overflow = TextOverflow.Ellipsis,
                style = if (tv) MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp, lineHeight = 21.sp) else MaterialTheme.typography.titleSmall.copy(lineHeight = 18.sp),
            )
        }
    }
    // A label is one line and whole: the padding gives way, and DialogButtons puts one below the other if it has to. In
    // one row with the words it gives way further, so that the countdown beside them is whole too.
    val padding = PaddingValues(horizontal = if (size == UpNextSize.Row) 4.dp else 8.dp, vertical = 8.dp)
    val play: @Composable () -> Unit = {
        Button(
            onClick = onNext, shape = MaterialTheme.shapes.medium, contentPadding = padding,
            modifier = Modifier.focusRequester(playFocus).tvFocusIndicator(MaterialTheme.shapes.medium, onAccent = true),
        ) { Answer("Play now") }
    }
    val cancel: @Composable () -> Unit = {
        Button(
            onClick = onCancel, shape = MaterialTheme.shapes.medium, contentPadding = padding,
            modifier = Modifier.tvFocusIndicator(MaterialTheme.shapes.medium),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.surface2, contentColor = Palette.text),
            border = BorderStroke(1.dp, Palette.line),
        ) { Answer("Cancel") }
    }
    if (size == UpNextSize.Row) {
        Row(frame, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f))
            play()
            cancel()
        }
        return
    }
    Column(frame, verticalArrangement = Arrangement.spacedBy(if (full) 8.dp else 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            next?.poster?.takeIf { picture && it.isNotBlank() }?.let {
                Box(Modifier.size(if (full) 96.dp else 64.dp, if (full) 54.dp else 36.dp).clip(MaterialTheme.shapes.small).background(Palette.surface2)) {
                    FirstPicture(listOf(it), item.details.posterHeaders) { }
                }
            }
            words(Modifier.weight(1f))
        }
        // Drawn 40 high; Material gives each a 48 target.
        DialogButtons {
            play()
            cancel()
        }
    }
}

@Composable
private fun Answer(label: String) {
    Text(label, maxLines = 1, softWrap = false)
}

/** Why nothing plays. A remote starts on trying again, and comes back to [sourcesFocus] from what that opened. */
@Composable
internal fun PlayerError(
    message: String, sourcesFocus: FocusRequester, retryFocus: FocusRequester, onSources: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(
        modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).widthIn(max = 380.dp).promptCard().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(message, color = Color.White, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onSources, modifier = Modifier.focusRequester(sourcesFocus).tvFocusIndicator(CircleShape, onAccent = true)) { Text("Sources") }
            OutlinedButton(onClick = onRetry, modifier = Modifier.focusRequester(retryFocus).tvFocusIndicator(CircleShape)) { Text("Try again") }
        }
    }
}
