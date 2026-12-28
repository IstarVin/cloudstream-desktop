package desktop

import desktop.api.DownloadChanges
import desktop.api.DownloadDto
import desktop.api.downloadChanges
import desktop.config.Settings
import desktop.db.Database
import desktop.download.DownloadNames
import desktop.download.DownloadRow
import desktop.download.DownloadStore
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

/** The pieces of the download queue that don't run anything: file naming, the store, settings, what clients are told. */
class DownloadQueueTest {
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
    fun aria2cLeftoversCountAsPartial() {
        val dir = createTempDirectory().toFile()
        listOf("Ep.mp4", "Ep.mp4.aria2", "Ep.en.srt").forEach { File(dir, it).writeText("x") }
        assertEquals(setOf("Ep.mp4", "Ep.mp4.aria2"), DownloadNames.partialFiles(dir, "Ep").map { it.name }.toSet())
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
            settings.update(JsonObject(mapOf(Settings.DOWNLOAD_SOURCE_PROFILE to JsonPrimitive(SourceProfile.INITIAL_COUNT + 1))))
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
