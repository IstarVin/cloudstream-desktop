package desktop

import desktop.download.ToolLedger
import desktop.download.runTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolLedgerTest {
    private val ledger = File(createTempDirectory().toFile(), "tools.txt")
    private val started = mutableListOf<Process>()

    init { ToolLedger.file = ledger }

    @AfterTest
    fun cleanup() {
        ToolLedger.file = null
        started.forEach { it.descendants().forEach { d -> d.destroyForcibly() }; it.destroyForcibly() }
    }

    private fun unix() = assumeTrue(File("/bin/sh").exists() && ProcessBuilder("sleep", "0").runCatching { start().waitFor() == 0 }.getOrDefault(false), "needs sh and sleep")

    private fun spawn(vararg cmd: String) = ProcessBuilder(*cmd).start().also { started += it }

    private fun startOf(p: Process) = p.info().startInstant().get().toEpochMilli()

    @Test
    fun killsARecordedToolAndItsChildrenOnlyWhenTheStartTimeMatches() {
        unix()
        val parent = spawn("sh", "-c", "sleep 120 & wait")
        val reused = spawn("sleep", "120")
        // Wait for sh to fork its child.
        withTimeoutPoll { parent.descendants().findAny().isPresent }
        val child = parent.descendants().findFirst().get()
        // `reused` stands for an unrelated process that got a recorded pid: the start time differs, so it must survive.
        ledger.writeText("${parent.pid()} ${startOf(parent)}\n${reused.pid()} ${startOf(reused) - 5000}\nnot a record\n\n12 x\n")
        assertEquals(1, ToolLedger.reapOrphans())
        assertTrue(parent.waitFor(10, TimeUnit.SECONDS), "recorded tool stopped")
        assertTrue(withTimeoutPoll { !child.isAlive }, "its child stopped too")
        assertTrue(reused.isAlive, "a process whose start time differs is left alone")
        assertFalse(ledger.exists(), "records are cleared")
    }

    @Test
    fun aMissingOrCorruptFileIsIgnored() {
        assertEquals(0, ToolLedger.reapOrphans())
        ledger.writeBytes(byteArrayOf(0, -1, 7, 10, 99))
        assertEquals(0, ToolLedger.reapOrphans())
        assertFalse(ledger.exists())
    }

    @Test
    fun runToolRecordsTheProcessWhileItRunsAndForgetsItAfter() {
        unix()
        runBlocking {
            val job = launch(Dispatchers.Default) { runTool(listOf("sleep", "120")) }
            assertTrue(withTimeoutPoll { ledger.isFile && ledger.readText().isNotBlank() }, "recorded while running")
            val pid = ledger.readText().trim().split(' ')[0].toLong()
            assertTrue(ProcessHandle.of(pid).isPresent)
            job.cancelAndJoin()
            assertFalse(ledger.exists(), "removed on exit")
            assertTrue(withTimeoutPoll { !ProcessHandle.of(pid).map { it.isAlive }.orElse(false) })
        }
    }

    @Test
    fun aStoppedToolIsOnlyOverWhenItsLastLineIsDealtWith() {
        unix()
        val (begun, done) = AtomicBoolean() to AtomicBoolean()
        runBlocking {
            val job = launch(Dispatchers.Default) {
                runTool(listOf("sh", "-c", "echo line; exec sleep 120")) { begun.set(true); Thread.sleep(300); done.set(true) }
            }
            assertTrue(withTimeoutPoll { begun.get() })
            job.cancelAndJoin()
        }
        assertTrue(done.get(), "the caller cleans up by what the tool has said")
    }

    @Test
    fun anOrphanedChildOfACrashedToolIsReapedToo() {
        unix()
        val parent = spawn("sh", "-c", "sleep 120 & wait")
        withTimeoutPoll { parent.descendants().findAny().isPresent }
        val child = parent.descendants().findFirst().get()
        ToolLedger.add(parent)
        ToolLedger.track(parent)
        val recorded = ledger.readText()
        assertTrue(recorded.lines().any { it.startsWith("${child.pid()} ") }, "the child is recorded: $recorded")
        // The server "crashes": the tool dies, its child is re-parented and survives, and the ledger file is all that is left.
        parent.destroyForcibly().waitFor()
        assertTrue(child.isAlive, "the orphan outlives its parent")
        ToolLedger.remove(parent)
        assertFalse(ledger.exists(), "remove forgets the child's record too")
        ledger.writeText(recorded)
        assertEquals(1, ToolLedger.reapOrphans())
        assertTrue(withTimeoutPoll { !child.isAlive }, "the orphaned child is stopped")
        assertFalse(ledger.exists())
    }

    @Test
    fun aToolStartedBeforeTheOrphansAreReapedDoesNotHideThem() {
        unix()
        val orphan = spawn("sleep", "120")
        ledger.writeText("${orphan.pid()} ${startOf(orphan)}\n")
        ToolLedger.file = ledger // a server starting with what the last one left
        // Looking up a tool's version is the first thing that runs, and may well be before the reaping.
        runBlocking { runTool(listOf("true")) }
        val mine = spawn("sleep", "120")
        ToolLedger.add(mine)
        assertEquals(1, ToolLedger.reapOrphans())
        assertTrue(orphan.waitFor(10, TimeUnit.SECONDS), "the orphan is stopped")
        assertTrue(mine.isAlive, "this server's own tool is left alone")
        assertEquals("${mine.pid()}", ledger.readText().trim().substringBefore(' '))
        ToolLedger.remove(mine)
        assertFalse(ledger.exists())
    }

    @Test
    fun trackIgnoresAToolThatWasNeverRecordedOrIsAlreadyRemoved() {
        unix()
        val parent = spawn("sh", "-c", "sleep 120 & wait")
        withTimeoutPoll { parent.descendants().findAny().isPresent }
        ToolLedger.track(parent)
        assertFalse(ledger.exists())
        ToolLedger.add(parent)
        ToolLedger.remove(parent)
        ToolLedger.track(parent)
        assertFalse(ledger.exists())
    }

    private fun withTimeoutPoll(cond: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < end) { if (cond()) return true; Thread.sleep(25) }
        return false
    }
}
