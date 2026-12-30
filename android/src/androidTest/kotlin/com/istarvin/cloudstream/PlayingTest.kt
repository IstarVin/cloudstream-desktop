package com.istarvin.cloudstream

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.player.Engine
import desktop.device.OnDeviceServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The downloads of the app's own server make way for a video, which they only know of when the player says so. */
class PlayingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!condition()) {
            assertTrue(what, System.nanoTime() < end)
            Thread.sleep(20)
        }
    }

    @Test fun thePlayerSaysWhetherItPlays() {
        val context = instrumentation.targetContext
        val video = File(context.cacheDir, "playing.mp4")
        instrumentation.context.assets.open("subtitle-background.mp4").use { input -> video.outputStream().use(input::copyTo) }
        lateinit var engine: Engine
        try {
            instrumentation.runOnMainSync { engine = Engine(context, OkHttpClient()) }
            assertFalse("nothing is open", OnDeviceServer.isPlaying)
            instrumentation.runOnMainSync {
                engine.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                engine.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(video)))
                engine.player.prepare()
                engine.player.play()
            }
            until("playing") { OnDeviceServer.isPlaying }
            instrumentation.runOnMainSync { engine.player.pause() }
            until("paused") { !OnDeviceServer.isPlaying }
            instrumentation.runOnMainSync { engine.player.play() }
            until("playing again") { OnDeviceServer.isPlaying }
            instrumentation.runOnMainSync { engine.release() }
            assertFalse("closed", OnDeviceServer.isPlaying)
        } finally {
            video.delete()
        }
    }
}
