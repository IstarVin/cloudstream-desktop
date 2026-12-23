package desktop

import desktop.config.Settings
import desktop.db.Database
import desktop.download.Aria2Progress
import desktop.download.DownloadNames
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.download.ToolProgress
import desktop.download.YtDlpProgress
import desktop.download.aria2Failure
import desktop.player.SourceProfile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pieces of desktop.download that don't run anything: progress parsing, file naming, settings. */
class DownloadPartsTest {
    // Captured from aria2c 1.37.0 writing to a pipe with --summary-interval=1.
    private val aria2Output = """
         *** Download Progress Summary as of Mon Dec  7 12:55:22 2026 ***
        ===============================================================================
        [#c63927 288KiB/2.8MiB(9%) CN:1 DL:150KiB ETA:17s]
        FILE: /tmp/out5/big.bin
        -------------------------------------------------------------------------------
        [#c63927 1.2GiB/3.5GiB(34%) CN:4 DL:5.2MiB ETA:1h2m3s]
        [#c63927 0B/0B CN:1 DL:0B]
    """.trimIndent().lines()

    @Test
    fun parsesAria2Readout() {
        val parsed = aria2Output.mapNotNull(Aria2Progress::parse)
        assertEquals(3, parsed.size)
        assertEquals(ToolProgress(288L * 1024, 2_936_013, 150L * 1024, 17), parsed[0])
        assertEquals(3600L + 120 + 3, parsed[1].eta)
        assertEquals(ToolProgress(0, 0, 0, null), parsed[2])
        assertNull(Aria2Progress.parse("FILE: /tmp/x"))
    }

    @Test
    fun parsesYtDlpProgressTemplate() {
        // Captured from yt-dlp 2026.11.23 downloading HLS with --progress-template "download:CSDL %(progress)j".
        val line = """CSDL {"status": "downloading", "downloaded_bytes": 15360, "fragment_index": 0, "fragment_count": 2, "filename": "/tmp/x.mp4", "tmpfilename": "/tmp/x.mp4.part", "elapsed": 0.0045, "total_bytes_estimate": 355744.0, "speed": 2048.5, "eta": null, "_percent_str": "  4.3%"}"""
        assertEquals(ToolProgress(15360, 355744, 2049, null), YtDlpProgress.parse(line))
        assertNull(YtDlpProgress.parse("""CSDL {"status": "finished", "downloaded_bytes": 1}"""))
        assertNull(YtDlpProgress.parse("/tmp/x.mkv"))
    }

    @Test
    fun namesFilesTheWayCloudstreamDoes() {
        assertEquals("TVSeries/Some Show", DownloadNames.folder("TvSeries", "Some Show"))
        assertEquals("Anime/A B", DownloadNames.folder("Anime", "A/B"))
        assertEquals("Movies", DownloadNames.folder("Movie", "Film"))
        assertEquals("Others", DownloadNames.folder(null, "Film"))
        assertEquals("NSFW/Some Title", DownloadNames.folder("NSFW", "Some Title", episode = true))
        assertEquals("NSFW", DownloadNames.folder("NSFW", "Some Title"))
        assertEquals("Season 1 Episode 2 - Pilot", DownloadNames.baseName("Show", "Pilot", 1, 2))
        assertEquals("Episode 3", DownloadNames.baseName("Show", null, null, 3))
        assertEquals("Season 2 Episode 3", DownloadNames.baseName("Show", " ", 2, 3))
        assertEquals("Film", DownloadNames.baseName("Film", null, null, null))
    }

    @Test
    fun sanitizesNamesFromPlugins() {
        assertEquals("a b c", DownloadNames.sanitize("a/b\\c"))
        assertEquals(".. passwd", DownloadNames.sanitize("../../passwd"))
        assertEquals("Untitled", DownloadNames.sanitize(".."))
        assertEquals("100% real", DownloadNames.sanitize("100% real"))
        assertTrue(DownloadNames.sanitize("x".repeat(500)).length <= 120)
        val root = createTempDirectory().toFile()
        assertFailsWith<IllegalArgumentException> { DownloadNames.resolveInside(root, "../escape") }
        assertTrue(DownloadNames.isInside(root, DownloadNames.resolveInside(root, "Movies")))
    }

    @Test
    fun findsPartialAndOwnFiles() {
        val dir = createTempDirectory().toFile()
        listOf("Episode 1.mkv", "Episode 1.en.vtt", "Episode 1.mp4.part", "Episode 1.mp4.ytdl", "Episode 1.mp4.aria2",
            "Episode 1.mp4.part-Frag3", "Episode 10.mkv").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Episode 1.mp4.part", "Episode 1.mp4.ytdl", "Episode 1.mp4.aria2", "Episode 1.mp4.part-Frag3"),
            DownloadNames.partialFiles(dir, "Episode 1").map { it.name }.toSet())
        assertEquals(6, DownloadNames.allFiles(dir, "Episode 1").size)
    }

    @Test
    fun ytDlpRemuxTempFileCountsAsPartial() {
        val dir = createTempDirectory().toFile()
        listOf("Ep.mkv", "Ep.temp.mkv", "Ep.f137.mp4", "Ep.en.srt").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Ep.temp.mkv", "Ep.f137.mp4"), DownloadNames.partialFiles(dir, "Ep").map { it.name }.toSet())
        assertEquals(4, DownloadNames.allFiles(dir, "Ep").size)
    }

    @Test
    fun aria2FailuresNameTheCauseWithoutLeakingUrls() {
        val leak = listOf("12/07 [ERROR] CUID#7 - Download aborted. URI=http://user:pw@proxy.example:8080/x?token=s3cret errorCode=1 https://cdn.example/v.mp4?sig=abc")
        assertEquals("Not enough disk space", aria2Failure(9, leak))
        assertEquals("The file wasn't found on the server", aria2Failure(3, leak))
        assertEquals("Name lookup failed (DNS)", aria2Failure(19, leak))
        assertEquals("The server sent a bad HTTP response", aria2Failure(22, leak))
        assertTrue(aria2Failure(24, leak).contains("authorization failed"))
        val other = aria2Failure(1, leak)
        assertTrue("s3cret" !in other && "sig=abc" !in other && "pw@" !in other && "[url]" in other, other)
        assertEquals("aria2c exited with 7", aria2Failure(7, listOf("nothing useful")))
    }

    @Test
    fun aria2cLeftoversCountAsPartial() {
        val dir = createTempDirectory().toFile()
        listOf("Ep.mp4", "Ep.mp4.aria2", "Ep.en.srt").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Ep.mp4", "Ep.mp4.aria2"), DownloadNames.partialFiles(dir, "Ep").map { it.name }.toSet())
    }

    @Test
    fun renamesToTheRealContainer() {
        val dir = createTempDirectory().toFile()
        val mkv = File(dir, "a.mp4").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(40)) }
        assertEquals("a.mkv", desktop.download.withRealExtension(mkv).name)
        val mp4 = File(dir, "b.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray() + ByteArray(40)) }
        assertEquals("b.mp4", desktop.download.withRealExtension(mp4).name)
        val unknown = File(dir, "c.mp4").apply { writeText("hello") }
        assertEquals("c.mp4", desktop.download.withRealExtension(unknown).name)
    }

    @Test
    fun validatesDownloadSettings() {
        val settings = Settings(Database(File(createTempDirectory().toFile(), "s.db")),
            mapOf(Settings.DOWNLOAD_CONCURRENT to 3L, Settings.DOWNLOAD_CONNECTIONS to 4L, Settings.DOWNLOAD_SUBTITLES to true))
        assertEquals(1, settings.downloadSourceProfile().id)
        settings.update(JsonObject(mapOf(Settings.DOWNLOAD_SOURCE_PROFILE to JsonPrimitive(3))))
        assertEquals(3, settings.downloadSourceProfile().id)
        assertEquals(1, settings.activeSourceProfile().id)
        assertEquals(JsonPrimitive(3), settings.all()[Settings.DOWNLOAD_SOURCE_PROFILE])
        assertFailsWith<IllegalArgumentException> {
            settings.update(JsonObject(mapOf(Settings.DOWNLOAD_SOURCE_PROFILE to JsonPrimitive(SourceProfile.COUNT + 1))))
        }
        assertFailsWith<IllegalArgumentException> { settings.update(JsonObject(mapOf(Settings.DOWNLOAD_CONCURRENT to JsonPrimitive(0)))) }
        assertFailsWith<IllegalArgumentException> { settings.update(JsonObject(mapOf(Settings.DOWNLOAD_CONNECTIONS to JsonPrimitive(64)))) }
        settings.update(JsonObject(mapOf(Settings.DOWNLOAD_CONCURRENT to JsonPrimitive(5))))
        assertEquals(5, settings.long(Settings.DOWNLOAD_CONCURRENT))
    }

    @Test
    fun truncatesNamesByUtf8BytesWithoutSplittingACodePoint() {
        // 2-byte, 3-byte and 4-byte (surrogate pair) characters, each far over 120 bytes.
        for (unit in listOf("é", "日", "😀", "a😀")) {
            val name = DownloadNames.sanitize(unit.repeat(200))
            val bytes = name.toByteArray(Charsets.UTF_8)
            assertTrue(bytes.size <= 120, "$unit: ${bytes.size} bytes")
            assertTrue(bytes.size > 120 - 4, "$unit: cut too short (${bytes.size} bytes)")
            assertEquals(name, String(bytes, Charsets.UTF_8), "$unit: split a code point")
            assertTrue(name.none { it == '\uFFFD' || it == '?' })
        }
        assertEquals(60, DownloadNames.sanitize("é".repeat(100)).length)
        assertEquals(30, DownloadNames.sanitize("😀".repeat(100)).codePointCount(0, DownloadNames.sanitize("😀".repeat(100)).length))
        assertEquals("abc", DownloadNames.truncateBytes("abcdef", 3))
    }

    @Test
    fun ownFilesDoNotIncludeOtherTitlesThatStartWithTheName() {
        val dir = createTempDirectory().toFile()
        val own = listOf("Dune.mkv", "Dune.English.srt", "Dune.English_2.vtt", "Dune.mkv.part", "Dune.mp4.aria2", "Dune.f137.mp4", "Dune.f140.m4a.ytdl",
            "Dune.mp4.part-Frag3")
        val others = listOf("Dune.Part.Two.mkv", "Dune.Part.Two.mkv.part", "Dune.Part.Two.en.srt", "Dune.2021.mkv", "Dune 2.mkv", "Dune [7].mkv",
            "Dune.txt", "Dune.mkv.bak")
        (own + others).forEach { File(dir, it).writeText("x") }
        assertEquals(own.toSet(), DownloadNames.allFiles(dir, "Dune").map { it.name }.toSet())
        assertEquals(setOf("Dune.mkv.part", "Dune.mp4.aria2", "Dune.f137.mp4", "Dune.f140.m4a.ytdl", "Dune.mp4.part-Frag3"),
            DownloadNames.partialFiles(dir, "Dune").map { it.name }.toSet())
        // The other title and the id-suffixed copy each find only their own.
        assertEquals(setOf("Dune.Part.Two.mkv", "Dune.Part.Two.mkv.part", "Dune.Part.Two.en.srt"),
            DownloadNames.allFiles(dir, "Dune.Part.Two").map { it.name }.toSet())
        assertEquals(setOf("Dune [7].mkv"), DownloadNames.allFiles(dir, DownloadNames.withId("Dune", 7)).map { it.name }.toSet())
    }

    @Test
    fun storeUpdatesLeaveOtherColumnsAndStaleStatesAlone() {
        val store = DownloadStore(Database(File(createTempDirectory().toFile(), "d.db")))
        val a = store.insert(DownloadRow(provider = "P", url = "u", data = "a", title = "T"))
        val b = store.insert(DownloadRow(provider = "P", url = "u", data = "b", title = "T"))
        store.reorder(listOf(b.id))
        // `a` still says position 0 (stale); a column-specific change must not undo the reorder.
        assertEquals(0, a.position)
        assertEquals(1, store.modify(a.id) { it.copy(status = DownloadRow.DOWNLOADING) }!!.position)
        assertEquals(1, store.get(a.id)!!.position)
        // Progress is recorded only while downloading.
        assertTrue(store.updateProgress(a.id, 7, 70))
        assertEquals(7, store.get(a.id)!!.bytesDone)
        store.modify(a.id) { it.copy(status = DownloadRow.PAUSED) }
        assertFalse(store.updateProgress(a.id, 99, 100))
        assertEquals(DownloadRow.PAUSED, store.get(a.id)!!.status)
        assertEquals(7, store.get(a.id)!!.bytesDone)
        assertNull(store.modify(12345) { it })
    }

    @Test
    fun onlyACompleteVideoOfThatNameCountsAsFinished() {
        val dir = createTempDirectory().toFile()
        listOf("Kept.mkv", "Half.mp4", "Half.mp4.aria2", "Part.mp4.part", "Part.f137.mp4", "Subs.English.srt", "Longer.Name.mkv").forEach { File(dir, it).writeText("x") }
        for (base in listOf("Kept", "kept")) assertEquals(listOf(File(dir, "Kept.mkv")), DownloadNames.finishedVideos(dir, base))
        for (base in listOf("Half", "Part", "Subs", "Longer", "Missing")) assertEquals(emptyList(), DownloadNames.finishedVideos(dir, base), base)
        assertEquals(emptyList(), DownloadNames.finishedVideos(File(dir, "nowhere"), "Kept"))
    }

    @Test
    fun reorderPutsTheGivenRowsFirstAndSkipsUnknownOnes() {
        val store = DownloadStore(Database(File(createTempDirectory().toFile(), "d.db")))
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { store.insert(DownloadRow(provider = "P", url = "u", data = it, title = "T")).id }
        store.reorder(listOf(d, 999, b, d))
        assertEquals(listOf(d, b, a, c), store.all().map { it.id })
        assertEquals(listOf(0, 1, 2, 3), store.all().map { it.position })
    }
}
