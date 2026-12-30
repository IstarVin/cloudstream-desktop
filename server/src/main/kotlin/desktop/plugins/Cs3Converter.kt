package desktop.plugins

import com.googlecode.d2j.Method
import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.dex.DexExceptionHandler
import com.googlecode.d2j.node.DexMethodNode
import com.sun.management.OperatingSystemMXBean
import org.objectweb.asm.MethodTooLargeException
import org.objectweb.asm.MethodVisitor
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.URI
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * Turns a `.cs3` (a zip of Android dex files and `manifest.json`) into a JVM jar with dex2jar, for plugins a repo
 * publishes no jar for. The result loads like a gradle-built jar; [LinkageCheck] and the JVM verifier still apply.
 * A method dex2jar can't translate fails the whole conversion: a plugin with a hole in it is worse than none.
 *
 * It runs in a JVM of its own. A big plugin needs gigabytes for a few tens of seconds (dex2jar's memory grows with the
 * square of a method's size), far over the server's heap, and that process gives it all back by ending.
 */
object Cs3Converter {
    /** Bump when the conversion changes, so installed conversions are redone. */
    const val VERSION = 2
    private val DEX = Regex("""classes\d*\.dex""")
    private const val FAILED = "convert-failed: "
    private const val OUT_OF_MEMORY_EXIT = 3
    private const val TIMEOUT_MINUTES = 10L
    /** The biggest plugin seen needs between 3 and 4 GB. Java grows into whatever it is allowed, so no more than this. */
    private const val MAX_HEAP_MB = 5120L

    /**
     * Converts [cs3] to [jar], one conversion at a time: each may take a large part of the machine's memory. A jar already
     * there stays until the new one is complete: a reconversion that fails leaves the plugin it replaces working.
     */
    @Synchronized
    fun convert(cs3: File, jar: File) {
        val log = File(jar.path + ".log")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val heapMb = heapMb()
        val process = ProcessBuilder(java, "-Xmx${heapMb}m", "-XX:+ExitOnOutOfMemoryError", Cs3Converter::class.java.name, cs3.path, jar.path).apply { environment()["CLASSPATH"] = System.getProperty("java.class.path") }
            .redirectErrorStream(true).redirectOutput(log).start()
        try {
            if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) throw IOException("Converting ${cs3.name} took over $TIMEOUT_MINUTES minutes")
            when (val exit = process.exitValue()) {
                0 -> Unit
                OUT_OF_MEMORY_EXIT -> throw IOException("Converting ${cs3.name} needs more than the $heapMb MB of memory it may take here")
                else -> throw IOException(
                    log.useLines { lines -> lines.lastOrNull { it.startsWith(FAILED) } }?.removePrefix(FAILED)
                        ?: "Converting ${cs3.name} failed (exit $exit)",
                )
            }
        } finally {
            process.destroyForcibly()
            log.delete()
            // A process that ran out of memory or time didn't get to remove its own.
            partOf(jar).delete()
        }
    }

    /** Half of the machine's (or the container's) memory, up to [MAX_HEAP_MB]. */
    private fun heapMb(): Long {
        val total = (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).totalMemorySize
        return minOf(total / 2 / (1024 * 1024), MAX_HEAP_MB)
    }

    /** The converting process: `<cs3> <jar>`. */
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            convertHere(File(args[0]), File(args[1]))
        } catch (e: Exception) {
            e.printStackTrace()
            println(FAILED + e.message?.replace('\n', ' '))
            exitProcess(1)
        }
        exitProcess(0)
    }

    /** [convert] in this JVM. Methods of more than [methodLimit] bytes are shrunk; [jar] is only there once complete. */
    internal fun convertHere(cs3: File, jar: File, methodLimit: Int = OversizedMethods.LIMIT) {
        val part = partOf(jar)
        part.delete()
        try {
            write(cs3, part, methodLimit)
            Files.move(part.toPath(), jar.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            part.delete()
        }
    }

    /** Where a conversion writes until it is complete. */
    private fun partOf(jar: File) = File(jar.path + ".part")

    private fun write(cs3: File, jar: File, methodLimit: Int) {
        val failures = mutableListOf<String>()
        // Classes with a method ASM wouldn't write; dex2jar's own ASM writes them anyway, broken.
        val tooLarge = mutableSetOf<String>()
        val handler = object : DexExceptionHandler {
            override fun handleFileException(e: Exception) {
                if (e is MethodTooLargeException) tooLarge += e.className
                else failures += "${e.javaClass.simpleName}: ${e.message}"
            }

            override fun handleMethodTranslateException(method: Method, node: DexMethodNode, mv: MethodVisitor, e: Exception) {
                if (e is MethodTooLargeException) tooLarge += e.className
                else failures += "${method.owner}.${method.name}: ${e.javaClass.simpleName}: ${e.message}"
            }
        }
        ZipFile(cs3).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val dexes = entries.filter { DEX.matches(it.name) }.sortedBy { it.name }
            if (dexes.isEmpty()) throw IOException("${cs3.name} has no classes.dex")
            FileSystems.newFileSystem(URI.create("jar:${jar.toURI()}"), mapOf("create" to "true")).use { fs ->
                for (dex in dexes) {
                    val bytes = zip.getInputStream(dex).use { it.readBytes() }
                    tooLarge.clear()
                    dex2jar(bytes).withExceptionHandler(handler).to(fs.getPath("/"))
                    shrink(fs, bytes, tooLarge, methodLimit)
                }
                // The manifest names the entry class, as in the app.
                entries.firstOrNull { it.name == "manifest.json" }?.let { e ->
                    zip.getInputStream(e).use { Files.copy(it, fs.getPath("/manifest.json")) }
                }
            }
        }
        if (failures.isNotEmpty()) {
            throw IOException("dex2jar couldn't translate ${failures.size} method(s) of ${cs3.name}, first: ${failures.first()}")
        }
    }

    private fun dex2jar(dex: ByteArray): Dex2jar = Dex2jar.from(dex)
        .reUseReg(false)
        .topoLogicalSort()
        .skipDebug(false)
        .optimizeSynchronized(true)
        // Kotlin names members like `constructor-impl`: legal on the JVM, and other classes link to them.
        .dontSanitizeNames(true)

    /** Replaces the classes of [dex] that have a method too long for the JVM. */
    private fun shrink(fs: FileSystem, dex: ByteArray, tooLarge: Set<String>, limit: Int) {
        val long = Files.walk(fs.getPath("/")).use { paths ->
            paths.filter { it.toString().endsWith(".class") && OversizedMethods.find(Files.readAllBytes(it), limit).isNotEmpty() }
                .map { it.toString().removePrefix("/").removeSuffix(".class") }.toList()
        }.toSet() + tooLarge
        if (long.isEmpty()) return
        val again = OversizedMethods.Retranslator(dex, ::dex2jar)
        // An earlier dex's classes are in the jar too, and were seen to already.
        for (name in long) if (name in again) Files.write(fs.getPath("/$name.class"), again.translate(name, limit))
    }
}
