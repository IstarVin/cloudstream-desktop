package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.istarvin.cloudstream.ui.AppUpdateContent
import com.istarvin.cloudstream.ui.AppUpdateDialog
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.update.AndroidRelease
import com.istarvin.cloudstream.update.ReleaseAsset
import com.istarvin.cloudstream.update.ReleaseNotes
import com.istarvin.cloudstream.update.UpdateState
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.SettingsScreen
import org.junit.Rule
import org.junit.Test

class AppUpdatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun currentVersionOffersAnotherCheck() {
        var checks = 0
        compose.setContent {
            AppTheme { Surface(Modifier.fillMaxSize()) {
                AppUpdateContent("0.1", UpdateState.Current, { checks++ }, {}, {}, {})
            } }
        }
        compose.onNodeWithText("You're up to date.").assertExists()
        compose.onNodeWithText("Check for updates").performClick()
        assertEquals(1, checks)
        captureTvScreen("app-updates-current")
    }

    @Test fun checkingShowsOneSpinnerAndKeepsTheButtonInPlace() {
        var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        compose.setContent {
            AppTheme { CompositionLocalProvider(LocalTv provides true) {
                Surface(Modifier.fillMaxSize()) { AppUpdateContent("0.1", state, {}, {}, {}, {}) }
            } }
        }
        val button = compose.onNodeWithText("Check for updates")
        button.requestFocus()
        button.assertIsFocused()
        val before = button.getUnclippedBoundsInRoot()
        // A spinner never lets the test go idle on its own.
        compose.mainClock.autoAdvance = false
        state = UpdateState.Checking
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Checking…").assertExists()
        assertEquals(before, button.getUnclippedBoundsInRoot())
        button.assertIsFocused()
        captureTvScreen("app-updates-checking")
        state = UpdateState.Current
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("You're up to date.").assertExists()
        assertEquals(before, button.getUnclippedBoundsInRoot())
        button.assertIsFocused()
    }

    @Test fun failedCheckSaysWhyOnItsButton() {
        var checks = 0
        compose.setContent {
            AppTheme { Surface(Modifier.fillMaxSize()) { AppUpdateContent("0.1", UpdateState.Failed("Try again later."), { checks++ }, {}, {}, {}) } }
        }
        compose.onNodeWithText("Try again later.", substring = true).performClick()
        assertEquals(1, checks)
        captureTvScreen("app-updates-check-failed")
    }

    @Test fun downloadingOffersCancellation() {
        var cancellations = 0
        compose.setContent {
            AppTheme { Surface(Modifier.fillMaxSize()) {
                AppUpdateContent("0.1", UpdateState.Downloading(AndroidRelease("android-v0.2.0"), 1048576, 4194304),
                    {}, {}, {}, { cancellations++ })
            } }
        }
        compose.onNodeWithText("1.0 MB of 4.0 MB").assertExists()
        compose.onNodeWithText("Check for updates").assertDoesNotExist()
        captureTvScreen("app-updates-downloading")
        compose.onNodeWithText("Cancel download").performClick()
        assertEquals(1, cancellations)
    }

    @Test fun failedDownloadOffersRetry() {
        var retries = 0
        compose.setContent {
            AppTheme { Surface(Modifier.fillMaxSize()) {
                AppUpdateContent("0.1", UpdateState.Failed("Download failed. Try again.", AndroidRelease("android-v0.2.0")),
                    {}, { retries++ }, {}, {})
            } }
        }
        compose.onNodeWithText("Download failed. Try again.").assertExists()
        compose.onNodeWithText("Retry download").performClick()
        assertEquals(1, retries)
        captureTvScreen("app-updates-failed")
    }

    @Test fun updatesAreAvailableWithoutAReachableDesktop() {
        compose.setContent { AppTheme { SettingsScreen(onUnpair = {}, onPickServer = {}, onAddServer = {}) } }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("App updates"))
        compose.onNodeWithText("App updates").performClick()
        compose.onNodeWithText("Installed version").assertExists()
        compose.onNodeWithText("Check for updates").assertIsEnabled()
        captureTvScreen("app-updates")
    }

    @Test fun changelogOpensOlderVersions() {
        compose.setContent { AppTheme { SettingsScreen(onUnpair = {}, onPickServer = {}, onAddServer = {}) } }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("App updates"))
        compose.onNodeWithText("App updates").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("What's new").fetchSemanticsNodes().isNotEmpty() }
        captureTvScreen("changelog")
        val change = hasText("Audio starts in the title's original language", substring = true)
        compose.onNodeWithTag("settings-content").performScrollToNode(hasText("Version 0.0.14"))
        compose.onNode(change).assertDoesNotExist()
        compose.onNodeWithText("Version 0.0.14").performClick()
        compose.onNode(change).assertExists()
        captureTvScreen("changelog-older")
    }

    @Test fun updateDialogShowsEveryNewVersionAndStartsOnItsButton() {
        val release = AndroidRelease("android-v0.3.0", assets = listOf(ReleaseAsset("cloudstream-android-0.3.0.apk", "https://example.com", 4194304)))
        val notes = listOf(ReleaseNotes("0.3.0", "## Added\n\n- **Changelog** in the app"), ReleaseNotes("0.2.0", "## Fixed\n\n- A `crash`"))
        compose.setContent {
            AppTheme { CompositionLocalProvider(LocalTv provides true) { AppUpdateDialog(release, notes, ready = false, onDismiss = {}, onConfirm = {}) } }
        }
        compose.onNodeWithText("Changelog in the app").assertExists()
        compose.onNodeWithText("Version 0.2.0").assertExists()
        compose.onNodeWithText("A crash").assertExists()
        compose.waitForIdle()
        captureTvScreen("app-update-dialog")
        compose.onNodeWithText("Download update").assertIsFocused()
    }
}
