package desktop

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import desktop.api.DownloadChanges
import desktop.api.DownloadDto
import desktop.api.downloadChanges
import desktop.auth.Auth
import desktop.auth.StreamTickets
import desktop.config.Settings
import desktop.db.Database
import desktop.download.Aria2Progress
import desktop.download.DownloadNames
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.download.ToolProgress
import desktop.download.YtDlpProgress
import desktop.download.Aria2Control
import desktop.download.aria2Done
import desktop.download.aria2Failure
import desktop.download.candidate
import desktop.download.resumable
import desktop.download.ytDlpFailure
import desktop.links.ResolvedLink
import desktop.links.StreamProxy
import desktop.player.SourceProfile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.DataOutputStream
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
    fun aria2ControlFilesTellHowMuchThereIs() {
        val control = File(createTempDirectory().toFile(), "x.aria2")
        /** A control file of a 2.5 MB file in pieces of 1 MiB, with these [bits] set for the ones it has. */
        fun write(bits: Int) = DataOutputStream(control.outputStream()).use { o ->
            o.writeShort(1); o.writeInt(0); o.writeInt(0)
            o.writeInt(1 shl 20); o.writeLong(2_500_000); o.writeLong(0)
            o.writeInt(1); o.writeByte(bits); o.writeInt(0)
        }
        write(0b01000000)
        assertEquals(1L shl 20, aria2Done(control))
        write(0b11100000)
        assertEquals(2_500_000, aria2Done(control), "the last piece is shorter")
        // Only a host that sends parts of a file leaves one with a gap.
        for ((bits, gap) in listOf(0b11000000 to false, 0b11100000 to false, 0 to false, 0b01000000 to true, 0b10100000 to true)) {
            write(bits)
            assertEquals(gap, Aria2Control.read(control)!!.scattered, bits.toString(2))
        }
        assertEquals(2_500_000, Aria2Control.read(control)!!.total)
        control.writeText("")
        assertEquals(0, aria2Done(control))
        assertNull(Aria2Control.read(control))
    }

    @Test
    fun parsesYtDlpProgressTemplate() {
        // Captured from yt-dlp 2026.11.23 downloading HLS with --progress-template "download:CSDL %(progress)j".
        val line = """CSDL {"status": "downloading", "downloaded_bytes": 15360, "fragment_index": 0, "fragment_count": 2, "filename": "/tmp/x.mp4", "tmpfilename": "/tmp/x.mp4.part", "elapsed": 0.0045, "total_bytes_estimate": 355744.0, "speed": 2048.5, "eta": null, "_percent_str": "  4.3%"}"""
        assertEquals(ToolProgress(15360, 355744, 2049, null), YtDlpProgress.parse(line))
        assertNull(YtDlpProgress.parse("""CSDL {"status": "finished", "downloaded_bytes": 1}"""))
        assertNull(YtDlpProgress.parse("/tmp/x.mkv"))
        // A run that goes on with 36 fragments (23.9 MB) of a 200 MB stream counts only what it fetches itself.
        fun after(line: String) = YtDlpProgress.report(line)!!.with(36, 23_909_464)
        assertEquals(ToolProgress(23_909_464, 199_245_533, 0, null),
            after("""CSDL {"status": "downloading", "downloaded_bytes": 0, "fragment_index": 1, "fragment_count": 300, "total_bytes_estimate": 207270000.0, "speed": null}"""),
            "still passing over them, so all there is to go by is their size")
        assertEquals(ToolProgress(28_938_584, 207_545_299, 2_926_761, 61),
            after("""CSDL {"status": "downloading", "downloaded_bytes": 5029120, "fragment_index": 42, "fragment_count": 300, "total_bytes_estimate": 40735085.6, "speed": 2926761.0, "eta": 8.78}"""))
        // One of them is fetched once more, to see whether it is still the same. The bar waits until something new arrives.
        fun fetched(bytes: Long) = YtDlpProgress.report("""CSDL {"status": "downloading", "downloaded_bytes": $bytes, "fragment_index": 37, "fragment_count": 300, "total_bytes_estimate": 40735085.6}""")!!
            .with(36, 23_909_464, again = 700_000).done
        assertEquals(listOf(23_909_464L, 23_909_464L, 24_209_464L), listOf(300_000L, 700_000L, 1_000_000L).map(::fetched))
        // With picture and sound apart there is one of each per stream, so a report says which it is about.
        val r = YtDlpProgress.report("""CSDL {"status": "finished", "downloaded_bytes": 900, "total_bytes": 900, "filename": "ab.f1580.mp4", "fragment_index": 10, "fragment_count": 10}""")!!
        assertEquals(listOf(true, "ab.f1580.mp4", 10, 900L), listOf(r.finished, r.file, r.fragments, r.progress.done))
        // One that was already complete only has its size.
        assertEquals(900, YtDlpProgress.report("""CSDL {"status": "finished", "total_bytes": 900, "filename": "ab.f1580.mp4"}""")!!.progress.done)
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
        assertEquals(listOf("en" to File(dir, "Episode 1.en.vtt")), DownloadNames.subtitles(dir, "Episode 1"))
    }

    @Test
    fun ytDlpRemuxTempFileCountsAsPartial() {
        val dir = createTempDirectory().toFile()
        listOf("Ep.mkv", "Ep.temp.mkv", "Ep.f137.mp4", "Ep.en.srt").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Ep.temp.mkv", "Ep.f137.mp4"), DownloadNames.partialFiles(dir, "Ep").map { it.name }.toSet())
    }

    @Test
    fun aria2FailuresNameTheCauseWithoutLeakingUrls() {
        val leak = listOf("12/07 [ERROR] CUID#7 - Download aborted. URI=http://user:pw@proxy.example:8080/x?token=s3cret errorCode=1 https://cdn.example/v.mp4?sig=abc")
        assertEquals("Not enough disk space", aria2Failure(9, leak))
        assertEquals("The host doesn't have the file", aria2Failure(3, leak))
        assertEquals("Name lookup failed (DNS)", aria2Failure(19, leak))
        assertEquals("The host sent a bad HTTP response", aria2Failure(22, leak))
        assertTrue(aria2Failure(24, leak).contains("authorization failed"))
        val other = aria2Failure(1, leak)
        assertTrue("s3cret" !in other && "sig=abc" !in other && "pw@" !in other && "[url]" in other, other)
        assertEquals("aria2c exited with 7", aria2Failure(7, listOf("nothing useful")))
        // Captured from aria2c 1.37.0. By "the server" it means the host.
        assertEquals("The host cut off the connection", aria2Failure(1, listOf("12/25 02:07:55 [ERROR] CUID#7 - Download aborted. URI=http://127.0.0.1:38471/f.mp4",
            "Exception: [DownloadCommand.cc:234] errorCode=1 Got EOF from the server.")))
        assertEquals("The host sent a bad HTTP response (503)", aria2Failure(22, listOf("errorCode=22 The response status is not successful. status=503")))
    }

    @Test
    fun ytDlpFailuresNameTheCauseWithoutLeakingUrls() {
        // Captured from yt-dlp 2026.12.12: a segment that stays missing, then a dead address.
        assertEquals("HTTP Error 404: Not Found", ytDlpFailure(1, listOf(
            "[download] Got error: HTTP Error 404: Not Found. Retrying fragment 6 (1/1)...",
            "[download] Got error: HTTP Error 404: Not Found. Giving up after 1 retries",
            "ERROR: fragment 6 not found, unable to continue")))
        val dead = ytDlpFailure(1, listOf("ERROR: [generic] Unable to download webpage: <urlopen error [Errno 111] Connection refused> (caused by TransportError('http://127.0.0.1:6969/proxy/s3cret'))"))
        assertEquals("<urlopen error [Errno 111] Connection refused>", dead)
        assertEquals("HTTP Error 404: Not Found", ytDlpFailure(1, listOf("ERROR: [generic] index: Unable to download webpage: HTTP Error 404: Not Found (caused by <HTTPError 404: Not Found>)")))
        assertEquals("HTTP Error 410: Gone", ytDlpFailure(1, listOf("ERROR: unable to download video data: HTTP Error 410: Gone")))
        // The host's trouble, and called the same for files and for streams.
        assertEquals("The host sent a bad HTTP response (502)", ytDlpFailure(1, listOf("ERROR: [generic] index: Unable to download webpage: HTTP Error 502: Bad Gateway")))
        // What it calls a connection that breaks off, or says nothing any more. Behind the server's proxy the address is the server's own.
        for (cut in listOf("8696 bytes read, 892 more expected", "1426 bytes read"))
            assertEquals("The host cut off the connection", ytDlpFailure(1, listOf("[download] Got error: $cut. Giving up after 1 retries")))
        assertEquals("The host stopped answering", ytDlpFailure(1, listOf(
            "[download] Got error: HTTPConnectionPool(host='127.0.0.1', port=6969): Read timed out. (read timeout=30.0). Giving up after 1 retries")))
        assertEquals("Requested format is not available. Use --list-formats for a list of available formats",
            ytDlpFailure(1, listOf("ERROR: [generic] index: Requested format is not available. Use --list-formats for a list of available formats")))
        assertTrue("s3cret" !in ytDlpFailure(1, listOf("ERROR: Unsupported URL: http://127.0.0.1:6969/proxy/s3cret")))
        assertEquals("yt-dlp exited with 2", ytDlpFailure(2, emptyList()))
    }

    @Test
    fun aria2cLeftoversCountAsPartial() {
        val dir = createTempDirectory().toFile()
        listOf("Ep.mp4", "Ep.mp4.aria2", "Ep.en.srt").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Ep.mp4", "Ep.mp4.aria2"), DownloadNames.partialFiles(dir, "Ep").map { it.name }.toSet())
    }

    @Test
    fun aVideoFinishedWithoutTheServerCountsOnlyWhenThereIsAFilmInIt() {
        val dir = createTempDirectory().toFile()
        val video = File(dir, "ab12.mkv").apply { writeBytes(ByteArray(600_000)) }
        fun worth(joined: Long): Long {
            File(dir, "ab12.cut").writeText("format\tv 720 100\nab12.mp4\t12\njoined ab12.mp4\t$joined\n")
            return resumable(dir, "ab12")
        }
        assertEquals(video.length(), worth(5_000_000))
        // ffmpeg keeps next to nothing of a stream that is made of pictures.
        assertEquals(0, worth(6_500_000))
    }

    @Test
    fun theToolsGetNoSecretOfTheServers() = runBlocking {
        val api = object : MainAPI() { override var name = "Prov" }
        suspend fun prepared(url: String, type: ExtractorLinkType) = newExtractorLink("S", "S", url, type) { headers = mapOf("Cookie" to "theirs") }
            .let { candidate(api, ResolvedLink("id", "Prov", it, null, 0), StreamProxy(), 6969) }.let { it.host to it.prepare() }

        // yt-dlp hands the headers it gets to ffmpeg, on a command line that others on this machine can read.
        val (host, stream) = prepared("https://cdn7.host.co.uk/x/index.m3u8", ExtractorLinkType.M3U8)
        val (path, ticket) = stream.first.removePrefix("http://127.0.0.1:6969").split("?ticket=")
        assertEquals(StreamTickets.of(path), ticket)
        assertTrue(Auth.INTERNAL_TOKEN !in stream.first)
        assertEquals(emptyMap(), stream.second)
        assertEquals("host.co.uk", host, "whichever of its machines answers")
        // A plain file comes straight from its host, which gets to see what the provider said it wants.
        val (url, headers) = prepared("https://cdn7.host.co.uk/x.mp4", ExtractorLinkType.VIDEO).second
        assertEquals("https://cdn7.host.co.uk/x.mp4", url)
        assertEquals("theirs", headers["Cookie"])
        assertTrue(headers.values.none { Auth.INTERNAL_TOKEN in it })
    }

    @Test
    fun renamesToTheRealContainer() {
        val dir = createTempDirectory().toFile()
        val mkv = File(dir, "a.mp4").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(40)) }
        assertEquals("a.whole.mkv", desktop.download.finish(mkv, "a").file.name)
        val mp4 = File(dir, "b.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray() + ByteArray(40)) }
        assertEquals("b.whole.mp4", desktop.download.finish(mp4, "b", otherwise = "avi").file.name)
        val unknown = File(dir, "c.mp4").apply { writeText("hello") }
        assertEquals("c.whole.mp4", desktop.download.finish(unknown, "c").file.name)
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
        fun found(base: String) = (DownloadNames.partialFiles(dir, base) + DownloadNames.subtitles(dir, base).map { it.second }).map { it.name }.toSet()
        val others = listOf("Dune.Part.Two.mkv", "Dune.Part.Two.mkv.part", "Dune.Part.Two.en.srt", "Dune.2021.mkv", "Dune 2.mkv", "Dune [7].mkv",
            "Dune.txt", "Dune.mkv.bak")
        (own + others).forEach { File(dir, it).writeText("x") }
        assertEquals(own.toSet() - "Dune.mkv", found("Dune"))
        assertEquals(setOf("Dune.mkv.part", "Dune.mp4.aria2", "Dune.f137.mp4", "Dune.f140.m4a.ytdl", "Dune.mp4.part-Frag3"),
            DownloadNames.partialFiles(dir, "Dune").map { it.name }.toSet())
        // The other title and the id-suffixed copy each find only their own.
        assertEquals(setOf("Dune.Part.Two.mkv.part", "Dune.Part.Two.en.srt"), found("Dune.Part.Two"))
        assertEquals(emptySet(), found(DownloadNames.withId("Dune", 7)))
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
    fun aNameIsTakenByAnyVideoCalledSo() {
        val dir = createTempDirectory().toFile()
        // "Half" is an unfinished file of an earlier server, which wrote to the video's own name.
        listOf("Kept.mkv", "Half.mp4", "Half.mp4.aria2", "Part.mp4.part", "Part.f137.mp4", "Subs.English.srt", "Longer.Name.mkv").forEach { File(dir, it).writeText("x") }
        for (base in listOf("Kept", "kept", "Half")) assertTrue(DownloadNames.taken(dir, base), base)
        for (base in listOf("Part", "Subs", "Longer", "Missing")) assertFalse(DownloadNames.taken(dir, base), base)
        assertFalse(DownloadNames.taken(File(dir, "nowhere"), "Kept"))
    }

    @Test
    fun theToolsOnlySeePlainNamesOfTheServersOwn() {
        val stem = DownloadNames.stem("Prov\n\$HOME/%(title)s", "VIDEO|A|~x|1080")
        assertTrue(Regex("[0-9a-f]{16}").matches(stem), stem)
        assertEquals(stem, DownloadNames.stem("Prov\n\$HOME/%(title)s", "VIDEO|A|~x|1080"))
        assertTrue(stem != DownloadNames.stem("Prov\n\$HOME/%(title)s", "VIDEO|B|~x|1080"), "another link")
        assertTrue(stem != DownloadNames.stem("Prov\nother", "VIDEO|A|~x|1080"), "another episode")
        assertTrue(DownloadNames.workDir(File("/x"), 7).name.startsWith("."), "hidden from media libraries that watch the folder")
    }

    @Test
    fun changesTurnOneListIntoTheNext() {
        fun row(id: Long, done: Long = 0, position: Int = id.toInt()) =
            DownloadDto(id = id, provider = "P", url = "u", data = "$id", title = "T", mode = "auto", status = "downloading", bytesDone = done, position = position, created = 1, updated = 1)
        val before = listOf(row(1), row(2), row(3), row(4))
        // One got further, one was deleted, one is new, and two changed places.
        val now = listOf(row(2, position = 1), row(1, position = 2), row(3, done = 5), row(5))
        val changes = downloadChanges(before, now)
        assertEquals(listOf(4L), changes.removed)
        assertEquals(setOf(1L, 2L, 3L, 5L), changes.rows.map { it.id }.toSet())
        // What a client does with them.
        val merged = (before.associateBy { it.id } - changes.removed.toSet() + changes.rows.associateBy { it.id }).values.sortedWith(compareBy({ it.position }, { it.id }))
        assertEquals(now, merged)

        val progress = downloadChanges(now, now.map { if (it.id == 3L) it.copy(bytesDone = 9) else it })
        assertEquals(listOf(3L), progress.rows.map { it.id }, "finished and waiting rows aren't sent again every second")
        assertEquals(DownloadChanges(), downloadChanges(now, now))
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
