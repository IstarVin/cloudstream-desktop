package com.istarvin.cloudstream.data

import desktop.device.DownloadRest
import desktop.device.DownloadWork
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadKeeperTest {
    private val one = DownloadWork(running = 1, waiting = 0, title = "Dune", done = 512L shl 20, total = 2L shl 30, why = null, wifiOnly = true, fraction = .25f)
    private val episode = one.copy(title = "Harbor Lights", episodes = "S2 E4", eta = 125, waiting = 4, finished = 3, fraction = .4f)
    private val waiting = DownloadWork(0, 1, null, 0, 0, null, true)

    private fun words(title: String, side: String?, text: String?, chip: String? = null) = DownloadWords(title, side, text, chip)

    @Test fun theNotificationSaysWhatIsGoingOn() {
        assertEquals(words("Dune", null, "512 MB of 2.0 GB", "25%"), one.words())
        assertEquals(words("Dune", "3 min left", "512 MB of 2.0 GB · 7.5 MB/s", "25%"), one.copy(speed = 15L shl 19, eta = 200).words())
        assertEquals("under a minute left", one.copy(eta = 59).words().side)
        // Its size isn't known, or nothing yet.
        assertEquals(words("Dune", null, "512 MB"), one.copy(total = 0, fraction = null).words())
        assertEquals("Starting…", one.copy(done = 0, total = 0, fraction = null).words().text)
        // One that isn't to be named.
        assertEquals("Downloading a video", one.copy(title = null).words().title)
        assertEquals("Downloading 3 videos", one.copy(running = 3, title = null).words().title)
    }

    @Test fun theNotificationCountsTheEpisodes() {
        assertEquals(words("Harbor Lights", "4 of 8", "S2 E4 · 2 min left", "4 of 8"), episode.words())
        assertEquals("S2 E4 · 512 MB of 2.0 GB", episode.copy(eta = null).words().text)
        // Too long for the status bar.
        assertEquals("10/24", episode.copy(finished = 9, waiting = 14).words().chip)
        assertEquals(words("Harbor Lights", "3 of 8 done", "S2 E4, E5, E6 · 2 min left", "40%"), episode.copy(running = 3, waiting = 2, episodes = "S2 E4, E5, E6").words())
        assertEquals(words("Downloading 2 videos", "0 of 3 done", "512 MB of 2.0 GB", "25%"), one.copy(running = 2, waiting = 1, title = null).words())
    }

    @Test fun theNotificationSaysWhyNothingGoesOn() {
        assertEquals(words("1 download is waiting", null, "It starts again on Wi-Fi"), waiting.copy(why = "No Wi-Fi").words())
        assertEquals(words("2 downloads are waiting", null, "They start again when you're online"), waiting.copy(waiting = 2, why = "No network").words())
        assertEquals("Not enough disk space", waiting.copy(why = "Not enough disk space").words().text)
        assertEquals(words("2 downloads are waiting", null, null), waiting.copy(waiting = 2).words())
        assertEquals(words("Moving a video to your folder", null, null), waiting.copy(waiting = 0, moving = 1).words())
        assertEquals(words("Moving 2 videos to your folder", null, "1 waiting"), waiting.copy(moving = 2).words())
        assertEquals("Dune", one.copy(moving = 1).words().title)
    }

    @Test fun theNotificationSaysWhatIsPausedOrOver() {
        val paused = DownloadRest.Paused(listOf(1), "Dune", null, null, 512L shl 20, 2L shl 30, 0, .25f)
        assertEquals(words("Dune", "Paused", "512 MB of 2.0 GB"), paused.words())
        assertEquals("A video", paused.copy(title = null).words().title)
        assertEquals(words("Harbor Lights", "Paused", "5 episodes left"), paused.copy(ids = listOf(4, 5, 6, 7, 8), title = "Harbor Lights", episodes = "S2 E4, E5", finished = 3).words())
        assertEquals(words("2 videos", "Paused", "512 MB of 2.0 GB"), paused.copy(ids = listOf(1, 2), title = null).words())

        val ended = DownloadRest.Ended("Dune", null, null, finished = 1, failed = 0, bytes = 2L shl 30, error = null, first = null, ids = setOf(1))
        assertEquals(words("Dune is ready", null, "2.0 GB"), ended.words())
        assertEquals("A video is ready", ended.copy(title = null).words().title)
        assertEquals(words("Harbor Lights is ready", null, "7 episodes · 2.0 GB · 1 failed"), ended.copy(title = "Harbor Lights", episodes = "S2 E1, E2", finished = 7, failed = 1).words())
        assertEquals(words("3 videos are ready", null, "2.0 GB"), ended.copy(title = null, finished = 3).words())
        assertEquals(words("Couldn't download Dune", null, "No sources"), ended.copy(finished = 0, failed = 1, error = "No sources").words())
        assertEquals(words("Couldn't download 2 videos", null, "2 failed"), ended.copy(title = null, finished = 0, failed = 2).words())
    }

    @Test fun theJobEndsOnlyWhenDownloadsKeepWaiting() = runBlocking {
        val work = MutableStateFlow<DownloadWork?>(one)
        val resting = DownloadWork(0, 1, null, 0, 0, "The site doesn't answer", true, resting = true)
        val rest = async { work.awaitRest(forMs = 400) }
        work.value = resting
        delay(150)
        // Its next try came before that.
        work.value = one
        delay(600)
        assertFalse(rest.isCompleted)
        work.value = resting.copy(resting = false)
        delay(600)
        assertFalse("one without Wi-Fi goes on as soon as there is some", rest.isCompleted)
        work.value = resting
        withTimeout(5_000) { rest.await() }
    }
}
