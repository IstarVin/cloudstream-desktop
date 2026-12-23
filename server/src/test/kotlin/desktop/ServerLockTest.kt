package desktop

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Takes the lock on `args[0]`, says so, and holds it until its input closes: the other server in [ServerLockTest]. */
object ServerLockHolder {
    @JvmStatic
    fun main(args: Array<String>) {
        val lock = ServerLock.acquire(File(args[0]), waitMs = 0)
        println(if (lock != null) "locked" else "busy")
        System.`in`.read()
        lock?.close()
    }
}

class ServerLockTest {
    private val file = File(createTempDirectory().toFile(), "server.lock")

    @Test
    fun aSecondServerIsRefusedWhileTheFirstRuns() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val other = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), ServerLockHolder::class.java.name, file.path)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            // Logging may share the output, so look for the line rather than taking the first.
            assertEquals("locked", other.inputStream.bufferedReader().lineSequence().first { it == "locked" || it == "busy" })
            assertNull(ServerLock.acquire(file, waitMs = 300))
            // Killed, not closed: the lock goes with the process.
            other.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
            assertNotNull(ServerLock.acquire(file, waitMs = 0)).close()
        } finally {
            other.destroyForcibly()
        }
    }

    @Test
    fun waitsForAServerThatIsShuttingDown() {
        val first = assertNotNull(ServerLock.acquire(file, waitMs = 0))
        thread { Thread.sleep(400); first.close() }
        assertNotNull(ServerLock.acquire(file, waitMs = 10_000)).close()
    }

    @Test
    fun carriesOnWhereTheFileCannotBeLocked() {
        // A lock file that can't be opened fails with the same IOException as a file system without locks.
        assertNotNull(ServerLock.acquire(File(file.parentFile, "missing/server.lock"), waitMs = 0)).close()
    }
}
