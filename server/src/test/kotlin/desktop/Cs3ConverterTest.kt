package desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.plugins.BasePlugin
import desktop.plugins.Cs3Converter
import desktop.plugins.LinkageCheck
import desktop.plugins.JarPluginLoader
import desktop.plugins.OversizedMethods
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import java.io.File
import java.io.IOException
import java.net.URLClassLoader
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Cs3ConverterTest {
    /** KissKH v2 from the extensions repo's builds branch: published as a .cs3 only (it isn't `isCrossPlatform`). */
    private val cs3 = File(javaClass.classLoader.getResource("KissKH.cs3")!!.toURI())

    @Test
    fun convertedPluginLinksLoadsAndRegistersItsProvider() {
        val jar = File(createTempDirectory().toFile(), "KissKH.jar")
        Cs3Converter.convert(cs3, jar)
        assertLoads(jar)
    }

    /** As for a method over the JVM's limit, which takes a plugin too big to keep here: a low one stands in. */
    @Test
    fun classesWithShrunkMethodsStillLinkAndLoad() {
        val dir = createTempDirectory().toFile()
        val whole = File(dir, "whole.jar")
        val jar = File(dir, "shrunk.jar")
        Cs3Converter.convertHere(cs3, whole)
        Cs3Converter.convertHere(cs3, jar, methodLimit = 1000)

        fun classes(file: File) = ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".class") }.associate { it.name to zip.getInputStream(it).readBytes() }
        }
        val before = classes(whole)
        val after = classes(jar)
        assertEquals(before.keys, after.keys)
        // Not the size of the classes: their stack maps can grow, and dex2jar's output varies by a few bytes from run to run.
        val long = before.flatMap { (name, bytes) -> OversizedMethods.find(bytes, 1000).map { name to it } }
        fun instructions(classes: Map<String, ByteArray>) = long.sumOf { (name, method) ->
            val node = ClassNode().also { ClassReader(classes.getValue(name)).accept(it, 0) }
            node.methods.first { (it.name to it.desc) == method }.instructions.count { it.opcode >= 0 }
        }
        val had = instructions(before)
        val has = instructions(after)
        assertTrue(has < had, "the long methods were shrunk: $had instructions, then $has")
        URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader).use { loader ->
            // Initializing a class has the JVM verify it.
            after.keys.forEach { Class.forName(it.removeSuffix(".class").replace('/', '.'), true, loader) }
        }
        assertLoads(jar)
    }

    @Test
    fun aFailedConversionLeavesNoJar() {
        val dir = createTempDirectory().toFile()
        val bad = File(dir, "bad.cs3").apply { writeText("not a zip") }
        assertFailsWith<IOException> { Cs3Converter.convert(bad, File(dir, "bad.jar")) }
        assertEquals(listOf("bad.cs3"), dir.list()!!.toList())
    }

    /** A reconversion writes over the jar the installed plugin runs from. */
    @Test
    fun aFailedConversionKeepsTheJarItWouldReplace() {
        val dir = createTempDirectory().toFile()
        val bad = File(dir, "bad.cs3").apply { writeText("not a zip") }
        val jar = File(dir, "plugin.jar").apply { writeText("the working one") }
        assertFailsWith<IOException> { Cs3Converter.convert(bad, jar) }
        assertEquals("the working one", jar.readText())
        assertEquals(listOf("bad.cs3", "plugin.jar"), dir.list()!!.sorted())
    }

    private fun assertLoads(jar: File) {
        ZipFile(jar).use { zip -> assertNotNull(zip.getEntry("manifest.json"), "the manifest is carried over") }

        assertEquals("com.nropvox.KissKHPlugin", JarPluginLoader.findEntryClass(jar), "from the manifest")
        val entry = JarPluginLoader.findEntryClass(jar)!!
        URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader).use { loader ->
            assertEquals(emptyList(), LinkageCheck.check(jar, loader))
            val plugin = loader.loadClass(entry).getDeclaredConstructor().newInstance() as BasePlugin
            plugin.filename = jar.absolutePath
            plugin.load()
            val apis = APIHolder.allProviders.filter { it.sourcePlugin == jar.absolutePath }
            assertTrue(apis.any { it.name.contains("KissKH", ignoreCase = true) }, apis.map { it.name }.toString())
            apis.forEach(APIHolder.allProviders::remove)
        }
    }
}
