package com.istarvin.cloudstream.data

import desktop.api.DownloadDto
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as web/src/lib/downloads.test.ts, so the two clients word a download the same way. */
class DownloadsTest {
    private val mb = 1024L * 1024
    private val base = DownloadDto(
        id = 1, provider = "P", url = "u", data = "d", title = "Show", season = 1, episode = 2, episodeName = "Pilot",
        mode = "auto", status = "downloading", bytesDone = 512 * mb, bytesTotal = 2048 * mb, speed = 5 * mb, eta = 300,
        position = 0, created = 0, updated = 0,
    )

    @Test fun formatsSizes() {
        assertEquals("900 B", formatBytes(900))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("300 MB", formatBytes(300 * mb))
    }

    @Test fun carriesRoundingIntoTheNextUnit() {
        assertEquals("1.0 MB", formatBytes(1048575))
        assertEquals("1.0 KB", formatBytes(1024))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 GB", formatBytes(1024 * mb - 1))
        assertEquals("100 KB", formatBytes(102349))
    }

    @Test fun formatsTimeLeftWithoutCarryingTo60() {
        assertEquals("5s", formatEta(5.0))
        assertEquals("59s", formatEta(59.0))
        assertEquals("1 min", formatEta(60.0))
        assertEquals("2 min", formatEta(90.0))
        assertEquals("1 h", formatEta(3599.0))
        assertEquals("1 h", formatEta(3600.0))
        assertEquals("2 h", formatEta(7199.0))
        assertEquals("1 h 30 min", formatEta(5400.0))
        assertEquals("1 min", formatEta(59.6))
    }

    @Test fun labelsEpisodesAndMovies() {
        assertEquals("S1 E2 · Pilot", base.label())
        assertEquals("E2", base.copy(season = null, episodeName = null).label())
        assertEquals("Show", base.copy(episode = null, episodeName = null).label())
        assertEquals("The Movie", base.copy(episode = null, episodeName = "The Movie").label())
    }

    @Test fun describesProgress() {
        assertEquals("512 MB of 2.0 GB · 5.0 MB/s · 5 min left", base.statusText())
        assertEquals(0.25f, base.fraction())
        assertNull(base.copy(bytesTotal = 0).fraction())
        assertEquals(1f, base.copy(status = "done").fraction())
        assertEquals("Failed: No links", base.copy(status = "failed", error = "No links").statusText())
    }

    @Test fun describesEveryStatus() {
        fun at(status: String, block: DownloadDto.() -> DownloadDto = { this }) = base.copy(status = status).block().statusText()
        assertEquals("Queued", at("pending"))
        assertEquals("Loading links…", at("resolving"))
        assertEquals("512 MB", at("downloading") { copy(bytesTotal = 0, speed = 0, eta = null) })
        assertEquals("512 MB of 2.0 GB · 5.0 MB/s · 2 h left", at("downloading") { copy(eta = 7199) })
        assertEquals("Paused · 512 MB", at("paused"))
        assertEquals("Paused", at("paused") { copy(bytesDone = 0) })
        assertEquals("Downloaded · 512 MB", at("done"))
        assertEquals("Downloaded", at("done") { copy(bytesDone = 0) })
        assertEquals("Failed", at("failed"))
        assertEquals("Stopped", at("stopped"))
    }

    @Test fun onlyEpisodesWithoutADownloadOrWithAStoppedOneNeedQueuing() {
        val list = listOf(
            base.copy(id = 1, data = "a", status = "done"),
            base.copy(id = 2, data = "b", status = "stopped"),
            base.copy(id = 3, data = "c", status = "failed"),
            base.copy(id = 4, provider = "Other", data = "d", status = "pending"),
        )
        assertFalse(list.needsDownload("P", "a"))
        assertTrue(list.needsDownload("P", "b"))
        assertFalse(list.needsDownload("P", "c"))
        assertTrue(list.needsDownload("P", "d"))
        assertTrue(list.needsDownload("P", "new"))
        assertEquals(2L, list.find("P", "b")?.id)
    }

    /** Removes two downloads against a server that answers every request with [status]. */
    private fun removeTwo(status: String): BulkResult = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { socket ->
                    val request = socket.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) {}
                    socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val scope = CoroutineScope(Job())
        try {
            val downloads = Downloads(Api(ServerConfig("http://127.0.0.1:${server.localPort}", "t")), scope)
            runBlocking { downloads.removeMany(listOf(base, base.copy(id = 2)), files = true) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun aDownloadTheServerNoLongerHasCountsAsRemoved() {
        val gone = removeTwo("404 Not Found")
        assertEquals(2, gone.queued)
        assertNull(gone.error)
        val refused = removeTwo("500 Internal Server Error")
        assertEquals(0, refused.queued)
        assertEquals(500, (refused.error as ApiException).code)
    }
}
