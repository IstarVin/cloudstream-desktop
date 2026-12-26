package desktop

import desktop.plugins.Cs3Converter
import desktop.plugins.DesktopPackage
import desktop.plugins.JarPluginLoader
import desktop.plugins.RepoSource
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A repo plugin published only as a `.cs3`, through the desktop's real converter. The other repo rules are tested in `:core`. */
class RepoConversionTest {
    private val kissKh = javaClass.classLoader.getResource("KissKH.cs3")!!.readBytes()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val server = LocalServer { ex ->
        when (ex.requestURI.path) {
            "/repo.json" -> ex.respond(200, """{"name":"Test Repo","pluginLists":["plugins.json"]}""", "application/json")
            "/plugins.json" -> ex.respond(
                200,
                """[{"internalName":"KissKH","version":2,"url":"KissKH.cs3","fileHash":"sha256-${sha(kissKh)}","fileSize":${kissKh.size}}]""",
                "application/json",
            )
            "/KissKH.cs3" -> ex.respond(200, kissKh, "application/octet-stream")
            else -> ex.respond(404, "")
        }
    }
    private val dir: File = createTempDirectory().toFile()
    private fun source() = RepoSource("${server.url}/repo.json", dir, DesktopPackage)
    private fun jarFiles() = File(dir, "jars").walk().filter { it.isFile }.map { it.name }.sorted().toList()

    @AfterTest
    fun close() = server.close()

    @Test
    fun convertsACs3AndRedoesConversionsFromAnOlderConverter() = runBlocking {
        val repo = source()
        repo.refresh()
        repo.install("KissKH")
        val jar = repo.jar("KissKH")!!
        assertTrue(jar.name.endsWith("-converted.jar"), jar.name)
        assertNotNull(JarPluginLoader.findEntryClass(jar))
        assertTrue(repo.installed("KissKH")!!.current.converted)
        assertEquals(emptyList(), jarFiles().filter { it.endsWith(".cs3") }, "only the jar is kept")

        // As if an older converter had made it.
        val state = File(dir, "state.json")
        state.writeText(state.readText().replace("\"converter\":${Cs3Converter.VERSION}", "\"converter\":0"))
        val again = source()
        assertTrue(again.staleConversion("KissKH"))
        again.install("KissKH")
        assertEquals(Cs3Converter.VERSION, again.installed("KissKH")!!.current.converter)
        assertTrue(again.jar("KissKH")!!.exists())
        assertEquals(emptyList(), again.installed("KissKH")!!.previous, "a reconversion isn't a rollback target")
    }
}
