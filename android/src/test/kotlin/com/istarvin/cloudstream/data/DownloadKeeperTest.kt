package com.istarvin.cloudstream.data

import desktop.device.DownloadWork
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadKeeperTest {
    private val one = DownloadWork(running = 1, waiting = 0, title = "Dune", done = 512L shl 20, total = 2L shl 30, why = null, wifiOnly = true)

    @Test fun theNotificationSaysWhatIsGoingOn() {
        assertEquals("Downloading Dune" to "512 MB of 2.0 GB", one.words())
        assertEquals("Downloading Dune" to "512 MB · 2 waiting", one.copy(total = 0, waiting = 2).words())
        // One that isn't to be named.
        assertEquals("Downloading a video", one.copy(title = null).words().first)
        assertEquals("Downloading 3 videos", one.copy(running = 3, title = null).words().first)
        assertEquals("1 download is waiting" to "No Wi-Fi", DownloadWork(0, 1, null, 0, 0, "No Wi-Fi", true).words())
        assertEquals("2 downloads are waiting" to "", DownloadWork(0, 2, null, 0, 0, null, true).words())
        assertEquals("Moving a video to your folder" to "", DownloadWork(0, 0, null, 0, 0, null, true, moving = 1).words())
        assertEquals("Moving 2 videos to your folder" to "1 waiting", DownloadWork(0, 1, null, 0, 0, "No Wi-Fi", true, moving = 2).words())
        assertEquals("Downloading Dune", one.copy(moving = 1).words().first)
    }
}
