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
import desktop.download.resumable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the queue does when a link, the network or the disk lets it down: what it keeps, when it tries again by itself, and when it gives up. */
class DownloadRecoveryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Database(File(createTempDirectory().toFile(), "dl.db"))
    private val store = DownloadStore(db)
    private val root = createTempDirectory().toFile()
    private val showDir = File(root, "TVSeries/Show")

    @AfterTest
    fun stop() = scope.cancel()

    /** Whether the database can be written: it is on the disk the downloads fill, as a rule. */
    private fun writable(yes: Boolean) = db.update("PRAGMA query_only = ${if (yes) "OFF" else "ON"}")

    /** Offers a link per entry of [offered]: its name, or `name@host` when two hosts share one. */
    private class Links(@Volatile var offered: List<String>) : DownloadLinks {
        constructor(vararg names: String) : this(names.toList())

        /** What each [resolve] was asked: whether to load the links again. */
        val fresh = CopyOnWriteArrayList<Boolean>()
        @Volatile var siteDown = false
        @Volatile var titleGone = false
        @Volatile var hangs = false
        var type = "VIDEO"
        var subtitles: List<SubtitleCandidate> = emptyList()

        override suspend fun ready() {}
        override suspend fun describe(provider: String, url: String, data: String, showNsfw: Boolean): DownloadRow {
            if (titleGone) throw desktop.api.NotFound("Prov isn't loaded")
            return DownloadRow(provider = provider, url = url, data = data, title = "Show", type = "Anime", season = 1, episode = 2, episodeName = data, dub = "Dubbed")
                .copy(type = "TvSeries")
        }
        override fun pinned(linkId: String) = Triple(linkId, linkId, 1080)
        override suspend fun resolve(row: DownloadRow, fresh: Boolean): Resolved {
            this.fresh += fresh
            if (hangs) awaitCancellation()
            if (siteDown) return Resolved(emptyList(), error = "Prov's site can't be reached", unreachable = true)
            return Resolved(offered.map { o ->
                Candidate(o.substringBefore('@'), o.substringBefore('@'), 1080, type, prepare = { "https://cdn.example/$o" to emptyMap() }, host = o.substringAfter('@', ""))
            }, subtitles)
        }
    }

    /** One run of the fake tool for [link]; [had] is what an earlier run left it to go on from. */
    private class Run(val link: String, val had: Long, private val req: EngineRequest, private val onProgress: (ToolProgress) -> Unit) {
        /** Fetches [bytes] more, kept for the next run. */
        fun fetch(bytes: Int, total: Long = 0) {
            File(req.dir, "${req.baseName}.mp4.part-Frag${req.dir.list()!!.size}").writeBytes(ByteArray(bytes))
            report(bytes.toLong(), total)
        }
        fun report(bytes: Long, total: Long) = onProgress(ToolProgress(had + bytes, total, 1, null))
        fun done(): Outcome = Outcome.Success(File(req.dir, "${req.baseName}.mp4").also { it.writeText("the video of $link") })
        val files get() = req.dir.list()!!.toList()
    }

    /** A tool that does what [play] says and remembers each run as (link, bytes it went on from). */
    private class Tool(private val play: suspend Run.(n: Int) -> Outcome) : DownloadEngine {
        val runs = CopyOnWriteArrayList<Pair<String, Long>>()
        override suspend fun download(req: EngineRequest, onProgress: (ToolProgress) -> Unit): Outcome {
            val run = Run(req.url.substringAfterLast('/'), resumable(req.dir, req.baseName), req, onProgress)
            runs += run.link to run.had
            return run.play(runs.size)
        }
    }

    private fun manager(
        links: DownloadLinks, tool: DownloadEngine, waits: List<Long> = emptyList(), linkAgeMs: Long = 60_000, resolveTimeoutMs: Long = 60_000,
        subtitles: Boolean = false, checkMs: Long = 60_000, hold: () -> String? = { null }, space: (File) -> Long? = { null },
    ) = DownloadManager(scope, store, links, root, { tool }, ToolPartials, { 2 }, { 4 }, { subtitles }, retryDelaysMs = waits, linkAgeMs = linkAgeMs,
        resolveTimeoutMs = resolveTimeoutMs, checkMs = checkMs, hold = hold, space = space).also { it.start() }

    private fun DownloadManager.ask(data: String = "ep2", linkId: String? = null, replace: Boolean = false) =
        runBlocking { enqueue("Prov", "https://site.example/show", data, linkId, showNsfw = false, replace = replace) }

    private fun DownloadManager.await(id: Long, what: String, predicate: (DownloadDto) -> Boolean): DownloadDto = runBlocking {
        var last: DownloadDto? = null
        try {
            withTimeout(10_000) {
                while (true) {
                    last = items.value.firstOrNull { it.id == id }
                    last?.takeIf(predicate)?.let { return@withTimeout it }
                    delay(5)
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            error("Never $what; last: $last")
        }
    }

    private fun DownloadManager.await(id: Long, status: String) = await(id, status) { it.status == status }
    private fun DownloadManager.awaitWaiting(id: Long) = await(id, "waiting to try again") { it.status == DownloadRow.PENDING && it.error != null }

    private fun <T> eventually(what: String, block: () -> T?): T = runBlocking {
        withTimeout(10_000) { while (true) { block()?.let { return@withTimeout it }; delay(5) }; @Suppress("UNREACHABLE_CODE") error(what) }
    }

    private val refused = Outcome.Failed("403")
    private val outage = Outcome.Failed("The host stopped answering", transient = true)

    // ---- what is kept -------------------------------------------------------------------------------------------

    @Test
    fun theLinkThatGotFurthestKeepsItsFilesWhenEveryLinkFails() {
        val tool = Tool { n ->
            when (n) { 1 -> { fetch(500); refused }; 2 -> { fetch(100); refused }; 3 -> refused; else -> done() }
        }
        val m = manager(Links("A", "B", "C"), tool)
        val d = m.ask()
        val failed = m.await(d.id, DownloadRow.FAILED)
        assertEquals(listOf("A" to 0L, "B" to 0L, "C" to 0L), tool.runs)
        // The row says what it has, since the clients drop a failed row without asking when that is nothing.
        assertEquals("A" to 500L, failed.source to failed.bytesDone)
        // Hours of A's work aren't lost because a dead link was tried after it.
        runBlocking { m.resume(d.id) }
        m.await(d.id, DownloadRow.DONE)
        assertEquals("A" to 500L, tool.runs.last())
    }

    @Test
    fun aLinkNeverGoesOnFromAnothersFiles() {
        // A source that lists two hosts by the same name: the second would complete the first one's file with its own bytes.
        val tool = Tool { n -> if (n == 1) { fetch(500); refused } else done() }
        val m = manager(Links("Same@one", "Same@two"), tool)
        val d = m.ask()
        m.await(d.id, DownloadRow.DONE)
        assertEquals(listOf("Same@one" to 0L, "Same@two" to 0L), tool.runs)
        assertEquals("the video of Same@two", File(store.get(d.id)!!.filePath!!).readText())
    }

    @Test
    fun aLinkIsFoundAgainInAnotherOrder() {
        // Which of the hosts of a source answers first differs from one time to the next.
        val tool = Tool { n -> if (n == 1) { fetch(500); awaitCancellation() } else done() }
        val links = Links("Same@one", "Same@two", "Same@two")
        val m = manager(links, tool)
        val d = m.ask()
        eventually("a partial file") { showDir.listFiles()?.firstOrNull()?.listFiles()?.firstOrNull()?.takeIf { it.length() == 500L } }
        runBlocking { m.pause(d.id) }
        links.offered = listOf("Same@two", "Same@two", "Same@one")
        runBlocking { m.resume(d.id) }
        m.await(d.id, DownloadRow.DONE)
        assertEquals(listOf("Same@one" to 0L, "Same@one" to 500L), tool.runs)
    }

    @Test
    fun anUnfinishedVideoIsNotSeenBesideTheFinishedOnes() {
        val tool = Tool { n -> if (n == 1) { fetch(500); awaitCancellation() } else done() }
        val m = manager(Links("A"), tool)
        val d = m.ask()
        eventually("a partial file") { showDir.listFiles()?.firstOrNull()?.listFiles()?.firstOrNull() }
        assertTrue(showDir.list()!!.all { it.startsWith(".") }, "a media library would pick up half a video: ${showDir.list()!!.toList()}")
        runBlocking { m.pause(d.id); m.resume(d.id) }
        m.await(d.id, DownloadRow.DONE)
        assertEquals(listOf("Season 1 Episode 2 - ep2.mp4"), showDir.list()!!.toList())
    }

    @Test
    fun aWellAdvancedLinkIsLoadedAgainBeforeItIsGivenUp() {
        val links = Links("A", "B")
        val tool = Tool { n -> if (n == 1) { fetch(2 shl 20); refused } else done() }
        val m = manager(links, tool, linkAgeMs = 0)
        val d = m.ask()
        m.await(d.id, DownloadRow.DONE)
        // Hosts sign their links for a few hours only, so it may just have expired: the fresh one goes on where it stopped.
        assertEquals(listOf(false, true), links.fresh)
        assertEquals(listOf("A" to 0L, "A" to (2L shl 20)), tool.runs)
    }

    @Test
    fun aFileThatOutlivesSeveralLinksIsFinished() {
        // Each link gets 2 MiB further and is then refused: a large file on a slow line, from a host that signs its links for an hour.
        val links = Links("A", "B")
        val tool = Tool { n -> if (n < 4) { fetch(2 shl 20); refused } else done() }
        val m = manager(links, tool, linkAgeMs = 0)
        m.await(m.ask().id, DownloadRow.DONE)
        assertEquals(listOf("A" to 0L, "A" to (2L shl 20), "A" to (4L shl 20), "A" to (6L shl 20)), tool.runs)
        assertEquals(listOf(false, true, true, true), links.fresh)
    }

    @Test
    fun aFreshLinkThatGetsNoFurtherIsGivenUp() {
        val links = Links("A")
        val tool = Tool { n -> if (n == 1) fetch(2 shl 20); refused }
        val m = manager(links, tool, linkAgeMs = 0)
        m.await(m.ask().id, DownloadRow.FAILED)
        assertEquals(listOf("A" to 0L, "A" to (2L shl 20)), tool.runs)
        assertEquals(listOf(false, true), links.fresh)
    }

    @Test
    fun aLinkThatIsNoLongerOfferedLeavesTheRestToBeTried() {
        val links = Links("A", "B")
        val tool = Tool { n -> if (n == 1) { fetch(2 shl 20); links.offered = listOf("B", "C"); refused } else if (link == "C") done() else refused }
        val m = manager(links, tool, linkAgeMs = 0)
        m.await(m.ask().id, DownloadRow.DONE)
        assertEquals(listOf("A", "B", "C"), tool.runs.map { it.first })
    }

    @Test
    fun aRowThatGoesOnGetsFreshLinks() {
        val links = Links("A")
        val tool = Tool { n -> if (n == 1) refused else done() }
        val m = manager(links, tool)
        val d = m.ask()
        m.await(d.id, DownloadRow.FAILED)
        runBlocking { m.resume(d.id) }
        m.await(d.id, DownloadRow.DONE)
        assertEquals(listOf(false, true), links.fresh, "the ones it failed with are remembered for minutes")
    }

    // ---- trying again by itself ---------------------------------------------------------------------------------

    @Test
    fun anOutageMakesARowWaitInsteadOfFail() {
        val tool = Tool { n -> if (n == 1) outage else done() }
        val m = manager(Links("A"), tool, waits = listOf(400))
        val d = m.ask()
        assertEquals("The host stopped answering", m.awaitWaiting(d.id).error, "says what it waits for")
        assertNull(m.await(d.id, DownloadRow.DONE).error)
        assertEquals(2, tool.runs.size)
    }

    @Test
    fun aRowThatNeverGetsAnywhereFailsInTheEnd() {
        val tool = Tool { outage }
        val m = manager(Links("A"), tool, waits = listOf(20, 20))
        val d = m.ask()
        assertEquals("The host stopped answering", m.await(d.id, DownloadRow.FAILED).error)
        assertEquals(3, tool.runs.size)
        // Asked for again, it has all its tries again.
        runBlocking { m.resume(d.id) }
        eventually("three more tries") { true.takeIf { tool.runs.size == 6 } }
        m.await(d.id, DownloadRow.FAILED)
    }

    @Test
    fun aRowThatGetsFurtherEachTimeKeepsTrying() {
        val tool = Tool { n -> fetch(100); if (n < 5) outage else done() }
        val m = manager(Links("A"), tool, waits = listOf(20))
        m.await(m.ask().id, DownloadRow.DONE)
        assertEquals(listOf(0L, 100L, 200L, 300L, 400L), tool.runs.map { it.second })
    }

    @Test
    fun aRowStuckInOnePlaceFailsInTheEndWhateverStopsIt() {
        // By turns the host drops it at the same byte and the provider's site is down, when there is nothing to measure.
        val links = Links("A")
        val tool = Tool { if (had == 0L) fetch(100); links.siteDown = true; outage }
        val m = manager(links, tool, waits = List(5) { 20 })
        val d = m.ask()
        runBlocking {
            withTimeout(10_000) {
                while (store.get(d.id)!!.status != DownloadRow.FAILED) {
                    if (store.get(d.id)!!.error == "No links: Prov's site can't be reached") links.siteDown = false
                    delay(2)
                }
            }
        }
        assertEquals(6, links.fresh.size, "the first try and one after each wait")
    }

    @Test
    fun aHostThatRefusesFailsAtOnce() {
        val tool = Tool { refused }
        val m = manager(Links("A", "B"), tool, waits = listOf(20, 20))
        val d = m.ask()
        m.await(d.id, DownloadRow.FAILED)
        assertEquals(listOf("A", "B"), tool.runs.map { it.first })
    }

    @Test
    fun oneHostThatMayComeBackIsEnoughToWait() {
        // The last link's refusal says nothing about the first one's outage.
        val tool = Tool { n -> when (n) { 1 -> outage; 2 -> refused; else -> done() } }
        val m = manager(Links("A", "B"), tool, waits = listOf(20))
        m.await(m.ask().id, DownloadRow.DONE)
        assertEquals(listOf("A", "B", "B"), tool.runs.map { it.first })
    }

    @Test
    fun aProviderThatIsDownDoesNotEmptyTheQueue() {
        val links = Links("A").apply { siteDown = true }
        val m = manager(links, Tool { done() }, waits = listOf(300, 300))
        val ids = listOf("ep1", "ep2", "ep3").map { m.ask(it).id }
        ids.forEach { assertEquals("No links: Prov's site can't be reached", m.awaitWaiting(it).error) }
        links.siteDown = false
        ids.forEach { m.await(it, DownloadRow.DONE) }
    }

    @Test
    fun aProviderThatHangsIsTriedAgainToo() {
        val links = Links("A").apply { hangs = true }
        val m = manager(links, Tool { done() }, waits = listOf(200), resolveTimeoutMs = 100)
        val d = m.ask()
        assertEquals("Timed out loading the links", m.awaitWaiting(d.id).error)
        links.hangs = false
        m.await(d.id, DownloadRow.DONE)
    }

    @Test
    fun aWaitingRowCanBeStartedPausedStoppedAndDeleted() {
        val tool = Tool { fetch(100); outage }
        val m = manager(Links("A"), tool, waits = List(10) { 60_000L })
        val d = m.ask()
        m.awaitWaiting(d.id)
        assertEquals(1, tool.runs.size)

        runBlocking { m.resume(d.id) }
        eventually("a second run at once") { true.takeIf { tool.runs.size == 2 } }
        m.awaitWaiting(d.id)
        assertEquals("A" to 100L, tool.runs.last())
        m.ask()
        eventually("a third run, by asking for it again") { true.takeIf { tool.runs.size == 3 } }
        m.awaitWaiting(d.id)

        runBlocking { m.pause(d.id) }
        assertNull(m.await(d.id, DownloadRow.PAUSED).error, "it doesn't wait for anything but the user")
        assertTrue(showDir.isDirectory, "and keeps its files")
        assertEquals(1, runBlocking { m.bulk(DownloadManager.RESUME, listOf(d.id)) })
        eventually("a fourth run") { true.takeIf { tool.runs.size == 4 } }
        m.awaitWaiting(d.id)

        runBlocking { m.cancel(d.id) }
        m.await(d.id, DownloadRow.STOPPED)
        assertFalse(showDir.exists(), "stopping deletes what it had")
        runBlocking { m.resume(d.id) }
        m.awaitWaiting(d.id)
        runBlocking { m.delete(d.id, files = false) }
        assertFalse(showDir.exists())
        assertEquals(emptyList(), store.all())
    }

    @Test
    fun anotherRowRunsWhileOneWaits() {
        val tool = Tool { if (link == "A") outage else done() }
        val links = Links("A")
        val m = manager(links, tool, waits = listOf(60_000))
        val stuck = m.ask("ep1")
        m.awaitWaiting(stuck.id)
        links.offered = listOf("B")
        m.await(m.ask("ep2").id, DownloadRow.DONE)
        assertEquals(DownloadRow.PENDING, m.items.value.first { it.id == stuck.id }.status)
    }

    // ---- the disk -----------------------------------------------------------------------------------------------

    @Test
    fun aFullDiskHoldsTheQueueUntilThereIsRoom() {
        var free = 10L shl 20
        val tool = Tool { done() }
        val m = manager(Links("A"), tool, space = { free })
        val d = m.ask()
        assertEquals("Not enough disk space", m.awaitWaiting(d.id).error)
        assertEquals(emptyList(), tool.runs)
        free = 10L shl 30
        m.refresh()
        assertNull(m.await(d.id, DownloadRow.DONE).error)
    }

    @Test
    fun aDatabaseThatCannotBeWrittenHoldsTheQueueUpNoLongerThanThat() {
        val tool = Tool { n -> if (n == 1) { fetch(100); writable(false); outage } else done() }
        val m = manager(Links("A"), tool, waits = listOf(20), checkMs = 50)
        val d = m.ask()
        // Its end couldn't be written down, but it doesn't look as if it was still running.
        m.await(d.id, "waiting") { it.status == DownloadRow.PENDING && tool.runs.size == 1 }
        assertEquals(DownloadRow.DOWNLOADING, store.get(d.id)!!.status)
        Thread.sleep(200)
        assertEquals(1, tool.runs.size, "nothing starts that can't be recorded")
        writable(true)
        m.await(d.id, DownloadRow.DONE)
        assertEquals(100L, tool.runs.last().second)
    }

    @Test
    fun aVideoWhoseEndCannotBeRecordedIsNotDownloadedTwice() {
        // Only that fails, as it does when the video's last bytes took the last room there was.
        db.update("CREATE TRIGGER full BEFORE UPDATE ON downloads WHEN NEW.status = 'done' BEGIN SELECT RAISE(FAIL, 'database or disk is full'); END")
        val found = CopyOnWriteArrayList<List<String>>()
        val tool = Tool { found += files; done() }
        val m = manager(Links("A"), tool, waits = List(100) { 20L })
        val d = m.ask()
        assertEquals("The server's database can't be written", m.awaitWaiting(d.id).error)
        db.update("DROP TRIGGER full")
        val name = m.await(d.id, DownloadRow.DONE).fileName
        assertEquals("Season 1 Episode 2 - ep2.mp4", name)
        assertEquals(listOf(name), showDir.list()!!.toList())
        assertTrue(found.size > 1 && found.drop(1).all { it.single().endsWith(".mp4") }, "the next run finds the video: $found")
    }

    @Test
    fun aServerStartedOnAFullDiskGoesOnOnceThereIsRoom() {
        val row = store.insert(DownloadRow(provider = "Prov", url = "https://site.example/show", data = "ep2", title = "Show", type = "TvSeries"))
        store.modify(row.id) { it.copy(status = DownloadRow.DOWNLOADING) }
        writable(false)
        val tool = Tool { done() }
        val m = manager(Links("A"), tool, checkMs = 50)
        // It was running when the server was stopped, and now it waits.
        assertEquals(DownloadRow.PENDING, m.items.value.single().status)
        Thread.sleep(200)
        writable(true)
        m.await(row.id, DownloadRow.DONE)
        assertEquals(1, tool.runs.size)
    }

    @Test
    fun aFileThatCannotFitIsStoppedBeforeItFillsTheDisk() {
        val tool = Tool { report(1_000_000_000, 10_000_000_000); awaitCancellation() }
        val m = manager(Links("A", "B"), tool, space = { 2_000_000_000 })
        val d = m.ask()
        assertEquals("Not enough disk space: 9.0 GB to go, 2.0 GB free", m.await(d.id, DownloadRow.FAILED).error)
        assertEquals(listOf("A"), tool.runs.map { it.first }, "another link's file is as big")
    }

    @Test
    fun aStreamThatCannotFitIsStoppedBeforeTheDiskIsFull() {
        var free = 500L shl 20
        var allowed = 0
        val tool = Tool { n ->
            if (n > 1) return@Tool done()
            // The size of a stream is a guess, so with room left it goes on whatever that says.
            fetch(1000, 10L shl 30)
            delay(30)
            allowed++
            // And with little room, as long as the rest fits.
            free = 40L shl 20
            report(1000, 10L shl 20)
            delay(30)
            allowed++
            report(1000, 10L shl 30)
            awaitCancellation()
        }
        val m = manager(Links("A").also { it.type = "M3U8" }, tool, waits = listOf(20), checkMs = 20, space = { free })
        val d = m.ask()
        assertEquals("Not enough disk space", m.awaitWaiting(d.id).error)
        assertEquals(2, allowed)
        free = 500L shl 20
        m.await(d.id, DownloadRow.DONE)
        assertEquals(listOf("A" to 0L, "A" to 1000L), tool.runs)
    }

    @Test
    fun theFilesOfALinkThatFailedMakeRoomForTheNext() {
        val tool = Tool {
            if (link == "A") { fetch(1000); refused }
            else if (files.isNotEmpty()) Outcome.NoSpace()
            else done()
        }
        val m = manager(Links("A", "B"), tool)
        m.await(m.ask().id, DownloadRow.DONE)
        assertEquals(listOf("A", "B", "B"), tool.runs.map { it.first })
    }

    // ---- finished downloads -------------------------------------------------------------------------------------

    @Test
    fun aFinishedDownloadWhoseFileIsGoneSaysSoAndCanBeHadAgain() {
        val m = manager(Links("A"), Tool { done() })
        val d = m.ask()
        assertFalse(m.await(d.id, DownloadRow.DONE).missing)
        assertEquals("Dubbed", m.items.value.single().dub)
        assertTrue(File(store.get(d.id)!!.filePath!!).delete())
        // The look is taken at most every few seconds, whoever asks.
        eventually("the file to be missed") { m.checkFiles(); m.items.value.single().takeIf { it.missing } }
        assertEquals(DownloadRow.PENDING, m.ask().status)
        assertFalse(m.await(d.id, "done again") { it.status == DownloadRow.DONE }.missing)
        assertTrue(File(store.get(d.id)!!.filePath!!).isFile)
    }

    @Test
    fun aDownloadIsNotLostWhenItsProviderIsGone() {
        val links = Links("A")
        val m = manager(links, Tool { done() })
        val d = m.ask()
        m.await(d.id, DownloadRow.DONE)
        val video = File(store.get(d.id)!!.filePath!!)
        links.titleGone = true
        // Asking for what is there already needs no provider; replacing it does, and must not delete it first.
        assertEquals(d.id, m.ask().id)
        assertFailsWith<desktop.api.NotFound> { m.ask(replace = true) }
        assertFailsWith<desktop.api.NotFound> { m.ask("ep3") }
        assertTrue(video.isFile)
        assertEquals(DownloadRow.DONE, store.get(d.id)!!.status)
    }

    @Test
    fun savedSubtitlesAreFoundWithTheVideo() {
        val links = Links("A").apply {
            subtitles = listOf(SubtitleCandidate("English (Dulo)") { "vtt" to "WEBVTT".toByteArray() }, SubtitleCandidate("English") { error("expired") })
        }
        val m = manager(links, Tool { done() }, subtitles = true)
        val d = m.ask()
        m.await(d.id, DownloadRow.DONE)
        val (label, file) = eventually("the subtitle") { m.subtitles(store.get(d.id)!!).singleOrNull() }
        assertEquals("English (Dulo)", label)
        assertEquals("WEBVTT", file.read().reader().readText())
        runBlocking { m.delete(d.id, files = true) }
        assertFalse(showDir.exists())
    }

    @Test
    fun pausingOrStoppingAFinishedRowLeavesItsSubtitlesAlone() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val links = Links("A").apply { subtitles = listOf(SubtitleCandidate("English") { gate.await(); "srt" to "1".toByteArray() }) }
        val m = manager(links, Tool { done() }, subtitles = true)
        val d = m.ask()
        m.await(d.id, DownloadRow.DONE)
        // Pressed just as the video finished. None of them waits for the subtitle, which is still on its way.
        runBlocking { withTimeout(5_000) { m.pause(d.id); m.cancel(d.id); m.resume(d.id) } }
        gate.complete(Unit)
        eventually("the subtitle") { m.subtitles(store.get(d.id)!!).singleOrNull() }
        assertEquals(DownloadRow.DONE, store.get(d.id)!!.status)
    }

    // ---- held from outside --------------------------------------------------------------------------------------

    @Test
    fun aHoldPutsWhatRunsBackAndLetsItGoOnAfterwards() {
        var why: String? = null
        val got = CompletableDeferred<Unit>()
        val tool = Tool { n -> if (n == 1) { fetch(500); got.complete(Unit); awaitCancellation() } else done() }
        val m = manager(Links("A"), tool, hold = { why })
        val d = m.ask()
        runBlocking { withTimeout(10_000) { got.await() } }
        why = "No Wi-Fi"
        m.refresh()
        assertEquals("No Wi-Fi", m.awaitWaiting(d.id).error)
        // What is asked for meanwhile waits as well.
        val other = m.ask("ep3")
        assertEquals("No Wi-Fi", m.awaitWaiting(other.id).error)
        assertEquals(1, tool.runs.size)
        why = null
        m.refresh()
        m.await(d.id, DownloadRow.DONE)
        m.await(other.id, DownloadRow.DONE)
        assertTrue("A" to 500L in tool.runs, "it goes on from what it had: ${tool.runs}")
    }

    @Test
    fun aRowPausedDuringAHoldStaysPaused() {
        var why: String? = null
        val tool = Tool { awaitCancellation() }
        val m = manager(Links("A"), tool, hold = { why })
        val d = m.ask()
        eventually("it runs") { tool.runs.firstOrNull() }
        why = "No Wi-Fi"
        m.refresh()
        m.awaitWaiting(d.id)
        runBlocking { m.pause(d.id) }
        why = null
        m.refresh()
        runBlocking { delay(200) }
        m.await(d.id, DownloadRow.PAUSED)
        assertEquals(1, tool.runs.size)
    }

    /** The outage is noticed by the download before the system tells of it. */
    @Test
    fun whatFailedBeforeTheHoldIsTriedAsSoonAsItEnds() {
        var why: String? = null
        val tool = Tool { n -> if (n == 1) { why = "No network"; outage } else done() }
        val m = manager(Links("A"), tool, waits = listOf(3_600_000), hold = { why })
        val d = m.ask()
        m.awaitWaiting(d.id)
        m.refresh()
        runBlocking { delay(100) }
        why = null
        m.refresh()
        m.await(d.id, DownloadRow.DONE)
    }

}
