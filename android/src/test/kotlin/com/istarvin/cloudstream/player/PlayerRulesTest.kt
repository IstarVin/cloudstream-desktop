package com.istarvin.cloudstream.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import desktop.api.LinkDto
import desktop.api.SubtitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRulesTest {
    @Test fun `a live title starts at its live edge, any other where it was left or at the beginning`() {
        assertEquals(C.TIME_UNSET, startPosition(null, live = true))
        assertEquals(C.TIME_UNSET, startPosition(90.0, live = true))
        assertEquals(0L, startPosition(null, live = false))
        assertEquals(90_500L, startPosition(90.5, live = false))
        assertEquals(0L, startPosition(0.0, live = false))
    }

    @Test fun `a dropped connection is tried twice on a link that had been playing`() {
        val lost = listOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        lost.forEach {
            assertTrue(retriesConnection(it, played = true, retries = 0))
            assertTrue(retriesConnection(it, played = true, retries = 1))
            assertFalse(retriesConnection(it, played = true, retries = 2))
            assertFalse(retriesConnection(it, played = false, retries = 0))
        }
        assertFalse(retriesConnection(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, played = true, retries = 0))
    }

    @Test fun `a host that let a request run out without a byte is silent, one that refused or broke off isn't`() {
        assertTrue(silentHost(bytesLoaded = 0, durationMs = 10_050))
        assertFalse(silentHost(bytesLoaded = 0, durationMs = 300))
        assertFalse(silentHost(bytesLoaded = 40_000, durationMs = 10_050))
    }

    @Test fun `the video takes a third of the app's memory at most`() {
        val mb = 1L shl 20
        assertEquals(128 * mb, bufferBytes(512 * mb).toLong())
        assertEquals(256 * mb / 3, bufferBytes(256 * mb).toLong())
        assertEquals(64 * mb, bufferBytes(192 * mb).toLong())
        assertEquals(32 * mb, bufferBytes(64 * mb).toLong())
        // Without a limit, or a very large one.
        assertEquals(128 * mb, bufferBytes(Long.MAX_VALUE).toLong())
    }

    @Test fun `a 4K stream has more loaded ahead than what is kept behind takes`() {
        // 25 Mbit/s on a phone that gives an app 256 MB.
        val seconds = bufferBytes(256L shl 20) * 8L / 25_000_000
        assertTrue("$seconds s in all", seconds - BACK_BUFFER_MS / 1000 > BACK_BUFFER_MS / 1000)
    }

    private fun link(id: String, source: String = "A", name: String = "A", quality: Int = 1080, playable: Boolean = true) =
        LinkDto(id, source, name, quality, "${quality}p", "M3U8", drm = false, playable = playable, proxied = false, host = "")

    @Test fun `a source is found again by source, name and quality, not by id`() {
        val old = link("old")
        val fresh = listOf(link("1", source = "B"), link("2", name = "Mirror"), link("3", quality = 720), link("4", playable = false), link("5"))
        assertEquals("5", sameLink(fresh, old)?.id)
        assertNull(sameLink(fresh.dropLast(1), old))
    }

    private fun sub(id: String, lang: String) = SubtitleDto(id, lang, "https://example.invalid/$id.srt")

    @Test fun `chosen subtitles are found again by language, the latest choice first`() {
        val subtitles = listOf(sub("1", "French"), sub("2", "German"), sub("3", "English"))
        assertEquals(listOf("2", "1"), chosenSubtitles(listOf("French", "German"), emptyList(), subtitles).map { it.id })
        // A choice made in the new list counts over the ones carried into it.
        assertEquals(listOf("3", "1"), chosenSubtitles(listOf("French"), listOf("3"), subtitles).map { it.id })
        assertEquals(listOf("1", "3"), chosenSubtitles(listOf("French"), listOf("3", "1"), subtitles).map { it.id })
        assertEquals(emptyList<SubtitleDto>(), chosenSubtitles(listOf("Thai"), listOf("9"), subtitles))
    }

    @Test fun `the screen stays awake only while the video plays or is about to`() {
        assertTrue(keepScreenOn("resolving", countingDown = false, playWhenReady = false, waits = false))
        assertTrue(keepScreenOn("loading", countingDown = false, playWhenReady = false, waits = false))
        assertFalse(keepScreenOn("resolving", countingDown = false, playWhenReady = true, waits = true))
        assertFalse(keepScreenOn("loading", countingDown = false, playWhenReady = true, waits = true))
        assertTrue(keepScreenOn("playing", countingDown = false, playWhenReady = true, waits = false))
        // What already plays goes on while its list of links can't be had.
        assertTrue(keepScreenOn("playing", countingDown = false, playWhenReady = true, waits = true))
        assertFalse(keepScreenOn("playing", countingDown = false, playWhenReady = false, waits = false))
        assertTrue(keepScreenOn("ended", countingDown = true, playWhenReady = true, waits = false))
        assertFalse(keepScreenOn("ended", countingDown = false, playWhenReady = true, waits = false))
        assertFalse(keepScreenOn("error", countingDown = false, playWhenReady = true, waits = false))
    }
}
