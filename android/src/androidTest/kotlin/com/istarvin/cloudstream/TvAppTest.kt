package com.istarvin.cloudstream

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.MainActivity
import org.junit.Rule
import org.junit.Test

class TvAppTest {
    @get:Rule val compose = createEmptyComposeRule()

    /** A tab, row or button by its text. */
    private fun control(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text) and hasClickAction())
    private fun SemanticsNodeInteraction.press(key: Key) = performKeyInput { pressKey(key) }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    /** The app, signed in to a server that can't be reached: everything but the content has to keep working. */
    private fun offline(test: () -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.app
        val previous = app.api.server
        app.api.server = ServerConfig("http://127.0.0.1:1", "offline-ui-test")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { test() }
        } finally {
            app.api.server = previous
        }
    }

    @Test fun railNavigatesWithRemoteWhenServerIsOffline() = offline {
        control("Home").assertIsFocused().press(Key.DirectionDown)
        control("Search").assertIsFocused().press(Key.DirectionCenter)
        compose.onNodeWithText("Search every provider").assertExists()
        control("Search").press(Key.DirectionDown)
        control("Library").assertIsFocused().press(Key.DirectionDown)
        control("Downloads").assertIsFocused().press(Key.DirectionDown)
        control("Settings").assertIsFocused().press(Key.DirectionCenter)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Plugins"))
        control("Plugins").assertExists()
        captureTvScreen("tv-settings")
    }

    @Test fun settingsShowEachPageBesideTheListAndBackRetracesTheSteps() = offline {
        repeat(4) { compose.onNode(isFocused()).press(Key.DirectionDown) }
        control("Settings").assertIsFocused().press(Key.DirectionCenter)
        control("Settings").press(Key.DirectionRight)
        // Moving through the list is enough to see a page.
        control("General").assertIsFocused().press(Key.DirectionDown)
        control("Player").assertIsFocused()
        control("Left and right on the remote").assertExists()
        // Touch gestures have no place on a TV.
        compose.onNodeWithText("Swipe sideways to seek").assertDoesNotExist()
        control("Player").press(Key.DirectionCenter)
        control("Left and right on the remote").assertIsFocused()
        captureTvScreen("tv-settings-content-focus")
        back()
        control("Player").assertIsFocused()
        back()
        control("Settings").assertIsFocused()
    }
}
