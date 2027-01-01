@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.source.SilenceMediaSource
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.player.PlayerScreen
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.Session
import com.istarvin.cloudstream.player.Timeline
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.LocalTv
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The player on a phone or tablet. */
class TouchPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun theTimelineReachesBothEndsAndMapsAFingerToThem() {
        var position by mutableLongStateOf(30_000L)
        var released = 0
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalTv provides false) {
                    Box(Modifier.width(300.dp)) {
                        Timeline({ position }, 60_000L, { 0L }, emptyList(), { target, done -> if (done) released++ else position = target })
                    }
                }
            }
        }
        val timeline = compose.onNodeWithContentDescription("Playback position")
        fun drag(to: (width: Int) -> Float) = timeline.performTouchInput {
            down(center)
            // Past the end, in steps, so that it is a drag and not a press.
            val target = to(width)
            for (step in 1..4) moveTo(Offset(center.x + (target - center.x) * step / 4, center.y))
            up()
        }

        drag { -it.toFloat() }
        compose.runOnIdle { assertEquals(0L, position) }
        drag { it * 2f }
        compose.runOnIdle { assertEquals(60_000L, position) }
        compose.runOnIdle { assertEquals(2, released) }

        // No thumb's width is kept at the ends: near the start is near the start, not the start.
        // The node itself is wider than the bar: Material adds room around a slider for screen readers.
        timeline.performTouchInput { click(Offset(center.x - 150.dp.toPx() + 6.dp.toPx(), center.y)) }
        compose.runOnIdle { assertEquals(1_200f, position.toFloat(), 250f) }
    }

    @Test fun pressingTheTimeSwitchesItToWhatIsLeft() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing")
            vm.player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(60_000_000L).createMediaSource())
            vm.player.prepare()
        }
        val chosen = mutableListOf<Boolean>()
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalTv provides false) {
                    PlayerScreen(vm, PlayerPrefs(), false, {}, {}, onTimeLeft = { chosen += it })
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("1:00").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Show time remaining").performClick()
        compose.onNodeWithText("−1:00").assertExists()
        compose.onNodeWithContentDescription("Show total duration").performClick()
        compose.onNodeWithText("1:00").assertExists()
        compose.runOnIdle { assertEquals(listOf(true, false), chosen) }
    }

    @Test fun aDoubleTapInTheMiddlePausesAndResumes() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing")
            vm.player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(60_000_000L).createMediaSource())
            vm.player.prepare()
            vm.player.play()
        }
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalTv provides false) { PlayerScreen(vm, PlayerPrefs(), false, {}, {}) }
            }
        }
        // Above the play button, which takes its own taps while the controls are up.
        fun doubleTap() = compose.onRoot().performTouchInput { doubleClick(Offset(centerX, height * 0.3f)) }

        doubleTap()
        compose.runOnIdle { assertFalse(vm.player.playWhenReady) }
        doubleTap()
        compose.runOnIdle { assertTrue(vm.player.playWhenReady) }
        // It stayed a pause and a resume: neither was also taken for the tap that hides the controls.
        compose.onNodeWithContentDescription("Show time remaining").assertExists()
    }

    @Test fun aHeldSpeedSwipedUpStaysUntilItIsHeldAndSwipedDown() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing")
            vm.player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(600_000_000L).createMediaSource())
            vm.player.prepare()
            vm.player.play()
        }
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalTv provides false) { PlayerScreen(vm, PlayerPrefs(), false, {}, {}) }
            }
        }
        compose.waitUntil(5_000) { compose.runOnUiThread { vm.player.isPlaying } }
        /** Holds the picture, swipes the held finger by each of [swipes] dp, and lifts it. */
        fun hold(vararg swipes: Int) {
            compose.onRoot().performTouchInput { down(Offset(centerX, height * 0.6f)) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onRoot().performTouchInput {
                swipes.forEach { moveBy(Offset(0f, it.dp.toPx())) }
                up()
            }
        }
        fun speed() = compose.runOnIdle { vm.player.playbackParameters.speed }
        fun locked() = compose.onAllNodesWithContentDescription("Speed locked").fetchSemanticsNodes().isNotEmpty()

        hold()
        assertEquals(1f, speed())

        hold(-80)
        assertEquals(2f, speed())
        assertTrue(locked())

        // A held finger is told what it can do, for as long as it is held.
        fun hinted() = compose.onAllNodesWithText("Swipe down to unlock").fetchSemanticsNodes().isNotEmpty()
        assertFalse(hinted())
        compose.onRoot().performTouchInput { down(Offset(centerX, height * 0.6f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(hinted())
        compose.onRoot().performTouchInput { up() }
        compose.waitUntil(5_000) { !hinted() }
        // Holding alone leaves the lock on.
        assertEquals(2f, speed())

        hold(80)
        assertEquals(1f, speed())
        compose.waitUntil(5_000) { !locked() }

        // Both within one hold.
        hold(-80, 80)
        assertEquals(1f, speed())
    }
}
