package com.istarvin.cloudstream.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.TabularNumbers
import com.istarvin.cloudstream.ui.edgeLine
import com.istarvin.cloudstream.ui.formatTime
import com.istarvin.cloudstream.ui.rememberReducedMotion
import kotlin.math.abs
import kotlin.math.max

/** A run of seek taps on one [side] (-1 left, 1 right): what they add up to, and where the finger was last, if it was one. */
internal data class TapSeek(val side: Int, val seconds: Int, val at: Offset? = null)

/** How much of the width a double tap on a side takes; the arc shows the same part (see [playerGestures]). */
internal const val SeekSide = 0.38f

/** With the controls hidden: where a remote's seek landed, and whether the video now plays or waits. */
@Composable
internal fun RemoteFeedback(position: () -> Long?, duration: Long, playing: Boolean?) {
    val seekedTo = position()
    Box(Modifier.fillMaxSize()) {
        // As the button in the controls would be: the icon alone, in its soft shadow.
        if (playing != null) Box(
            Modifier.align(Alignment.Center).size(96.dp).drawBehind { drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0f)))) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (playing) Lucide.PlayFilled else Lucide.PauseFilled, if (playing) "Playing" else "Paused", tint = Color.White, modifier = Modifier.size(56.dp))
        }
        if (seekedTo != null && duration > 0) SeekTrack(
            seekedTo, duration, endTime(seekedTo, duration, timeLeft = true), from = null,
            Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * What a gesture is doing to the picture, shown while it does: the seconds that seek taps add up to, and the brightness
 * or volume. [swiping] brings the timeline that the controls would otherwise show, and reports its height to
 * [onTrackHeight]. It lies under the controls; [StatusPills] go over them.
 */
@Composable
internal fun Feedback(
    scrubTarget: Long?,
    scrubFrom: Long,
    duration: Long,
    swiping: Boolean,
    tapSeek: TapSeek?,
    tapSeekAt: Long,
    level: Pair<Boolean, Float>?,
    onTrackHeight: (Int) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        val tapped = keptWhile(tapSeek != null, tapSeek)
        AnimatedVisibility(tapSeek != null, enter = fadeIn(tween(100)), exit = fadeOut(tween(220))) {
            tapped?.let { TapSeekSide(it, tapSeekAt) }
        }

        val target = keptWhile(scrubTarget != null, scrubTarget)
        val from = keptWhile(scrubTarget != null, scrubFrom)
        AnimatedVisibility(swiping, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(120)), exit = fadeOut(tween(180))) {
            target?.let {
                SeekTrack(it, duration, formatTime(duration / 1000.0), from, Modifier.onSizeChanged { size -> onTrackHeight(size.height) })
            }
        }

        level?.let { (brightness, value) ->
            // The tint is a light one: the pill often stands half over the picture and half over the black beside it,
            // where a dark one would vanish.
            Column(
                Modifier.align(if (brightness) Alignment.CenterEnd else Alignment.CenterStart).safeDrawingPadding().padding(horizontal = 40.dp)
                    .glass(RoundedCornerShape(20.dp))
                    // As far from the round ends as from the sides. The icon has some of that room within itself.
                    .padding(start = 10.dp, top = 16.dp, end = 10.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.width(6.dp).height(120.dp).background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(3.dp)), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.width(6.dp).fillMaxHeight(value).background(Palette.accent, RoundedCornerShape(3.dp)))
                }
                Spacer(Modifier.height(8.dp))
                Icon(if (brightness) Lucide.Sun else Lucide.Volume2, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * The held or locked speed, and where a swipe or a drag of the timeline would land, at the top of the picture. They stand over the
 * controls, whose dark top would dim them.
 */
@Composable
internal fun StatusPills(holding: Boolean, holdSpeed: Float, locked: Boolean, scrubTarget: Long?, scrubFrom: Long, controlsShown: Boolean, topHeight: Int) {
    Box(Modifier.fillMaxSize()) {
        val target = keptWhile(scrubTarget != null, scrubTarget)
        val from = keptWhile(scrubTarget != null, scrubFrom)
        // While the controls show, the words go under their top row, whose height has the system's inset in it.
        val below = with(LocalDensity.current) { topHeight.toDp() } + 4.dp
        val top = Modifier.align(Alignment.TopCenter).then(
            if (controlsShown) Modifier.padding(top = below) else Modifier.safeDrawingPadding().padding(top = 16.dp),
        )
        // A lock's pill stays, so it makes way for a swipe's, which stands in the same place.
        Status(holding || (locked && scrubTarget == null), top) { HeldSpeed(holdSpeed, locked, holding) }
        Status(scrubTarget != null, top) { target?.let { ScrubReadout(it, it - from) } }
    }
}

/** Glass without the blur, which can't reach the video's own surface. */
private fun Modifier.glass(shape: Shape) = background(Palette.surface3.copy(alpha = 0.72f), shape).edgeLine(shape)

/** A pill that comes and goes at the top of the picture. */
@Composable
private fun Status(shown: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(shown, modifier, enter = fadeIn(tween(120)) + scaleIn(tween(180, easing = LinearOutSlowInEasing), initialScale = 0.9f), exit = fadeOut(tween(180))) {
        content()
    }
}

@Composable
internal fun HeldSpeed(speed: Float, locked: Boolean, holding: Boolean) {
    Row(
        Modifier.glass(CircleShape).animateContentSize().heightIn(min = 40.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("${formatSpeed(speed)}×", color = Color.White, style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
        if (locked) {
            Icon(Lucide.Lock, "Speed locked", Modifier.size(16.dp), tint = Color.White)
            // Says that the press was taken, and what it can do now.
            if (holding) Text("Swipe down to unlock", color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        } else SeekArrows(forward = true, size = 14.dp)
    }
}

/** Where the video would land, large, and beside it how far that is from where it was. */
@Composable
private fun ScrubReadout(target: Long, offset: Long) {
    Row(
        Modifier.glass(CircleShape).padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            formatTime(target / 1000.0), color = Color.White,
            style = MaterialTheme.typography.headlineMedium.merge(TabularNumbers), fontWeight = FontWeight.Bold,
        )
        Text(
            (if (offset >= 0) "+" else "−") + formatTime(abs(offset) / 1000.0), color = Color.White.copy(alpha = 0.75f),
            style = MaterialTheme.typography.titleMedium.merge(TabularNumbers),
        )
    }
}

/**
 * The timeline alone at the foot of the picture, where the controls have theirs, with the position over its start and
 * [end] over its end. [from] is
 * where a swipe set out: a mark stands there, and what a swipe back has crossed stays dimly lit.
 */
@Composable
private fun SeekTrack(position: Long, duration: Long, end: String, from: Long?, modifier: Modifier = Modifier) {
    val tv = LocalTv.current
    Column(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black.copy(alpha = 0.8f))))
            .then(if (tv) Modifier else Modifier.safeDrawingPadding())
            // Under a finger, as high as the timeline among the controls: over the row of buttons and in its own room.
            .padding(horizontal = playerEdge).padding(top = 48.dp, bottom = if (tv) TvEdgeY + 1.dp else 68.dp - TimelineOverlap),
        verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.End,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = wordStyle().merge(TabularNumbers)
            Text(formatTime(position / 1000.0), color = Color.White.copy(alpha = 0.85f), style = style)
            Text(end, color = Color.White.copy(alpha = 0.85f), style = style)
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val bar = (if (from == null) 6.dp else 10.dp).toPx()
            val top = (size.height - bar) / 2
            val round = CornerRadius(bar / 2)
            fun at(ms: Long) = (ms.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
            fun x(share: Float) = (if (rtl) 1f - share else share) * size.width
            val pill = Path().apply { addRoundRect(RoundRect(0f, top, size.width, top + bar, round)) }
            clipPath(pill) {
                fun part(to: Long, alpha: Float) {
                    val end = x(at(to))
                    val start = x(0f)
                    drawRect(Color.White.copy(alpha = alpha), Offset(minOf(start, end), top), Size(abs(end - start), bar))
                }
                drawRect(Color.White.copy(alpha = 0.3f), Offset(0f, top), Size(size.width, bar))
                if (from != null && from > position) part(from, 0.4f)
                part(position, 1f)
            }
            if (from != null) {
                val width = 3.dp.toPx()
                drawRoundRect(Color.White, Offset(x(at(from)) - width / 2, 0f), Size(width, size.height), CornerRadius(width / 2))
            }
        }
    }
}

/**
 * The side that was tapped, lit in an arc over the part of the picture that takes these taps, with a ripple from the
 * finger. [stamp] changes with every tap, which starts the ripple again.
 */
@Composable
private fun TapSeekSide(seek: TapSeek, stamp: Long) {
    val forward = seek.side > 0
    val ripple = remember { Animatable(1f) }
    LaunchedEffect(stamp) {
        ripple.snapTo(0f)
        ripple.animateTo(1f, tween(500, easing = LinearOutSlowInEasing))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = constraints.maxWidth
        // The sides are the screen's, whichever way the words run.
        Box(
            Modifier.align(if (forward) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                .width(maxWidth * SeekSide).fillMaxHeight()
                .drawBehind {
                    // Drawn for the left side and mirrored for the right: flat at the screen's edge, round toward the middle.
                    fun x(left: Float) = if (forward) size.width - left else left
                    val arc = Path().apply {
                        moveTo(x(0f), 0f)
                        lineTo(x(size.width * 0.72f), 0f)
                        quadraticTo(x(size.width * 1.28f), size.height / 2, x(size.width * 0.72f), size.height)
                        lineTo(x(0f), size.height)
                        close()
                    }
                    // Dark for a bright picture, and a little light for a dark one.
                    drawPath(arc, Color.Black.copy(alpha = 0.4f))
                    drawPath(arc, Color.White.copy(alpha = 0.07f))
                    val t = ripple.value
                    if (t < 1f) clipPath(arc) {
                        val finger = seek.at?.let { Offset(if (forward) it.x - (screen - size.width) else it.x, it.y) } ?: center
                        val reach = max(size.width, size.height) * 0.8f
                        drawCircle(Color.White.copy(alpha = 0.18f * (1f - t)), 24.dp.toPx() + reach * t, finger)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SeekArrows(forward, size = 20.dp)
                Text(
                    (if (forward) "+" else "−") + "${seek.seconds}s", color = Color.White,
                    style = MaterialTheme.typography.titleLarge.merge(TabularNumbers), fontWeight = FontWeight.Bold, fontSize = 20.sp,
                )
            }
        }
    }
}

/** Three arrows that light up one after another, toward where the video is going. */
@Composable
private fun SeekArrows(forward: Boolean, size: Dp) {
    val wave = if (rememberReducedMotion()) null else rememberInfiniteTransition(label = "arrows")
        .animateFloat(0f, 3f, infiniteRepeatable(tween(750, easing = LinearEasing)), label = "arrow")
    // Turned round as a whole, so that the light runs the other way too. Never mirrored for the language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // The icon has room beside its triangle, which would part the three.
        Row(Modifier.graphicsLayer { rotationZ = if (forward) 0f else 180f }, horizontalArrangement = Arrangement.spacedBy(-size * 0.2f)) {
            repeat(3) { index ->
                Icon(
                    Lucide.PlayFilled, null, tint = Color.White,
                    modifier = Modifier.size(size).graphicsLayer {
                        // Each is lit at once when its turn comes, and dims as the next one's does.
                        alpha = wave?.let { 0.35f + 0.65f * (1f - (it.value - index + 3f) % 3f).coerceAtLeast(0f) } ?: 1f
                    },
                )
            }
        }
    }
}
