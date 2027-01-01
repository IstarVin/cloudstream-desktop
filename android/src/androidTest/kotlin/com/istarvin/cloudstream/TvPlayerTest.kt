@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import androidx.annotation.OptIn
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.player.PlayerScreen
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.SKIP_PROMPT_MS
import com.istarvin.cloudstream.player.Session
import com.istarvin.cloudstream.ui.AppTheme
import desktop.player.SkipRange
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TvPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun remoteCanSeekRevealControlsAndClosePlaybackPicker() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            // Local silent media exercises the real player without a server or external stream.
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing")
            vm.player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(60_000_000L).createMediaSource())
            vm.player.prepare()
        }
        compose.setContent { AppTheme { PlayerScreen(vm, PlayerPrefs(), false, {}, {}) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Play").assertIsFocused()
        compose.onNodeWithText("Lock").assertDoesNotExist()
        captureTvScreen("tv-player")

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isEmpty() }
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(10_000L, vm.player.currentPosition) }
        compose.onNodeWithText("+10s").assertExists()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithContentDescription("Play").assertIsFocused()
        compose.runOnIdle { assertEquals(false, vm.player.playWhenReady) }

        // A panel opens on the current choice, and closing it goes back to its button.
        compose.onNodeWithText("Speed").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Speed").performKeyInput { pressKey(Key.DirectionCenter) }
        awaitFocus(compose.onNodeWithText("1×"))
        captureTvScreen("tv-player-speed")
        back()
        awaitFocus(compose.onNodeWithText("Speed"))

        // "Up next" takes the focus, and Back turns it down.
        val session = vm.session as MutableStateFlow<Session>
        compose.runOnUiThread { session.value = session.value.copy(upNext = 5) }
        awaitFocus(compose.onNodeWithText("Play now"))
        captureTvScreen("tv-player-up-next")
        back()
        compose.runOnIdle { assertEquals(null, session.value.upNext) }
        awaitFocus(compose.onNodeWithContentDescription("Play"))

        // So does "Skip opening" once the controls are hidden.
        back()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isEmpty() }
        val opening = SkipRange("op", 0.0, 50.0)
        // It counts down by frames, and the test's clock would run through all of them at once.
        compose.mainClock.autoAdvance = false
        fun offerSkip(range: SkipRange) {
            compose.runOnUiThread { session.value = session.value.copy(skips = listOf(range), skip = range) }
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Skip opening").assertIsFocused()
        }
        offerSkip(opening)
        captureTvScreen("tv-player-skip")
        back()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Skip opening").assertDoesNotExist()
        // Left alone it goes by itself.
        offerSkip(opening.copy(end = 40.0))
        compose.mainClock.advanceTimeBy(SKIP_PROMPT_MS)
        compose.onNodeWithText("Skip opening").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        // The remote has the video again: OK brings the controls back.
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitFocus(compose.onNodeWithContentDescription("Play"))
    }

    /** Until Android 16 Back is a key press like any other, which must not end at the video behind the focused button. */
    @Test fun oneBackIsEnoughOverTheBareVideo() {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread { vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java] }
        @Suppress("UNCHECKED_CAST")
        val session = vm.session as MutableStateFlow<Session>
        compose.runOnUiThread { session.value = Session(status = "playing") }
        compose.setContent { AppTheme { PlayerScreen(vm, PlayerPrefs(), false, {}, {}) } }
        fun hideControls() {
            awaitFocus(compose.onNodeWithContentDescription("Play"))
            back()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isEmpty() }
        }

        hideControls()
        compose.runOnUiThread { session.value = session.value.copy(upNext = 5) }
        awaitFocus(compose.onNodeWithText("Play now"))
        back()
        compose.runOnIdle { assertEquals("the countdown is off", null, session.value.upNext) }

        hideControls()
        compose.runOnUiThread { session.value = session.value.copy(status = "error", message = "No link worked") }
        awaitFocus(compose.onNodeWithText("Try again"))
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue("Back leaves the player", compose.activity.isFinishing)
    }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun awaitFocus(node: SemanticsNodeInteraction) = compose.waitUntil(5_000) { runCatching { node.assertIsFocused() }.isSuccess }
}
