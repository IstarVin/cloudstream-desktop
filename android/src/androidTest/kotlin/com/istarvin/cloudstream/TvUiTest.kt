package com.istarvin.cloudstream

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import com.istarvin.cloudstream.ui.RemoteTextField
import com.istarvin.cloudstream.ui.SubtitleSize
import com.istarvin.cloudstream.ui.ProviderPicker
import com.istarvin.cloudstream.data.PlayerPrefs
import desktop.api.ProviderDto
import org.junit.Assert.assertFalse
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import android.view.WindowManager
import org.junit.Before
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.istarvin.cloudstream.ui.AdaptiveSheet
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.LoadError
import com.istarvin.cloudstream.ui.PairScreen
import com.istarvin.cloudstream.ui.Poster
import com.istarvin.cloudstream.ui.tvFocusIndicator
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

internal fun captureTvScreen(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.waitForIdleSync()
    android.os.SystemClock.sleep(350)
    val screenshot = instrumentation.uiAutomation.takeScreenshot()
    File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use {
        screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }
    screenshot.recycle()
}

@Composable
private fun TestTheme(content: @Composable () -> Unit) {
    AppTheme { Surface(Modifier.fillMaxSize(), content = content) }
}

class TvUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun configureWindow() {
        compose.runOnUiThread {
            // Match MainActivity so IME insets are dispatched to Compose on older Android versions.
            WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false)
            @Suppress("DEPRECATION") // still what MainActivity's manifest asks for
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @Test fun textEntryRequiresOkAndBackDoesNotReopenKeyboard() = keyboardFlow(inSheet = false)

    @Test fun dialogKeyboardBackKeepsPickerOpenAndAllowsNavigation() = keyboardFlow(inSheet = true)

    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    private fun keyboardFlow(inSheet: Boolean) {
        val first = FocusRequester()
        var imeVisible = false
        var dismissed = false
        compose.setContent {
            TestTheme {
                val fields: @Composable () -> Unit = {
                    val visible = WindowInsets.isImeVisible
                    SideEffect { imeVisible = visible }
                    val text = remember { mutableStateOf("") }
                    Column {
                        RemoteTextField(text.value, { text.value = it }, label = { Text("Remote input") },
                            modifier = Modifier.focusRequester(first))
                        Button(onClick = {}) { Text("Next setting") }
                    }
                }
                if (inSheet) AdaptiveSheet(onDismissRequest = { dismissed = true }) { fields() }
                else fields()
            }
        }
        compose.runOnIdle { first.requestFocus() }
        compose.onNodeWithText("Remote input").assertIsFocused()
        compose.runOnIdle { assertFalse(imeVisible) }
        compose.onNodeWithText("Remote input").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Next setting").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Remote input").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5_000) { imeVisible }
        compose.onNodeWithText("Remote input").performTextInput("source")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { !imeVisible }
        compose.runOnIdle { assertFalse(dismissed) }
        compose.onNodeWithText("Remote input").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Next setting").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle { assertFalse(imeVisible) }
        compose.onNodeWithText("Remote input").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5_000) { imeVisible }
    }

    @Test fun subtitleSliderAdjustsHorizontallyAndNavigatesVertically() {
        var saved = 1f
        compose.setContent {
            TestTheme {
                // As wide as the settings rows around it: the focus search favours what is centred on where it comes from.
                Column {
                    Button(onClick = {}, Modifier.fillMaxWidth()) { Text("Before slider") }
                    SubtitleSize(PlayerPrefs()) { saved = it }
                    Button(onClick = {}, Modifier.fillMaxWidth()) { Text("After slider") }
                }
            }
        }
        val slider = compose.onNodeWithContentDescription("Subtitle size")
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        slider.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(1.05f, saved, 0.001f) }
        slider.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertEquals(1f, saved, 0.001f) }
        slider.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("After slider").assertIsFocused()
        compose.runOnIdle { assertEquals(1f, saved, 0.001f) }
        compose.onNodeWithText("After slider").performKeyInput { pressKey(Key.DirectionUp) }
        slider.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Before slider").assertIsFocused()
        compose.runOnIdle { assertEquals(1f, saved, 0.001f) }
        captureTvScreen("tv-subtitle-size")
    }

    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    @Test fun sourcePickerOpensWithoutKeyboardAndAllowsRemoteSelection() {
        var imeVisible = false
        var picked: String? = null
        compose.setContent {
            TestTheme {
                val visible = WindowInsets.isImeVisible
                SideEffect { imeVisible = visible }
                ProviderPicker(
                    providers = listOf(ProviderDto("Example source", "Example plugin", "https://example.com", "en",
                        listOf("Movie", "Anime", "TvSeries"), false, true, null)),
                    selected = "Example source", categories = setOf("movies"), onCategories = {}, onDismiss = {},
                    onPick = { picked = it }, onManage = {}, onLocal = {},
                )
            }
        }
        compose.onNodeWithText("Example source").assertIsFocused()
        compose.onNodeWithContentDescription("Find a source by name, plugin or language")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { assertFalse(imeVisible) }
        captureTvScreen("tv-source-picker")
        compose.onNodeWithText("Example source").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Example source").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("Example source", picked) }
    }

    @Test fun sourcePickerStartsOnTheCurrentSourceFarDownTheList() {
        compose.setContent {
            TestTheme {
                ProviderPicker(
                    providers = (10..39).map { ProviderDto("Source $it", "Plugin", "https://example.com", "en", listOf("Movie"), false, true, null) },
                    selected = "Source 30", categories = setOf("movies"), onCategories = {}, onDismiss = {}, onPick = {}, onManage = {}, onLocal = {},
                )
            }
        }
        compose.onNodeWithText("Source 30").assertIsDisplayed().assertIsFocused()
    }

    @Test fun sourcePickerWaitsForATypeAndResetEmptiesItAgain() {
        val categories = mutableStateOf(emptySet<String>())
        compose.setContent {
            TestTheme {
                ProviderPicker(
                    providers = listOf(ProviderDto("Example source", "Plugin", "https://example.com", "en", listOf("Movie"), false, true, null)),
                    selected = "Example source", categories = categories.value, onCategories = { categories.value = it },
                    onDismiss = {}, onPick = {}, onManage = {}, onLocal = {},
                )
            }
        }
        compose.onNodeWithText("Example source").assertDoesNotExist()
        compose.onNodeWithText("Reset filters").assertDoesNotExist()
        compose.onNodeWithText("Choose a type or search to see sources").assertIsDisplayed()
        compose.onNodeWithText("Movies").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Example source").assertIsDisplayed()
        compose.onNodeWithText("Movies").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Reset filters").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Example source").assertDoesNotExist()
        compose.onNodeWithContentDescription("Find a source by name, plugin or language").assertIsFocused()
    }

    @Test fun failureKeepsItsMessageBehindDetailsAndItsButtonWhileTrying() {
        val busy = mutableStateOf(false)
        var tries = 0
        compose.setContent {
            TestTheme { LoadError("Couldn't load this row", "HTTP 503", { tries++; busy.value = true }, block = false, busy = busy.value) }
        }
        compose.onNodeWithText("HTTP 503").assertDoesNotExist()
        compose.onNodeWithText("Try again").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Try again").performKeyInput { pressKey(Key.DirectionCenter) }
        // The same button, still focused, and a second press is ignored.
        compose.onNodeWithText("Trying again…").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, tries) }
        compose.onNodeWithText("Trying again…").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Details").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("HTTP 503").assertIsDisplayed()
    }

    @Test fun signInStartsWithServerAddressAndRemoteFocus() {
        compose.setContent { TestTheme { PairScreen(null) {} } }
        compose.onNodeWithText("Server address").assertIsFocused()
        compose.onNodeWithText("Token").assertDoesNotExist()
        compose.onNodeWithText("Scan pairing code").assertDoesNotExist()
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        captureTvScreen("tv-sign-in")
    }

    @Test fun postersNavigateAndActivateWithDpad() {
        val first = FocusRequester()
        var opened: String? = null
        compose.setContent {
            TestTheme {
                Row {
                    Poster("First title", null, modifier = Modifier.focusRequester(first)) { opened = "first" }
                    Poster("Second title", null) { opened = "second" }
                }
            }
        }
        compose.runOnIdle { first.requestFocus() }
        compose.onNodeWithText("First title").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Second title").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("second", opened) }
        captureTvScreen("tv-posters")
    }

    @Test fun tvPickerContainsFocusAndBackReturnsToTrigger() {
        val trigger = FocusRequester()
        compose.setContent {
            TestTheme {
                val open = remember { mutableStateOf(false) }
                Button(onClick = { open.value = true }, modifier = Modifier.focusRequester(trigger).tvFocusIndicator()) { Text("Open picker") }
                if (open.value) AdaptiveSheet(onDismissRequest = { open.value = false }) {
                    Button(onClick = {}, modifier = Modifier.tvFocusIndicator()) { Text("Only choice") }
                }
            }
        }
        compose.runOnIdle { trigger.requestFocus() }
        compose.onNodeWithText("Open picker").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Only choice").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Only choice").assertIsFocused()
        captureTvScreen("tv-picker")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Only choice").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Only choice").assertDoesNotExist()
        compose.onNodeWithText("Open picker").assertIsFocused()
    }
}
