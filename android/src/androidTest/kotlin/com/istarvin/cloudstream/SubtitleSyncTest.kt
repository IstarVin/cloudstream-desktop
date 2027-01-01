@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import android.graphics.Color
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerScreen
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.Session
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.LocalTv
import desktop.api.SubtitleDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Showing a subtitle earlier or later. Every sample has "First line" from 1 to 2 s and "Second line" from 8 to 9 s. */
class SubtitleSyncTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: PlayerViewModel

    /** Opens [asset], paused at 5 s, where neither line shows. */
    private fun open(asset: String, tv: Boolean = false) {
        val video = File(instrumentation.targetContext.cacheDir, asset)
        instrumentation.context.assets.open(asset).use { input -> video.outputStream().use(input::copyTo) }
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing")
            vm.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(video)), 5_000)
            vm.player.prepare()
        }
        compose.setContent {
            AppTheme { CompositionLocalProvider(LocalTv provides tv) { PlayerScreen(vm, PlayerPrefs(), false, {}, {}) } }
        }
        await("ready") { vm.player.playbackState == Player.STATE_READY }
    }

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) {
            if (compose.runOnUiThread(check)) return
            Thread.sleep(50)
        }
        throw AssertionError("Never: $what; delay ${vm.timing.value}, cues ${compose.runOnUiThread { shown() }}")
    }

    private fun shown() = vm.player.currentCues.cues.joinToString { it.text.toString() }

    private fun withSubtitle(format: String, type: String, body: String, tv: Boolean = false, test: (SubtitleDto) -> Unit) {
        val api = (instrumentation.targetContext.applicationContext as android.app.Application).app.api
        val before = api.server
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().setHeader("Content-Type", type).body(body).build())
            api.server = ServerConfig(server.url("/").toString().trimEnd('/'), "test")
            try {
                open("subtitle-background.mp4", tv)
                val subtitle = SubtitleDto("sync-$format", "English", "https://example.invalid/sub.$format", format)
                compose.runOnUiThread { vm.selectSubtitle(subtitle) }
                await("subtitle on screen") { vm.timing.value?.subtitle == subtitle.id && vm.player.playbackState == Player.STATE_READY }
                test(subtitle)
            } finally {
                api.server = before
            }
        }
    }

    /** Both ways, across a seek and back: what is shown has to be the same as if the file had these times. */
    private fun movesText() {
        fun delay(ms: Long) = compose.runOnUiThread { vm.setSubtitleDelay(ms) }
        assertEquals("", compose.runOnUiThread { shown() })
        delay(-3_500)
        await("the second line early") { shown() == "Second line" }
        delay(3_500)
        await("the first line late") { shown() == "First line" }
        compose.runOnUiThread { vm.player.seekTo(1_500) }
        await("nothing where the line was") { vm.player.playbackState == Player.STATE_READY && shown() == "" }
        compose.runOnUiThread { vm.player.seekTo(5_000) }
        await("the first line again") { shown() == "First line" }
        delay(0)
        await("nothing without a delay") { shown() == "" }
        // Played, as Media3 shows no side-loaded line that a paused video is moved to the middle of.
        compose.runOnUiThread { vm.player.seekTo(7_500); vm.player.play() }
        await("the second line in its place") { shown() == "Second line" }
        compose.runOnUiThread { assertTrue(vm.player.currentPosition in 8_000..9_100) }
    }

    @Test fun movesASideLoadedSubtitle() = withSubtitle("srt", "application/x-subrip", SRT) { movesText() }

    @Test fun movesTheStreamsOwnSubtitle() {
        open("subtitle-tracks.mkv")
        embedded("en")
        // Nothing before the start position was read, so the video has to have been there.
        compose.runOnUiThread { vm.player.seekTo(0) }
        await("start") { vm.player.playbackState == Player.STATE_READY }
        compose.runOnUiThread { vm.listSubtitleLines(true) }
        await("both lines read") { runBlocking { vm.subtitleLines() }.map { it.text } == listOf("First line", "Second line") }
        compose.runOnUiThread { vm.listSubtitleLines(false); vm.player.seekTo(5_000) }
        await("ready") { vm.player.playbackState == Player.STATE_READY }
        movesText()
    }

    private fun embedded(language: String) {
        compose.runOnUiThread {
            val group = vm.player.currentTracks.groups.first { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).language == language }
            vm.selectEmbedded(group, 0)
        }
        await("track on") { vm.timing.value?.format?.language == language }
    }

    @Test fun movesASideLoadedAssSubtitle() = withSubtitle("ass", "text/x-ssa", ASS) { movesAss() }

    @Test fun movesTheStreamsOwnAssSubtitle() {
        open("subtitle-tracks.mkv")
        embedded("ja")
        movesAss()
    }

    private fun movesAss() {
        compose.runOnUiThread { vm.player.play() }
        await("played") { vm.player.currentPosition > 5_300 }
        compose.runOnUiThread { vm.player.pause() }
        // Out of the way of what is counted.
        await("lines") { runBlocking { vm.subtitleLines() }.any { it.text == "Second line" } }
        fun visible(expected: Boolean) {
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                if ((whitePixels() > 50) == expected) return
                Thread.sleep(100)
            }
            throw AssertionError("ASS caption visible: ${!expected}")
        }
        hideControls()
        visible(false)
        compose.runOnUiThread { vm.setSubtitleDelay(-3_000) }
        visible(true)
        compose.runOnUiThread { vm.setSubtitleDelay(0) }
        visible(false)
    }

    private fun hideControls() {
        compose.onNodeWithContentDescription("Lock controls").performClick()
        compose.waitForIdle()
        instrumentation.uiAutomation.executeShellCommand("input tap 200 200").close()
        Thread.sleep(800)
    }

    /** In the lower part of the middle, where the caption goes. */
    private fun whitePixels(): Int {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        var white = 0
        for (y in bitmap.height / 2 until bitmap.height * 95 / 100 step 2) for (x in bitmap.width / 4 until bitmap.width * 3 / 4 step 2) {
            val pixel = bitmap.getPixel(x, y)
            if (Color.red(pixel) > 200 && Color.green(pixel) > 200 && Color.blue(pixel) > 200) white++
        }
        bitmap.recycle()
        return white
    }

    @Test fun pressingALineHasItStartNow() = withSubtitle("srt", "application/x-subrip", SRT) {
        compose.onNodeWithContentDescription("Subtitles & audio").performClick()
        compose.onNodeWithText("Sync").performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Second line").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("0:08").assertExists()
        compose.onNodeWithTag("said", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithText("Second line").performClick()
        compose.runOnIdle { assertEquals(-3_000L, vm.timing.value?.delay) }
        await("the pressed line") { shown() == "Second line" }
        // The row says both; the other "0:05" is the video's position.
        compose.onNodeWithText("Second line").assertIsSelected().assertTextContains("0:05")
        compose.onNodeWithText("3 s earlier", substring = true).assertExists()
        // Only the line being said shows how far it is, also half way through.
        compose.onNodeWithTag("said", useUnmergedTree = true).assertExists()
        compose.runOnUiThread { vm.setSubtitleDelay(-3_500) }
        compose.waitForIdle()
        captureTvScreen("subtitle-sync-said")
        compose.onNodeWithTag("said", useUnmergedTree = true).assertExists()
        compose.runOnUiThread { vm.setSubtitleDelay(-3_000) }

        // By hand from there, faster than the screen is drawn.
        compose.onNodeWithContentDescription("0.1 seconds later").performClick()
        compose.onNodeWithContentDescription("0.1 seconds later").performClick()
        compose.onNodeWithContentDescription("1 second earlier").performClick()
        compose.runOnIdle { assertEquals(-3_800L, vm.timing.value?.delay) }
        compose.onNodeWithText("Reset", substring = true).performClick()
        compose.runOnIdle { assertEquals(0L, vm.timing.value?.delay) }
        compose.onNodeWithText("No delay").assertExists()
        await("nothing at 5 s") { shown() == "" }
    }

    @Test fun aRemoteCanDoIt() = withSubtitle("srt", "application/x-subrip", SRT, tv = true) {
        // Where another test's touches have left it, nothing takes the focus.
        instrumentation.setInTouchMode(false)
        fun press(key: Int) {
            instrumentation.sendKeyDownUpSync(key)
            compose.waitForIdle()
        }
        fun awaitFocus(node: SemanticsNodeInteraction) = compose.waitUntil(5_000) { runCatching { node.assertIsFocused() }.isSuccess }
        compose.onNodeWithText("Audio & subs").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Sync").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)

        // It opens on the line that was said last.
        awaitFocus(compose.onNodeWithText("First line"))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitFocus(compose.onNodeWithText("Second line"))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        await("the chosen line") { vm.timing.value?.delay == -3_000L && shown() == "Second line" }
        compose.onNodeWithText("Second line").assertIsFocused()
        captureTvScreen("tv-subtitle-sync")

        // On to the buttons under the lines, and out.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Second line").assertIsNotFocused()
        compose.onNodeWithContentDescription("0.1 seconds later").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(-2_900L, vm.timing.value?.delay) }
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Second line").assertDoesNotExist()
        awaitFocus(compose.onNodeWithText("Audio & subs"))
    }

    @Test fun everySubtitleKeepsItsOwnDelay() = withSubtitle("srt", "application/x-subrip", SRT) { subtitle ->
        compose.runOnUiThread { vm.setSubtitleDelay(-3_000) }
        compose.runOnUiThread { vm.subtitlesOff() }
        await("off") { vm.timing.value == null }
        compose.runOnUiThread { vm.selectSubtitle(subtitle) }
        await("its delay is back") { vm.timing.value?.delay == -3_000L && shown() == "Second line" }
        compose.runOnUiThread { assertNull(vm.player.playerError) }
        assertTrue(runBlocking { vm.subtitleLines() }.size == 2)
    }

    private companion object {
        const val SRT = "1\n00:00:01,000 --> 00:00:02,000\nFirst line\n\n2\n00:00:08,000 --> 00:00:09,000\nSecond line\n"
        val ASS = """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 640
            PlayResY: 360
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,Arial,30,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,20,20,20,1
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,First line
            Dialogue: 0,0:00:08.00,0:00:09.00,Default,,0,0,0,,{\an2}Second line
        """.trimIndent()
    }
}
