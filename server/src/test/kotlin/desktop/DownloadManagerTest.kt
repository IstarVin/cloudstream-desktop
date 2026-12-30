package desktop

import desktop.api.DownloadDto
import desktop.db.Database
import desktop.download.Candidate
import desktop.download.DownloadEngine
import desktop.download.DownloadLinks
import desktop.download.DownloadManager
import desktop.download.DownloadRow
import desktop.download.DownloadStore
import desktop.download.EngineRequest
import desktop.download.Outcome
import desktop.download.Resolved
import desktop.download.SubtitleCandidate
import desktop.download.ToolPartials
import desktop.download.ToolProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadManagerTest {
    private val scopes = CopyOnWriteArrayList<CoroutineScope>()
    private val dbFile = File(createTempDirectory().toFile(), "dl.db")
    private val root = createTempDirectory().toFile()

    @AfterTest
    fun stop() = scopes.forEach { it.cancel() }

    private inner class FakeLinks(var candidates: List<Candidate>) : DownloadLinks {
        var ready = CompletableDeferred<Unit>().apply { complete(Unit) }
        override var resolveWaitMs = 0L
        @Volatile var resolveDelayMs = 0L
        var subtitles: List<SubtitleCandidate> = emptyList()
        @Volatile var title = "Show"
        @Volatile var dub: String? = null
        @Volatile var episodeFor: (String) -> Int = { 2 }
        var resolves = 0
        @Volatile var hangResolve = false
        /** What each [resolve] was asked: whether to load the links again. */
        val fresh = CopyOnWriteArrayList<Boolean>()
        @Volatile var unreachable = false
        override suspend fun ready() = ready.await()
        override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean) =
            DownloadRow(provider = provider, url = url, data = data, title = title, type = "TvSeries", season = 1, episode = episodeFor(data), episodeName = "Pilot", dub = dub)
        override fun pinned(linkId: String) = Triple(linkId, linkId, 1080)
        override suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved {
            resolves++
            this.fresh += fresh
            if (hangResolve) awaitCancellation()
            if (resolveDelayMs > 0) kotlinx.coroutines.delay(resolveDelayMs)
            return if (unreachable) Resolved(emptyList(), error = "Prov's site can't be reached", unreachable = true) else Resolved(candidates, subtitles)
        }
    }

    private fun link(source: String, quality: Int = 1080, type: String = "VIDEO") =
        Candidate(source, source, quality, type, prepare = { "https://cdn.example/$source" to mapOf("Referer" to "https://site.example/") })

    /** Plays [script] per link source, one outcome per attempt; writes a partial file first, the video on success. */
    private class ScriptedEngine(private val script: Map<String, List<String>>) : DownloadEngine {
        val attempts = CopyOnWriteArrayList<String>()
        val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val release = CompletableDeferred<Unit>()
        override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
            val source = req.url.substringAfterLast('/')
            val n = attempts.count { it == source }
            attempts += source
            File(req.dir, "${req.baseName}.mp4.part").writeText(source)
            onProgress(ToolProgress(5, 10, 1, 5))
            return when (script[source]?.getOrNull(n) ?: "ok") {
                "ok" -> File(req.dir, "${req.baseName}.mp4").also { it.writeText(source); File(req.dir, "${req.baseName}.mp4.part").delete() }.let { Outcome.Success(it) }
                "partial" -> Outcome.Partial("reset")
                "fail" -> Outcome.Failed("403")
                "config" -> Outcome.BadConfig("No space left")
                "hang" -> { gates.getOrPut(source) { CompletableDeferred() }.complete(Unit); awaitCancellation() }
                // Ignores cancellation and fails once released, like aria2c when the server's proxy goes away under it.
                "fail-on-release" -> {
                    gates.getOrPut(source) { CompletableDeferred() }.complete(Unit)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
                    Outcome.Failed("Connection refused")
                }
                else -> error("bad script")
            }
        }
    }

    private fun manager(
        links: DownloadLinks, engine: DownloadEngine, concurrent: Int = 3, subtitles: Boolean = false,
        resolveTimeoutMs: Long = 60_000, subtitleTimeoutMs: Long = 30_000, retryDelaysMs: List<Long> = emptyList(), linkAgeMs: Long = 60_000,
        space: (File) -> Long? = { null }, db: File = dbFile,
    ): Pair<DownloadManager, DownloadStore> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        val store = DownloadStore(Database(db))
        val m = DownloadManager(scope, store, links, root, { engine }, ToolPartials, { concurrent }, { 4 }, { subtitles },
            resolveTimeoutMs = resolveTimeoutMs, subtitleTimeoutMs = subtitleTimeoutMs, retryDelaysMs = retryDelaysMs, linkAgeMs = linkAgeMs, space = space)
        m.start()
        return m to store
    }

    private fun DownloadManager.await(id: Long, predicate: (DownloadDto) -> Boolean): DownloadDto = runBlocking {
        withTimeout(10_000) {
            while (true) {
                items.value.firstOrNull { it.id == id }?.takeIf(predicate)?.let { return@withTimeout it }
                kotlinx.coroutines.delay(10)
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
    }

    private fun DownloadManager.enqueueBlocking(data: String = "ep2", linkId: String? = null) =
        runBlocking { enqueue("Prov", "https://site.example/show", data, linkId, showNsfw = false) }

    /** Waits for [names] to be what is in the show's folder: subtitles are written right after their video is done. */
    private fun awaitFiles(vararg names: String) {
        val end = System.nanoTime() + 10_000_000_000
        while (showDir.list().orEmpty().toSet() != names.toSet() && System.nanoTime() < end) Thread.sleep(10)
        assertEquals(names.toSet(), showDir.list().orEmpty().toSet())
    }

    /** A database of its own for one of several managers in a test: a server has its database to itself. */
    private fun ownDb() = File(createTempDirectory().toFile(), "dl.db")

    /** The files of unfinished downloads: each row has them in a hidden folder of its own. */
    private fun unfinished(): List<File> = root.walkTopDown().filter { it.isFile && it.parentFile.name.startsWith(".cs-") }.toList()

    @Test
    fun triesLinksInOrderUntilOneWorks() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail"), "B" to listOf("partial", "ok")))
        val (m, store) = manager(FakeLinks(listOf(link("A"), link("B"), link("C"))), engine)
        val d = m.enqueueBlocking()
        val done = m.await(d.id) { it.status == DownloadRow.DONE }
        // A fails → next; B is cut off → retried once (resuming) and finishes; C is never tried.
        assertEquals(listOf("A", "B", "B"), engine.attempts)
        assertEquals("B", done.source)
        assertEquals("Season 1 Episode 2 - Pilot.mp4", done.fileName)
        val file = File(store.get(d.id)!!.filePath!!)
        assertEquals(File(root, "TVSeries/Show").canonicalFile, file.parentFile.canonicalFile)
        assertEquals("B", file.readText())
    }

    @Test
    fun badConfigStopsWithoutTryingOtherLinks() {
        val engine = ScriptedEngine(mapOf("A" to listOf("config")))
        val (m, _) = manager(FakeLinks(listOf(link("A"), link("B"))), engine)
        val d = m.enqueueBlocking()
        val failed = m.await(d.id) { it.status == DownloadRow.FAILED }
        assertEquals("No space left", failed.error)
        assertEquals(listOf("A"), engine.attempts)
    }

    @Test
    fun failsWhenNoLinks() {
        val (m, _) = manager(FakeLinks(emptyList()), ScriptedEngine(emptyMap()))
        val d = m.enqueueBlocking()
        assertTrue(m.await(d.id) { it.status == DownloadRow.FAILED }.error!!.contains("No downloadable links"))
    }

    @Test
    fun mirrorDownloadsOnlyThePickedLink() {
        val engine = ScriptedEngine(mapOf("B" to listOf("fail")))
        val (m, _) = manager(FakeLinks(listOf(link("A"), link("B"))), engine)
        val d = m.enqueueBlocking(linkId = "B")
        assertEquals("mirror", d.mode)
        m.await(d.id) { it.status == DownloadRow.FAILED }
        assertEquals(listOf("B"), engine.attempts)
    }

    @Test
    fun pauseKeepsPartialFilesAndResumeContinuesTheSameLink() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang", "ok")))
        val (m, store) = manager(FakeLinks(listOf(link("A"), link("B"))), engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        runBlocking { m.pause(d.id) }
        m.await(d.id) { it.status == DownloadRow.PAUSED }
        assertEquals(1, unfinished().size)
        assertEquals(5, store.get(d.id)!!.bytesDone)
        runBlocking { m.resume(d.id) }
        m.await(d.id) { it.status == DownloadRow.DONE }
        assertEquals(listOf("A", "A"), engine.attempts)
    }

    @Test
    fun cancelThrowsAwayPartialFiles() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        runBlocking { m.cancel(d.id) }
        m.await(d.id) { it.status == DownloadRow.STOPPED }
        assertFalse(File(root, "TVSeries/Show").exists())
    }

    @Test
    fun restartResumesRunningDownloadsAndDropsPartialsOfAnotherLink() {
        // A download was running on link A when the server stopped; now only B is offered.
        val store = DownloadStore(Database(dbFile))
        val row = store.insert(DownloadRow(provider = "Prov", url = "u", data = "ep2", title = "Show", type = "TvSeries", season = 1, episode = 2, episodeName = "Pilot"))
        store.save(row.copy(status = DownloadRow.DOWNLOADING, linkSignature = link("A").signature, bytesDone = 5))
        val dir = File(root, "TVSeries/Show").apply { mkdirs() }
        val stale = File(dir, "Season 1 Episode 2 - Pilot.mp4.aria2").apply { writeText("A's control file") }
        val engine = ScriptedEngine(emptyMap())
        val (m, _) = manager(FakeLinks(listOf(link("B"))), engine)
        m.await(row.id) { it.status == DownloadRow.DONE }
        assertFalse(stale.exists())
        assertEquals(listOf("B"), engine.attempts)
    }

    @Test
    fun shutdownKeepsTheLinkInsteadOfMovingOn() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail-on-release")))
        val (m, store) = manager(FakeLinks(listOf(link("A"), link("B"))), engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val stopper = Thread { m.shutdown() }.apply { start() }
        Thread.sleep(100)
        engine.release.complete(Unit)
        stopper.join(10_000)
        val row = store.get(d.id)!!
        assertEquals(DownloadRow.PENDING, row.status)
        assertEquals(link("A").signature, row.linkSignature)
        assertEquals(listOf("A"), engine.attempts)
        assertEquals(1, unfinished().size)
    }

    @Test
    fun runsAtMostTheConcurrentLimit() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang", "hang", "hang", "hang")))
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 1)
        val first = m.enqueueBlocking("ep1")
        val second = m.enqueueBlocking("ep2")
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        Thread.sleep(200)
        assertEquals(DownloadRow.PENDING, m.items.value.first { it.id == second.id }.status)
        runBlocking { m.cancel(first.id) }
        m.await(second.id) { it.status == DownloadRow.DOWNLOADING }
    }

    @Test
    fun enqueueAgainReusesTheRowAndRestartsAFailedOne() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail", "ok")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.FAILED }
        val again = m.enqueueBlocking()
        assertEquals(d.id, again.id)
        m.await(d.id) { it.status == DownloadRow.DONE }
        assertEquals(1, store.all().size)
        // A finished download whose file is there isn't downloaded again.
        assertEquals(DownloadRow.DONE, m.enqueueBlocking().status)
    }

    @Test
    fun finishedIsOnlyADoneDownloadWhoseFileIsStillThere() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DOWNLOADING }
        assertNull(m.finished("Prov", "ep2"), "still downloading")
        runBlocking { m.cancel(d.id) }
        m.await(d.id) { it.status == DownloadRow.STOPPED }
        assertNull(m.finished("Prov", "ep2"), "stopped")

        val ok = ScriptedEngine(emptyMap())
        val (m2, store2) = manager(FakeLinks(listOf(link("A"))), ok, db = ownDb())
        val e = m2.enqueueBlocking("ep3")
        m2.await(e.id) { it.status == DownloadRow.DONE }
        assertEquals(e.id, m2.finished("Prov", "ep3")?.id)
        assertNull(m2.finished("Prov", "other"))
        assertNull(m2.finished("Elsewhere", "ep3"))
        File(store2.get(e.id)!!.filePath!!).delete()
        assertNull(m2.finished("Prov", "ep3"), "the file was removed from disk")
    }

    @Test
    fun savesPreferredSubtitlesAndDeletesEverythingOnRequest() {
        val links = FakeLinks(listOf(link("A")))
        links.subtitles = listOf(
            SubtitleCandidate("English") { "vtt" to "WEBVTT".toByteArray() },
            SubtitleCandidate("Spanish") { "srt" to "1".toByteArray() },
            SubtitleCandidate("English 2") { "srt" to "1".toByteArray() },
        )
        val (m, _) = manager(links, ScriptedEngine(emptyMap()), subtitles = true)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        awaitFiles("$plain.mp4", "$plain.English.vtt", "$plain.English_2.srt")
        runBlocking { m.delete(d.id, files = true) }
        assertFalse(showDir.exists())
        assertTrue(m.items.value.none { it.id == d.id })
    }

    @Test
    fun pausingEverythingNeverLetsAWaitingDownloadTakeTheFreedSlot() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 1)
        val ids = listOf("ep1", "ep2", "ep3").map { m.enqueueBlocking(it).id }
        m.await(ids[0]) { it.status == DownloadRow.DOWNLOADING }
        assertEquals(3, runBlocking { m.bulk(DownloadManager.PAUSE, ids) })
        ids.forEach { id -> m.await(id) { it.status == DownloadRow.PAUSED } }
        // Pausing the running one freed its slot, but the waiting two were paused in the same step: nothing else started.
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.delay(300) }
        assertEquals(listOf("A"), engine.attempts)
        ids.forEach { id -> assertEquals(DownloadRow.PAUSED, m.items.value.first { it.id == id }.status) }
        // Resuming puts every paused row back in the queue, and they all finish.
        assertEquals(3, runBlocking { m.bulk(DownloadManager.RESUME, ids) })
        ids.forEach { id -> m.await(id) { it.status == DownloadRow.DONE } }
    }

    @Test
    fun stoppingEverythingDeletesPartialFilesWithoutStartingTheRest() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 1)
        val ids = listOf("ep1", "ep2").map { m.enqueueBlocking(it).id }
        m.await(ids[0]) { it.status == DownloadRow.DOWNLOADING }
        // The row turns DOWNLOADING just before the engine writes its partial file.
        val deadline = System.currentTimeMillis() + 5_000
        while (unfinished().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(unfinished().isNotEmpty())
        assertEquals(2, runBlocking { m.bulk(DownloadManager.CANCEL, ids) })
        ids.forEach { id -> m.await(id) { it.status == DownloadRow.STOPPED } }
        assertEquals(listOf("A"), engine.attempts)
        assertEquals(emptyList(), unfinished(), "partial files are gone")
        ids.forEach { id -> assertEquals(0, store.get(id)!!.bytesDone) }
    }

    @Test
    fun bulkActionsOnlyTouchRowsTheyApplyTo() {
        val engine = ScriptedEngine(mapOf("A" to listOf("ok"), "B" to listOf("fail")))
        val ok = FakeLinks(listOf(link("A")))
        val (m, store) = manager(ok, engine)
        val done = m.enqueueBlocking("done").id
        m.await(done) { it.status == DownloadRow.DONE }
        ok.candidates = listOf(link("B"))
        val failed = m.enqueueBlocking("failed").id
        m.await(failed) { it.status == DownloadRow.FAILED }
        val all = listOf(done, failed, 9999L)
        // A finished download is never paused, stopped, retried or cleared, and a missing id is skipped.
        assertEquals(0, runBlocking { m.bulk(DownloadManager.PAUSE, all) })
        assertEquals(0, runBlocking { m.bulk(DownloadManager.CANCEL, all) })
        assertEquals(0, runBlocking { m.bulk(DownloadManager.RESUME, all) })
        assertEquals(DownloadRow.DONE, store.get(done)!!.status)
        assertEquals(1, runBlocking { m.bulk(DownloadManager.CLEAR, all) })
        assertNull(store.get(failed))
        assertEquals(DownloadRow.DONE, store.get(done)!!.status)
        assertTrue(runCatching { runBlocking { m.bulk("explode", all) } }.isFailure)
    }

    @Test
    fun retryingEverythingRequeuesFailedAndStoppedRows() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail", "hang")))
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine)
        val failed = m.enqueueBlocking("failed").id
        m.await(failed) { it.status == DownloadRow.FAILED }
        assertEquals(1, runBlocking { m.bulk(DownloadManager.RETRY, listOf(failed)) })
        m.await(failed) { it.status == DownloadRow.DOWNLOADING }
        // Running now, so retry has nothing left to do.
        assertEquals(0, runBlocking { m.bulk(DownloadManager.RETRY, listOf(failed)) })
    }

    @Test
    fun stoppingRightAfterSchedulingNeverLeaksAJobOrItsSlot() {
        val hang = AtomicBoolean(true)
        val engine = DownloadEngine { req, _ ->
            if (hang.get()) awaitCancellation()
            else Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
        }
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 2)
        // Pause or cancel the moment a row is queued: some land before the job starts, some after. All must settle
        // (a leaked job would keep the row RESOLVING and its slot taken, so the resumes below would never run).
        val expected = (1..30).associate { i ->
            val d = m.enqueueBlocking("ep$i")
            if (i % 2 == 0) { runBlocking { m.pause(d.id) }; d.id to DownloadRow.PAUSED }
            else { runBlocking { m.cancel(d.id) }; d.id to DownloadRow.STOPPED }
        }
        expected.forEach { (id, status) -> m.await(id) { it.status == status } }
        hang.set(false)
        expected.keys.forEach { runBlocking { m.resume(it) } }
        expected.keys.forEach { id -> m.await(id) { it.status == DownloadRow.DONE } }
        // Same title and episode from 30 different episodes' data: every row got its own file.
        assertEquals(30, store.all().mapNotNull { it.filePath }.toSet().size)
    }

    @Test
    fun lateProgressFromTheToolCannotOverwriteAPausedRow() {
        val callback = CompletableDeferred<(ToolProgress) -> Unit>()
        val engine = DownloadEngine { req, onProgress ->
            File(req.dir, "${req.baseName}.mp4.part").writeText("x")
            onProgress(ToolProgress(5, 10, 1, 5))
            callback.complete(onProgress)
            awaitCancellation()
        }
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        val report = runBlocking { withTimeout(5_000) { callback.await() } }
        runBlocking { m.pause(d.id) }
        m.await(d.id) { it.status == DownloadRow.PAUSED }
        report(ToolProgress(99, 100, 1, 1))
        val row = store.get(d.id)!!
        assertEquals(DownloadRow.PAUSED, row.status)
        assertEquals(5, row.bytesDone)
        assertEquals(5, m.items.value.first { it.id == d.id }.bytesDone)
    }

    @Test
    fun deleteNeverLetsAQueuedOrRunningRowRunAgain() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 1)
        val first = m.enqueueBlocking("ep1")
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val queued = m.enqueueBlocking("ep2")
        assertEquals(DownloadRow.PENDING, store.get(queued.id)!!.status)
        runBlocking { m.delete(queued.id, files = false) }
        runBlocking { m.delete(first.id, files = true) }
        assertTrue(store.all().isEmpty())
        // The freed slot goes to a new row; the deleted ones never ran (attempt 1 hung for ep1, attempt 2 is ep3).
        val third = m.enqueueBlocking("ep3")
        m.await(third.id) { it.status == DownloadRow.DONE }
        assertEquals(listOf("A", "A"), engine.attempts)
        assertEquals(1, store.all().size)
    }

    @Test
    fun rowsNamingTheSameFileGetDistinctPathsAndDeleteOnlyTheirOwn() {
        val (m, store) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()))
        val a = m.enqueueBlocking("epA")
        m.await(a.id) { it.status == DownloadRow.DONE }
        val b = m.enqueueBlocking("epB")
        m.await(b.id) { it.status == DownloadRow.DONE }
        val fileA = File(store.get(a.id)!!.filePath!!)
        val fileB = File(store.get(b.id)!!.filePath!!)
        assertNotEquals(fileA, fileB)
        assertEquals("Season 1 Episode 2 - Pilot.mp4", fileA.name)
        assertEquals("Season 1 Episode 2 - Pilot [${b.id}].mp4", fileB.name)
        runBlocking { m.delete(a.id, files = true) }
        assertFalse(fileA.exists())
        assertTrue(fileB.exists())
    }

    @Test
    fun enqueuingAFinishedRowWhoseFileIsGoneStartsOverWithoutTheOldPath() {
        val engine = ScriptedEngine(mapOf("A" to listOf("ok", "hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        File(store.get(d.id)!!.filePath!!).delete()
        m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val row = store.get(d.id)!!
        assertEquals(1, store.all().size)
        assertNull(row.filePath)
        assertNotEquals(DownloadRow.DONE, row.status)
    }

    @Test
    fun aLinkLoadThatNeverReturnsFailsTheDownloadInsteadOfHangingIt() {
        val links = FakeLinks(listOf(link("A"))).apply { hangResolve = true }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()), resolveTimeoutMs = 200)
        val d = m.enqueueBlocking()
        assertTrue(m.await(d.id) { it.status == DownloadRow.FAILED }.error!!.contains("Timed out"))
    }

    @Test
    fun subtitlesThatCannotBeHadAreMadeUpForByTheNextOnes() {
        val links = FakeLinks(listOf(link("A")))
        val fetched = CopyOnWriteArrayList<Int>()
        val page = "\uFEFF\n<!DOCTYPE html><html><body>Please try again later</body></html>"
        val answers = listOf(null, page, "", "{\"error\": \"expired\"}", "WEBVTT", "#EXTM3U\n", "1", "{10}{50}Hello", "1")
        links.subtitles = answers.mapIndexed { i, text -> SubtitleCandidate("English $i") { fetched += i; "srt" to (text ?: error("boom")).toByteArray() } }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()), subtitles = true)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        awaitFiles("$plain.mp4", "$plain.English_4.srt", "$plain.English_6.srt", "$plain.English_7.srt")
        assertEquals((0..7).toList(), fetched, "three are enough")
    }

    @Test
    fun aBrokenOrStuckSubtitleNeverFailsTheVideo() {
        val links = FakeLinks(listOf(link("A")))
        links.subtitles = listOf(
            SubtitleCandidate("English") { error("boom") },
            SubtitleCandidate("English 2") { awaitCancellation() },
        )
        val (m, _) = manager(links, ScriptedEngine(emptyMap()), subtitles = true, subtitleTimeoutMs = 200)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
    }

    @Test
    fun partialLinksReturnedJustBeforeTheProvidersWaitEndsStillDownload() {
        // resolve() itself waits up to resolveWaitMs and returns what it has; the manager's own timer must outlast that.
        val links = FakeLinks(listOf(link("A"))).apply { resolveWaitMs = 600; resolveDelayMs = 400 }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()), resolveTimeoutMs = 200)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
    }

    @Test
    fun retryTriesLinksBeforeTheOneItStoppedOnAfterTheRest() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail", "ok"), "B" to listOf("fail"), "C" to listOf("fail", "fail")))
        val (m, _) = manager(FakeLinks(listOf(link("A"), link("B"), link("C"))), engine)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.FAILED }
        assertEquals(listOf("A", "B", "C"), engine.attempts)
        runBlocking { m.resume(d.id) }
        m.await(d.id) { it.status == DownloadRow.DONE }
        // The row stopped on C, so the retry starts there and then wraps to A (B is skipped once A works).
        assertEquals(listOf("A", "B", "C", "C", "A"), engine.attempts)
    }

    @Test
    fun rowsThatWereRunningShowAsQueuedBeforeThePluginsLoad() {
        val store = DownloadStore(Database(dbFile))
        val row = store.insert(DownloadRow(provider = "Prov", url = "u", data = "ep2", title = "Show", type = "TvSeries"))
        store.save(row.copy(status = DownloadRow.DOWNLOADING))
        val links = FakeLinks(listOf(link("A"))).apply { ready = CompletableDeferred() }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()))
        assertEquals(DownloadRow.PENDING, m.await(row.id) { it.status == DownloadRow.PENDING }.status)
        links.ready.complete(Unit)
        m.await(row.id) { it.status == DownloadRow.DONE }
    }

    @Test
    fun theListIsThereAsSoonAsTheServerAnswers() {
        // An open page reconnects while the server still starts up; an empty first list would say nothing was ever downloaded.
        DownloadStore(Database(dbFile)).insert(DownloadRow(provider = "Prov", url = "u", data = "ep2", title = "Show", type = "TvSeries", status = DownloadRow.PAUSED))
        val (m, _) = manager(FakeLinks(emptyList()), ScriptedEngine(emptyMap()))
        assertEquals(listOf("Show"), m.items.value.map { it.title })
    }

    @Test
    fun aFailedPluginLoadStillStartsTheQueue() {
        val links = FakeLinks(listOf(link("A"))).apply { ready = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException("boom")) } }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()))
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
    }

    @Test
    fun deletingAPausedRowWithoutFilesStillRemovesItsPartials() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        runBlocking { m.pause(d.id) }
        m.await(d.id) { it.status == DownloadRow.PAUSED }
        assertEquals(1, unfinished().size)
        runBlocking { m.delete(d.id, files = false) }
        assertEquals(emptyList(), unfinished())
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun deletingAFinishedRowWithoutFilesKeepsTheVideo() {
        val (m, store) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()))
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        val file = File(store.get(d.id)!!.filePath!!)
        runBlocking { m.delete(d.id, files = false) }
        assertTrue(file.exists())
    }

    @Test
    fun nsfwRowsAreFilteredFromThePublishedSnapshot() {
        val store = DownloadStore(Database(dbFile))
        val a = store.insert(DownloadRow(provider = "Prov", url = "u", data = "a", title = "A", type = "Movie", nsfw = true, status = DownloadRow.PAUSED))
        val b = store.insert(DownloadRow(provider = "Prov", url = "u", data = "b", title = "B", type = "Movie", status = DownloadRow.PAUSED))
        val (m, _) = manager(FakeLinks(emptyList()), ScriptedEngine(emptyMap()))
        m.await(a.id) { true }
        assertEquals(setOf(a.id, b.id), m.list(true).map { it.id }.toSet())
        assertEquals(setOf(b.id), m.list(false).map { it.id }.toSet())
    }

    @Test
    fun aDeleteWhileSubtitlesFinishTakesTheCompleteVideoWhateverItsFileTime() {
        val links = FakeLinks(listOf(link("A"))).apply { subtitles = listOf(SubtitleCandidate("English") { awaitCancellation() }) }
        val (m, store) = manager(links, ScriptedEngine(emptyMap()), subtitles = true)
        val d = m.enqueueBlocking()
        // The video is done and can be played while its subtitles are still on their way.
        m.await(d.id) { it.status == DownloadRow.DONE }
        val video = File(store.get(d.id)!!.filePath!!)
        assertTrue(video.isFile)
        assertTrue(video.setLastModified(1_000_000_000_000)) // a file server whose clock is behind
        runBlocking { m.delete(d.id, files = true) }
        assertFalse(video.exists())
        assertNull(store.get(d.id))
    }

    @Test
    fun aPauseOrStopWhileSubtitlesFinishLeavesTheCompleteVideoDone() {
        for (action in listOf("pause", "cancel")) {
            val links = FakeLinks(listOf(link("A"))).apply { subtitles = listOf(SubtitleCandidate("English") { awaitCancellation() }) }
            val (m, store) = manager(links, ScriptedEngine(emptyMap()), subtitles = true, db = ownDb())
            val d = m.enqueueBlocking(data = action)
            m.await(d.id) { it.status == DownloadRow.DONE }
            val video = File(store.get(d.id)!!.filePath!!)
            // Asking for it again answers at once instead of waiting for the subtitles.
            assertEquals(DownloadRow.DONE, runBlocking { withTimeout(5_000) { m.enqueue("Prov", "https://site.example/show", action, null, showNsfw = false) } }.status)
            assertEquals(0, runBlocking { m.bulk(action, listOf(d.id)) }, "nothing left to $action")
            runBlocking { if (action == "pause") m.pause(d.id) else m.cancel(d.id) }
            m.await(d.id) { it.status == DownloadRow.DONE }
            assertTrue(video.exists(), action)
            runBlocking { m.delete(d.id, files = true) }
        }
    }

    @Test
    fun deletingARowLeavesTheUnfinishedFilesOfAnotherWithTheSameNameAlone() {
        val engine = ScriptedEngine(mapOf("A" to listOf("ok", "hang", "ok")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val a = m.enqueueBlocking("epA")
        m.await(a.id) { it.status == DownloadRow.DONE }
        val b = m.enqueueBlocking("epB")
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        runBlocking { m.pause(b.id) }
        m.await(b.id) { it.status == DownloadRow.PAUSED }
        val partial = unfinished().single()
        runBlocking { m.delete(a.id, files = true) }
        assertTrue(partial.isFile)
        runBlocking { m.resume(b.id) }
        m.await(b.id) { it.status == DownloadRow.DONE }
        // The name is chosen when the video is there, so it is the plain one now that nobody else has it.
        assertEquals("Season 1 Episode 2 - Pilot.mp4", File(store.get(b.id)!!.filePath!!).name)
    }

    @Test
    fun aRenamedTitleKeepsTheFolderTheDownloadStartedIn() {
        val links = FakeLinks(listOf(link("A")))
        val engine = ScriptedEngine(mapOf("A" to listOf("hang", "ok")))
        val (m, store) = manager(links, engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val folder = store.get(d.id)!!.folder!!
        assertTrue(folder.endsWith("/Show"), folder)
        runBlocking { m.pause(d.id) }
        m.await(d.id) { it.status == DownloadRow.PAUSED }
        links.title = "Renamed"
        m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        val row = store.get(d.id)!!
        assertEquals("Renamed", row.title)
        assertEquals(folder, row.folder)
        assertEquals(File(root, folder).canonicalFile, File(row.filePath!!).parentFile.canonicalFile)
    }

    @Test
    fun cancellingARowDeletesFromItsStoredFolderEvenAfterARename() {
        val links = FakeLinks(listOf(link("A")))
        val engine = ScriptedEngine(mapOf("A" to listOf("hang")))
        val (m, store) = manager(links, engine)
        val d = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val partial = unfinished().single()
        runBlocking { m.pause(d.id) }
        m.await(d.id) { it.status == DownloadRow.PAUSED }
        store.modify(d.id) { it.copy(title = "Renamed") }
        runBlocking { m.delete(d.id, files = true) }
        assertFalse(partial.exists())
    }

    @Test
    fun stoppingForgetsTheFolderSoARetryComputesAFreshOne() {
        val engine = ScriptedEngine(mapOf("A" to listOf("hang", "hang", "hang", "hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val ids = listOf("ep1", "ep2", "ep3").map { m.enqueueBlocking(it).id }
        // Running row, stopped one by one.
        m.await(ids[0]) { it.status == DownloadRow.DOWNLOADING }
        assertNotNull(store.get(ids[0])!!.folder)
        runBlocking { m.cancel(ids[0]) }
        m.await(ids[0]) { it.status == DownloadRow.STOPPED }
        store.get(ids[0])!!.let { assertNull(it.folder); assertNull(it.fileBase) }
        // A paused row keeps its folder until it is stopped, whether singly or in bulk.
        for (id in ids.drop(1)) {
            m.await(id) { it.status == DownloadRow.DOWNLOADING }
            runBlocking { m.pause(id) }
            m.await(id) { it.status == DownloadRow.PAUSED }
            assertNotNull(store.get(id)!!.folder)
        }
        runBlocking { m.cancel(ids[1]) }
        assertEquals(1, runBlocking { m.bulk(DownloadManager.CANCEL, listOf(ids[2])) })
        ids.drop(1).forEach { id ->
            m.await(id) { it.status == DownloadRow.STOPPED }
            store.get(id)!!.let { assertNull(it.folder); assertNull(it.fileBase) }
        }
        // Retrying picks the folder afresh.
        runBlocking { m.bulk(DownloadManager.RETRY, listOf(ids[0])) }
        m.await(ids[0]) { it.status == DownloadRow.DOWNLOADING }
        assertNotNull(store.get(ids[0])!!.folder)
    }

    @Test
    fun reEnqueuingARowUpdatesItsDub() {
        val links = FakeLinks(listOf(link("B"))).apply { dub = "Subbed" }
        val (m, store) = manager(links, ScriptedEngine(mapOf("B" to listOf("fail"))))
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.FAILED }
        assertEquals("Subbed", store.get(d.id)!!.dub)
        links.dub = "Dubbed"
        m.enqueueBlocking()
        assertEquals("Dubbed", store.get(d.id)!!.dub)
    }

    @Test
    fun enqueuingWhileTheRowIsBeingDeletedGivesAFreshRow() {
        val engine = ScriptedEngine(mapOf("A" to listOf("fail-on-release", "hang")))
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine)
        val first = m.enqueueBlocking()
        runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
        val deleting = Thread { runBlocking { m.delete(first.id, files = true) } }.apply { start() }
        Thread.sleep(300) // delete() has marked the row and now waits for the job, which ignores cancellation until released
        var again: DownloadDto? = null
        val enqueuing = Thread { again = m.enqueueBlocking() }.apply { start() }
        Thread.sleep(300)
        assertTrue(enqueuing.isAlive, "enqueue waits for the dying job instead of returning its row")
        engine.release.complete(Unit)
        deleting.join(10_000)
        enqueuing.join(10_000)
        val fresh = again!!
        assertNotEquals(first.id, fresh.id)
        assertNull(store.get(first.id))
        assertEquals(listOf(fresh.id), store.all().map { it.id })
    }

    @Test
    fun finishedForTitleListsOnlyThatTitlesExistingFilesInEpisodeOrder() {
        val links = FakeLinks(listOf(link("A")))
        links.episodeFor = { it.removePrefix("ep").toInt() }
        val (m, store) = manager(links, ScriptedEngine(emptyMap()))
        val ids = listOf("ep3", "ep1", "ep2").map { d -> m.enqueueBlocking(d).also { m.await(it.id) { r -> r.status == DownloadRow.DONE } }.id }
        val other = runBlocking { m.enqueue("Prov", "https://site.example/other", "ep9", null, showNsfw = false) }
        m.await(other.id) { it.status == DownloadRow.DONE }
        File(store.get(ids[2])!!.filePath!!).delete() // ep2's file is gone
        val found = m.finishedForTitle("Prov", "https://site.example/show")
        assertEquals(listOf(1, 3), found.map { it.episode })
        assertEquals(emptyList(), m.finishedForTitle("Other", "https://site.example/show"))
    }

    private val plain = "Season 1 Episode 2 - Pilot"
    private val showDir get() = File(root, "TVSeries/Show")

    @Test
    fun aKeptVideoIsNeverDownloadedInto() {
        val (m, store) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()))
        val first = m.enqueueBlocking()
        m.await(first.id) { it.status == DownloadRow.DONE }
        val kept = File(store.get(first.id)!!.filePath!!).apply { writeText("kept") }
        runBlocking { m.delete(first.id, files = false) }
        // The name with this row's id is taken too, by a file no row knows about.
        val id = first.id + 1
        val keptToo = File(showDir, "$plain [$id].mkv").apply { writeText("kept too") }
        val again = m.enqueueBlocking()
        assertEquals(id, again.id)
        m.await(id) { it.status == DownloadRow.DONE }
        assertEquals("$plain [$id-2].mp4", File(store.get(id)!!.filePath!!).name)
        assertEquals("kept", kept.readText())
        assertEquals("kept too", keptToo.readText())
    }

    @Test
    fun anUnfinishedFileOfAnEarlierServerIsTakenOver() {
        val store = DownloadStore(Database(dbFile))
        val row = store.insert(DownloadRow(provider = "Prov", url = "u", data = "ep2", title = "Show", type = "TvSeries", season = 1, episode = 2, episodeName = "Pilot"))
        store.save(row.copy(status = DownloadRow.DOWNLOADING, linkSignature = link("A").signature))
        showDir.mkdirs()
        // aria2c writes into the final name; the control file says it is unfinished.
        File(showDir, "$plain.mp4").writeText("half")
        File(showDir, "$plain.mp4.aria2").writeText("control")
        val found = CompletableDeferred<List<String>>()
        val engine = DownloadEngine { req, _ ->
            found.complete(req.dir.list()!!.sorted().map { it.removePrefix(req.baseName) + "=" + File(req.dir, it).readText() })
            Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
        }
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine)
        m.await(row.id) { it.status == DownloadRow.DONE }
        assertEquals(listOf(".download=half", ".download.aria2=control"), runBlocking { found.await() }, "aria2c goes on where the earlier server stopped")
        assertEquals(listOf("$plain.mp4"), showDir.list()!!.toList())
        assertEquals("$plain.mp4", File(store.get(row.id)!!.filePath!!).name)
    }

    @Test
    fun aVideoIsNeverMovedOverAnotherRowsUnfinishedOne() {
        // Earlier servers let aria2c write straight to the video's own name.
        val store = DownloadStore(Database(dbFile))
        fun row(data: String) = DownloadRow(provider = "Prov", url = "u", data = data, title = "Show", type = "TvSeries", season = 1, episode = 2, episodeName = "Pilot")
        val early = store.insert(row("a"))
        val late = store.insert(row("b"))
        store.save(late.copy(status = DownloadRow.PAUSED, folder = "TVSeries/Show", fileBase = plain, linkSignature = link("A").signature))
        val partial = File(showDir.apply { mkdirs() }, "$plain.mp4").apply { writeText("late's") }
        File(showDir, "$plain.mp4.aria2").writeText("control")
        val (m, _) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()))
        m.await(early.id) { it.status == DownloadRow.DONE }
        assertEquals("$plain [${early.id}].mp4", File(store.get(early.id)!!.filePath!!).name)
        assertEquals("late's", partial.readText())
    }

    @Test
    fun aNameIsNotReusedWhileAnotherRowsFileIsAway() {
        val (m, store) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()))
        val a = m.enqueueBlocking("epA")
        m.await(a.id) { it.status == DownloadRow.DONE }
        val video = File(store.get(a.id)!!.filePath!!)
        assertTrue(video.renameTo(File(root, "elsewhere.mp4")))
        val b = m.enqueueBlocking("epB")
        m.await(b.id) { it.status == DownloadRow.DONE }
        // Two rows naming one file would delete each other's.
        assertEquals("$plain [${b.id}].mp4", File(store.get(b.id)!!.filePath!!).name)
    }

    @Test
    fun rowsThatNeverStartedNeverDeleteAKeptVideo() {
        val links = FakeLinks(listOf(link("A"))).apply { ready = CompletableDeferred() } // nothing starts
        val (m, store) = manager(links, ScriptedEngine(emptyMap()))
        val files = listOf("$plain.mkv", "$plain.English.srt").map { File(showDir.apply { mkdirs() }, it).apply { writeText("kept") } }
        val actions = mapOf<String, suspend (Long) -> Unit>(
            "cancel" to { m.cancel(it) },
            "cancel twice" to { m.cancel(it); m.cancel(it) },
            "bulk cancel and clear" to { m.bulk(DownloadManager.CANCEL, listOf(it)); m.bulk(DownloadManager.CLEAR, listOf(it)) },
            "delete with files" to { m.delete(it, files = true) },
            "stop, then delete with files" to { m.cancel(it); m.delete(it, files = true) },
        )
        for ((name, action) in actions) {
            val d = m.enqueueBlocking()
            runBlocking { action(d.id) }
            files.forEach { assertTrue(it.isFile, "$name deleted ${it.name}") }
            store.delete(d.id)
        }
    }

    @Test
    fun replacingAFinishedDownloadDeletesItAndUsesTheRequestedLink() {
        val links = FakeLinks(listOf(link("A"), link("B")))
        links.subtitles = listOf(SubtitleCandidate("English") { "srt" to "1".toByteArray() })
        val (m, store) = manager(links, ScriptedEngine(emptyMap()), subtitles = true)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        awaitFiles("$plain.mp4", "$plain.English.srt")
        links.subtitles = emptyList()
        // Without replace a finished item is returned as it is.
        assertEquals(DownloadRow.DONE, m.enqueueBlocking(linkId = "B").status)
        val again = runBlocking { m.enqueue("Prov", "https://site.example/show", "ep2", "B", showNsfw = false, replace = true) }
        assertEquals(d.id, again.id)
        assertEquals(DownloadRow.PENDING, again.status)
        assertEquals("B", again.source)
        m.await(d.id) { it.status == DownloadRow.DONE && it.source == "B" }
        assertEquals(listOf("$plain.mp4"), showDir.list()!!.toList())
        assertEquals("B", File(store.get(d.id)!!.filePath!!).readText())
    }

    @Test
    fun aReplaceThatFailsValidationLeavesTheFinishedDownloadAlone() {
        var fail = false
        val fake = FakeLinks(listOf(link("A")))
        val links = object : DownloadLinks by fake {
            override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean) =
                if (fail) error("title is gone") else fake.describe(provider, url, data, showNsfw)
        }
        val (m, store) = manager(links, ScriptedEngine(emptyMap()))
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        val before = store.get(d.id)!!
        fail = true
        assertTrue(runCatching { runBlocking { m.enqueue("Prov", "https://site.example/show", "ep2", null, showNsfw = false, replace = true) } }.isFailure)
        assertEquals(before, store.get(d.id))
        assertTrue(File(before.filePath!!).isFile)
    }

    @Test
    fun requeuingARowWhoseJobIsStillStoppingWaitsForIt() {
        val requeues = mapOf<String, suspend (DownloadManager, Long) -> Unit>(
            "resume" to { m, id -> m.resume(id) },
            "enqueue" to { m, _ -> m.enqueue("Prov", "https://site.example/show", "ep2", null, showNsfw = false) },
            "bulk resume" to { m, id -> assertEquals(1, m.bulk(DownloadManager.RESUME, listOf(id))) },
            "bulk retry" to { m, id -> assertEquals(1, m.bulk(DownloadManager.RETRY, listOf(id))) },
        )
        for ((name, requeue) in requeues) {
            val gate = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var runs = 0
            // The first run takes its time to stop, like aria2c saving its control file.
            val engine = DownloadEngine { req, _ ->
                if (++runs == 1) try { gate.complete(Unit); awaitCancellation() } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
                }
                Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
            }
            val (m, _) = manager(FakeLinks(listOf(link("A"))), engine, db = ownDb())
            val d = m.enqueueBlocking()
            runBlocking { withTimeout(5_000) { gate.await() } }
            val stopping = Thread { runBlocking { if (name == "bulk retry") m.cancel(d.id) else m.pause(d.id) } }.apply { start() }
            Thread.sleep(200)
            var failure: Throwable? = null
            val requeuing = Thread { failure = runCatching { runBlocking { requeue(m, d.id) } }.exceptionOrNull() }.apply { start() }
            Thread.sleep(200)
            release.complete(Unit)
            stopping.join(10_000)
            requeuing.join(10_000)
            assertNull(failure, name)
            m.await(d.id) { it.status == DownloadRow.DONE }
            assertEquals(2, runs, name)
            runBlocking { m.delete(d.id, files = true) }
        }
    }

    @Test
    fun aCancellationFromPluginCodeIsAnOrdinaryFailure() {
        val fake = FakeLinks(emptyList())
        val links = object : DownloadLinks by fake {
            override suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved {
                fake.resolves++
                throw kotlin.coroutines.cancellation.CancellationException("plugin job cancelled")
            }
        }
        val (m, _) = manager(links, ScriptedEngine(emptyMap()))
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.FAILED }
        assertEquals(1, fake.resolves)
    }

    @Test
    fun aCancellationWhilePreparingALinkMovesOnToTheNext() {
        val broken = Candidate("A", "A", 1080, "VIDEO", prepare = { throw kotlin.coroutines.cancellation.CancellationException("plugin job cancelled") })
        val engine = ScriptedEngine(emptyMap())
        val (m, _) = manager(FakeLinks(listOf(broken, link("B"))), engine)
        val d = m.enqueueBlocking()
        m.await(d.id) { it.status == DownloadRow.DONE }
        assertEquals(listOf("B"), engine.attempts)
    }

    @Test
    fun theLatestActionWinsOverARequeueStillWaiting() {
        val show = "https://site.example/show"
        val pause: suspend (DownloadManager, Long) -> Unit = { m, id -> m.pause(id) }
        val cancel: suspend (DownloadManager, Long) -> Unit = { m, id -> m.cancel(id) }
        val delete: suspend (DownloadManager, Long) -> Unit = { m, id -> m.delete(id, files = true) }
        val resume: suspend (DownloadManager, Long) -> Unit = { m, id -> m.resume(id) }
        val enqueue: suspend (DownloadManager, Long) -> Unit = { m, _ -> m.enqueue("Prov", show, "ep2", null, showNsfw = false) }
        fun bulk(action: String): suspend (DownloadManager, Long) -> Unit = { m, id -> m.bulk(action, listOf(id)) }
        // The actions in order, and the status they must leave (null: the row is gone).
        val cases = listOf(
            listOf(pause, resume, cancel) to DownloadRow.STOPPED,
            listOf(pause, resume, pause) to DownloadRow.PAUSED,
            listOf(pause, enqueue, cancel) to DownloadRow.STOPPED,
            listOf(pause, bulk("resume"), bulk("pause")) to DownloadRow.PAUSED,
            listOf(cancel, bulk("retry"), bulk("cancel")) to DownloadRow.STOPPED,
            listOf(pause, enqueue, delete) to null,
            listOf(pause, resume, delete) to null,
            listOf(delete, enqueue, delete) to null,
            listOf(pause, resume, resume) to DownloadRow.DOWNLOADING,
            listOf(pause, resume, cancel, resume) to DownloadRow.DOWNLOADING,
        )
        for ((n, case) in cases.withIndex()) {
            val (actions, expected) = case
            val engine = ScriptedEngine(mapOf("A" to listOf("fail-on-release", "hang")))
            val (m, store) = manager(FakeLinks(listOf(link("A"))), engine, db = ownDb())
            val d = m.enqueueBlocking()
            runBlocking { withTimeout(5_000) { engine.gates.getOrPut("A") { CompletableDeferred() }.await() } }
            // The job ignores its cancellation until released, so every action arrives while it is still exiting.
            val failures = CopyOnWriteArrayList<Throwable>()
            val calls = actions.map { action ->
                Thread { runCatching { runBlocking { action(m, d.id) } }.onFailure(failures::add) }.apply { start() }.also { Thread.sleep(100) }
            }
            engine.release.complete(Unit)
            calls.forEach { it.join(10_000) }
            if (expected == DownloadRow.DOWNLOADING) m.await(d.id) { it.status == expected }
            Thread.sleep(150) // time for a wrongly requeued row to start
            assertEquals(expected, store.all().singleOrNull()?.status, "case $n")
            // A requeue whose row was deleted meanwhile says so; nothing else fails.
            assertTrue(failures.all { expected == null && it is desktop.api.NotFound }, "case $n: $failures")
            store.all().forEach { runBlocking { m.delete(it.id, files = true) } }
        }
    }

    @Test
    fun aStoredNameOverAKeptVideoNeverCostsTheVideo() {
        // Server 0.0.12 stored a name without looking for a video there; with a link the row tried it, but the video is older than the row.
        val row = DownloadRow(provider = "Prov", url = "u", data = "ep2", title = "Show", type = "TvSeries", season = 1, episode = 2, episodeName = "Pilot")
        val kept = File(showDir.apply { mkdirs() }, "$plain.mp4")
        val actions = mapOf<String, suspend (DownloadManager, Long) -> Unit>(
            "cancel" to { m, id -> m.cancel(id) },
            "clear" to { m, id -> m.bulk(DownloadManager.CLEAR, listOf(id)) },
            "delete" to { m, id -> m.delete(id, files = true) },
            "retry" to { m, id -> m.resume(id); m.await(id) { it.status == DownloadRow.DONE } },
        )
        for (signature in listOf(null, link("A").signature)) for ((name, action) in actions) {
            kept.writeText("kept")
            if (signature != null) kept.setLastModified(System.currentTimeMillis() - 60_000)
            val db = ownDb()
            val store = DownloadStore(Database(db))
            val id = store.insert(row).id
            store.modify(id) { it.copy(status = DownloadRow.FAILED, folder = "TVSeries/Show", fileBase = plain, linkSignature = signature) }
            val (m, _) = manager(FakeLinks(listOf(link("A"))), ScriptedEngine(emptyMap()), db = db)
            runBlocking { action(m, id) }
            assertEquals("kept", kept.takeIf { it.isFile }?.readText(), "$name, link $signature")
            if (store.get(id) != null) runBlocking { m.delete(id, files = true) }
        }
    }

    @Test
    fun stoppingDeletesACompleteVideoTheRowWroteItself() {
        // yt-dlp's download before the remux: complete, unmarked, and nobody else's.
        val wrote = CompletableDeferred<File>()
        val engine = DownloadEngine { req, _ ->
            wrote.complete(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
            awaitCancellation()
        }
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine)
        val d = m.enqueueBlocking()
        val video = runBlocking { withTimeout(5_000) { wrote.await() } }
        runBlocking { m.cancel(d.id) }
        assertFalse(video.exists())
    }

    @Test
    fun deletingTheOnlyFileKeepsTheFolderAnotherDownloadIsAboutToUse() {
        val waiting = CompletableDeferred<File>()
        var runs = 0
        val engine = DownloadEngine { req, _ ->
            if (++runs == 2) { waiting.complete(req.dir); awaitCancellation() }
            Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
        }
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine)
        val first = m.enqueueBlocking("epA")
        m.await(first.id) { it.status == DownloadRow.DONE }
        val second = m.enqueueBlocking("epB")
        val dir = runBlocking { withTimeout(5_000) { waiting.await() } }
        runBlocking { m.delete(first.id, files = true) }
        assertTrue(dir.isDirectory, "the running download still has its folder")
        // Its last user takes the title's folder along.
        runBlocking { m.cancel(second.id) }
        assertFalse(showDir.exists())
    }

    @Test
    fun deletingARunningRowCleansUpBeforeTheNextStarts() {
        // Whenever the waiting row starts, the deleted row and its files must be gone already.
        var runs = 0
        val started = CompletableDeferred<Unit>()
        val leftover = CompletableDeferred<Boolean>()
        val engine = DownloadEngine { req, _ ->
            if (++runs == 1) {
                // Enough fragments that deleting them after the lock was released would overlap the next row's start.
                repeat(3_000) { File(req.dir, "${req.baseName}.mp4.part-Frag$it").writeText("") }
                started.complete(Unit)
                awaitCancellation()
            }
            leftover.complete(root.walkTopDown().any { "Frag" in it.name })
            Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("x") })
        }
        val (m, store) = manager(FakeLinks(listOf(link("A"))), engine, concurrent = 1)
        val first = m.enqueueBlocking("epA")
        val second = m.enqueueBlocking("epB")
        runBlocking { withTimeout(20_000) { started.await() } }
        runBlocking { m.delete(first.id, files = true) }
        assertFalse(runBlocking { withTimeout(10_000) { leftover.await() } })
        m.await(second.id) { it.status == DownloadRow.DONE }
        assertTrue(File(store.get(second.id)!!.filePath!!).isFile)
    }

    @Test
    fun aFileThatCannotBeDeletedDoesNotHideWhatABulkActionChanged() {
        val store = DownloadStore(Database(dbFile))
        val ids = listOf("a", "b").map { store.insert(DownloadRow(provider = "Prov", url = "u", data = it, title = it, type = "Movie")).id }
        // A path the file system rejects makes every check on it throw.
        ids.forEach { id -> store.modify(id) { it.copy(status = DownloadRow.FAILED, filePath = "bad\u0000path") } }
        val (m, _) = manager(FakeLinks(emptyList()), ScriptedEngine(emptyMap()))
        ids.forEach { id -> m.await(id) { it.status == DownloadRow.FAILED } }
        assertEquals(2, runBlocking { m.bulk(DownloadManager.CLEAR, ids) })
        assertTrue(m.items.value.isEmpty())
    }

    @Test
    fun oneThatRanOutOfMemoryWaitsBeforeItsNextTry() {
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val engine = DownloadEngine { req, _ ->
            if (runs.incrementAndGet() == 1) throw OutOfMemoryError("test")
            Outcome.Success(File(req.dir, "${req.baseName}.mp4").apply { writeText("video") })
        }
        val (m, _) = manager(FakeLinks(listOf(link("a"))), engine, retryDelaysMs = listOf(1_000))
        val id = m.enqueueBlocking().id
        val waiting = m.await(id) { it.status == "pending" && it.error != null }
        assertEquals("There wasn't enough memory", waiting.error)
        Thread.sleep(300)
        assertEquals(1, runs.get(), "it isn't tried again at once")
        assertTrue(m.resting.value, "nothing has to stay awake for one that waits for its next try")
        m.await(id) { it.status == "done" }
        assertEquals(2, runs.get())
    }

    @Test
    fun restsWhileTheDiskIsFullAndNotWhileSomethingRuns() {
        val room = java.util.concurrent.atomic.AtomicLong(0)
        val engine = ScriptedEngine(mapOf("A" to listOf("ok"))).apply { gates["A"] = CompletableDeferred() }
        val (m, _) = manager(FakeLinks(listOf(link("A"))), engine, space = { room.get() })
        assertFalse(m.resting.value, "there is nothing to do")
        val id = m.enqueueBlocking().id
        m.await(id) { it.error != null }
        runBlocking { withTimeout(5_000) { m.resting.first { it } } }
        room.set(Long.MAX_VALUE)
        m.refresh()
        runBlocking { withTimeout(5_000) { m.resting.first { !it } } }
        engine.gates["A"]!!.complete(Unit)
        m.await(id) { it.status == "done" }
        assertFalse(m.resting.value)
    }
}
