package desktop

import desktop.db.Database
import desktop.download.Candidate
import desktop.download.DownloadEngine
import desktop.download.DownloadLinks
import desktop.download.DownloadManager
import desktop.download.DownloadNames
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.download.EngineRequest
import desktop.download.FinishedFolder
import desktop.download.FolderNotReady
import desktop.download.Outcome
import desktop.download.PlainFile
import desktop.download.Resolved
import desktop.download.SavedFile
import desktop.download.SubtitleCandidate
import desktop.download.ToolPartials
import desktop.download.ToolProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Finished downloads moving to a folder that isn't reached by paths, as on Android: what is found where, whatever happens on the way. */
class DownloadMoveTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Database(File(createTempDirectory().toFile(), "dl.db"))
    private val store = DownloadStore(db)
    private val root = createTempDirectory().toFile()
    private val card = createTempDirectory().toFile()
    private val there = Folder()

    @AfterTest
    fun stop() = scope.cancel()

    /** A folder at `card:<path>`. */
    private inner class Folder : FinishedFolder {
        @Volatile override var chosen = true
        @Volatile var away = false
        @Volatile var broken = false
        /** Runs in the middle of each copy. */
        @Volatile var midway: () -> Unit = {}
        val copies = AtomicInteger()

        private fun at(location: String) = File(card, location.removePrefix("card:"))
        override fun owns(location: String) = location.startsWith("card:")
        override fun nameOf(location: String) = at(location).name
        override fun find(location: String): SavedFile? = at(location).takeIf { !away && it.isFile }?.let(::PlainFile)
        override fun subtitles(location: String): List<Pair<String, SavedFile>> =
            at(location).let { DownloadNames.subtitles(it.parentFile, it.nameWithoutExtension) }.map { (label, file) -> label to PlainFile(file) }

        override fun copy(id: Long, video: File, subtitles: List<File>, folder: String, base: (names: List<String>) -> String, going: () -> Boolean): String {
            if (away) throw FolderNotReady("away")
            copies.incrementAndGet()
            val dir = File(card, folder).apply { mkdirs() }
            val name = base(dir.list()!!.toList())
            midway()
            if (!going()) throw IOException("stopped")
            if (broken) throw IOException("too large")
            subtitles.forEach { it.copyTo(File(dir, name + it.name.removePrefix(video.nameWithoutExtension))) }
            video.copyTo(File(dir, "$name.${video.extension}"))
            return "card:$folder/$name.${video.extension}"
        }

        override fun delete(location: String, andFolder: Boolean) {
            val video = at(location)
            subtitles(location).forEach { (_, file) -> (file as PlainFile).file.delete() }
            video.delete()
            if (andFolder) video.parentFile.delete()
        }
    }

    private object Links : DownloadLinks {
        override suspend fun ready() {}
        override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean) =
            DownloadRow(provider = provider, url = url, data = data, title = "Show", type = "TvSeries", season = 1, episode = 2)
        override fun pinned(linkId: String) = error("not used")
        override suspend fun resolve(row: DownloadRow, fresh: Boolean) = Resolved(
            listOf(Candidate("A", "A", 1080, "VIDEO", prepare = { "https://cdn.example/a" to emptyMap() })),
            listOf(SubtitleCandidate("English") { "srt" to "hello".toByteArray() }),
        )
    }

    private object Engine : DownloadEngine {
        override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome =
            Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("video") })
    }

    private fun manager() = DownloadManager(scope, store, Links, root, { Engine }, ToolPartials, { 2 }, { 4 }, { true }, elsewhere = there, checkMs = 50, space = { null })
        .also { it.start() }

    private fun DownloadManager.ask(data: String = "ep2", replace: Boolean = false) =
        runBlocking { enqueue("Prov", "https://site.example/show", data, null, showNsfw = false, replace = replace) }

    private fun until(what: String, block: () -> Boolean) = runBlocking {
        try { withTimeout(10_000) { while (!block()) delay(5) } } catch (_: Exception) { error("Never $what; rows ${store.all()}") }
    }

    private fun DownloadManager.settled(id: Long) = until("moved") { store.get(id)?.let { it.status == DownloadRow.DONE && it.leaving == null } == true && moving.value == 0 }
    private fun files(dir: File) = dir.walk().filter { it.isFile }.map { it.relativeTo(dir).path }.sorted().toList()
    private fun read(file: SavedFile?) = assertNotNull(file).read().reader().use { it.readText() }

    @Test
    fun aFinishedDownloadMovesWithItsSubtitles() {
        val m = manager()
        val id = m.ask().id
        m.settled(id)
        assertEquals(listOf("TVSeries/Show/Season 1 Episode 2.English.srt", "TVSeries/Show/Season 1 Episode 2.mp4"), files(card))
        // Nothing stays behind, the title's folder included.
        assertEquals(emptyList(), files(root))
        assertFalse(File(root, "TVSeries/Show").exists())
        val row = store.get(id)!!
        assertEquals("video", read(m.file(id)))
        assertEquals("English" to "hello", m.subtitles(row).single().let { it.first to read(it.second) })
        assertNotNull(m.finished("Prov", "ep2"))
        assertEquals("Season 1 Episode 2.mp4", m.items.value.single().fileName)
        // Asked for again, it is there.
        assertEquals(id, m.ask().id)
        assertEquals(1, there.copies.get())

        runBlocking { m.delete(id, files = true) }
        assertEquals(emptyList(), files(card))
        assertFalse(File(card, "TVSeries/Show").exists())
    }

    @Test
    fun onlyWhatFinishesWithAFolderPickedMovesAndAllOfItIsFoundWhicheverIsPicked() {
        there.chosen = false
        val m = manager()
        val first = m.ask("ep1").id
        m.settled(first)
        there.chosen = true
        m.folderChanged()
        val second = m.ask("ep2").id
        m.settled(second)
        there.chosen = false
        m.folderChanged()
        assertTrue(store.get(first)!!.filePath!!.startsWith(root.path))
        assertTrue(there.owns(store.get(second)!!.filePath!!))
        for (id in listOf(first, second)) assertEquals("video", read(m.file(id)))
        assertEquals(2, m.finishedForTitle("Prov", "https://site.example/show").size)
    }

    @Test
    fun whileTheFolderIsAwayTheFileStaysAndPlaysAndItMovesOnceItIsBack() {
        there.away = true
        val m = manager()
        val id = m.ask().id
        until("found to have to wait") { store.get(id)?.status == DownloadRow.DONE && m.moving.value == 0 }
        assertEquals("video", read(m.file(id)))
        // What a player got before the move still works after it.
        val subtitle = m.subtitles(store.get(id)!!).single().second
        there.away = false
        m.settled(id)
        assertEquals("hello", read(subtitle))
        assertEquals("video", read(m.file(id)))
        // Taken out again, it is missing, not forgotten.
        there.away = true
        assertNull(m.file(id))
        assertEquals(1, store.all().size)
    }

    @Test
    fun goingBackToTheAppsOwnFolderLeavesWhatWaitedThere() {
        there.away = true
        val m = manager()
        val id = m.ask().id
        until("found to have to wait") { store.get(id)?.status == DownloadRow.DONE && m.moving.value == 0 }
        there.chosen = false
        m.folderChanged()
        m.settled(id)
        assertTrue(store.get(id)!!.filePath!!.startsWith(root.path))
        assertEquals("video", read(m.file(id)))
    }

    @Test
    fun aFileThatCannotBeCopiedIsNotTriedForeverUntilAnotherFolderIsPicked() {
        there.broken = true
        val m = manager()
        val id = m.ask().id
        until("tried three times") { there.copies.get() == 3 }
        Thread.sleep(300)
        assertEquals(3, there.copies.get())
        assertEquals("video", read(m.file(id)))
        there.broken = false
        m.folderChanged()
        m.settled(id)
    }

    @Test
    fun deletingItWhileItIsCopiedLeavesNothing() {
        val copying = CountDownLatch(1)
        val go = CountDownLatch(1)
        there.midway = { copying.countDown(); go.await() }
        val m = manager()
        val id = m.ask().id
        copying.await()
        // The copy doesn't hold up the queue.
        assertEquals(1, m.moving.value)
        runBlocking { withTimeout(5_000) { m.delete(id, files = true) } }
        go.countDown()
        until("over") { m.moving.value == 0 }
        val next = m.ask("ep3").id
        m.settled(next)
        assertEquals(emptyList(), files(root))
        assertEquals(2, files(card).size)
    }

    @Test
    fun aProcessThatEndedBeforeItDeletedTheFileDoesSoNextTime() {
        there.chosen = false
        val m = manager()
        val id = m.ask().id
        m.settled(id)
        val old = store.get(id)!!.filePath!!
        File(card, "copy.mp4").writeText("video")
        store.modify(id) { it.copy(filePath = "card:copy.mp4", leaving = old) }
        there.chosen = true
        m.refresh()
        m.settled(id)
        assertEquals(emptyList(), files(root))
        assertEquals(listOf("copy.mp4"), files(card))
        assertEquals(0, there.copies.get())
    }

    @Test
    fun anotherFileOfThatNameInTheFolderIsLeftAlone() {
        File(card, "TVSeries/Show").mkdirs()
        val other = File(card, "TVSeries/Show/Season 1 Episode 2.mkv").apply { writeText("someone's") }
        val m = manager()
        val id = m.ask().id
        m.settled(id)
        assertEquals("Season 1 Episode 2 [$id].mp4", m.items.value.single().fileName)
        runBlocking { m.delete(id, files = true) }
        assertEquals("someone's", other.readText())
        assertEquals(1, files(card).size)
    }
}
