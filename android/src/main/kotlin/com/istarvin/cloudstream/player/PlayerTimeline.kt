package com.istarvin.cloudstream.player

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import com.istarvin.cloudstream.ui.tvSliderNavigation
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.ui.Palette
import desktop.player.SkipRange

/**
 * The timeline: a bar without a thumb that grows while it is held. It is still Material's slider, for
 * its dragging, keys and accessibility; its thumb takes no width, so the bar's ends are the video's ends under a finger.
 * For a remote Left and Right move it by [remoteStep] seconds, and Up and Down leave it.
 */
@Composable
internal fun Timeline(
    position: () -> Long,
    duration: Long,
    buffered: () -> Long,
    skips: List<SkipRange>,
    onScrub: (Long, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    remoteStep: Int? = null,
) {
    val max = duration.coerceAtLeast(1L).toFloat()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // The slider reports a drag but not a finger that only rests on it.
    var touched by remember { mutableStateOf(false) }
    val grown = duration > 0 && (touched || focused)
    // With the system's animations off this changes at once.
    val bar by animateDpAsState(if (grown) 10.dp else 6.dp, tween(if (grown) 140 else 180), label = "timeline")
    Slider(
        value = if (duration > 0) position().toFloat().coerceIn(0f, max) else 0f,
        onValueChange = { onScrub(it.toLong(), false) },
        onValueChangeFinished = { onScrub(position(), true) },
        valueRange = 0f..max,
        enabled = duration > 0,
        interactionSource = interaction,
        modifier = modifier.tvSliderNavigation().heightIn(min = 48.dp).semantics { contentDescription = "Playback position" }
            .onPreviewKeyEvent { event ->
                if (remoteStep == null || duration <= 0 || event.key != Key.DirectionLeft && event.key != Key.DirectionRight) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) {
                    val by = remoteStep * 1000L * if (event.key == Key.DirectionLeft) -1 else 1
                    onScrub(remoteSeekPosition(position(), duration, by), false)
                } else if (event.type == KeyEventType.KeyUp) onScrub(position(), true)
                true
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    // Watched on the way in and left for the slider to use.
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touched = true
                    try {
                        while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit
                    } finally {
                        touched = false
                    }
                }
            },
        thumb = { Spacer(Modifier.size(width = 0.dp, height = 48.dp)) },
        track = { state ->
            // As tall as the touch area, so that the bar grows around its middle without moving anything.
            Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.fillMaxWidth().height(bar)
                        .drawBehind {
                            if (!focused) return@drawBehind
                            // A 2 wide ring, 3 outside the bar: the keyboard's focus. A remote's is as wide as its others.
                            val width = (if (remoteStep == null) 2.dp else 3.dp).toPx()
                            val out = 3.dp.toPx() + width / 2
                            drawRoundRect(
                                Color.White, Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2),
                                CornerRadius(size.height / 2 + out), style = Stroke(width),
                            )
                        }
                        .clip(CircleShape)
                        .drawBehind {
                            val rtl = layoutDirection == LayoutDirection.Rtl
                            fun part(from: Float, to: Float, color: Color) {
                                val start = from.coerceIn(0f, 1f)
                                val end = to.coerceIn(0f, 1f)
                                if (end > start) drawRect(
                                    color, Offset((if (rtl) 1f - end else start) * size.width, 0f),
                                    Size((end - start) * size.width, size.height),
                                )
                            }
                            part(0f, 1f, Color.White.copy(alpha = 0.3f))
                            if (duration <= 0) return@drawBehind
                            part(0f, buffered() / max, Palette.accent.copy(alpha = 0.35f))
                            // Under the played part, so that the position shows inside a skipped range too.
                            skips.forEach { part((it.start * 1000 / max).toFloat(), (it.end * 1000 / max).toFloat(), Palette.good.copy(alpha = 0.85f)) }
                            part(0f, state.value / max, Palette.accent)
                        },
                )
            }
        },
    )
}
