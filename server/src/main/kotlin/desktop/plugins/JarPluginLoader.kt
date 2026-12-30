package desktop.plugins

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import desktop.compat.DesktopContext
import java.io.File
import java.net.URLClassLoader
import java.util.zip.ZipFile

/** Loads plugin jars on the JVM, one class loader each, with the shims of `compat/` and [AndroidStubs] in Android's place. */
class JarPluginLoader(androidSdk: File?, devPath: File) : PluginLoader {
    private val stubLoader = AndroidStubs.loader(AndroidStubs.findJar(androidSdk, devPath), javaClass.classLoader)

    override val prefs: PluginPrefs = object : PluginPrefs {
        override fun all(file: String): Map<String, Any?> = DesktopContext.prefs(file).getAll()
        override fun requested(file: String): Map<String, RequestedPref> =
            DesktopContext.prefs(file).requestedKeys.mapValues { (_, asked) -> RequestedPref(asked.first, asked.second) }
        override fun replace(file: String, values: Map<String, Any>) = DesktopContext.prefs(file).replaceAll(values)
        override fun set(file: String, key: String, value: Any?) = DesktopContext.prefs(file).set(key, value)
    }

    override fun open(file: File, id: String, name: String): OpenPlugin {
        val loader = URLClassLoader("plugin-$id", arrayOf(file.toURI().toURL()), stubLoader)
        try {
            val entry = findEntryClass(file) ?: error("No @CloudstreamPlugin class in ${file.name}")
            return OpenJar(file, loader, loader.loadClass(entry).getDeclaredConstructor().newInstance() as BasePlugin, DesktopContext(name))
        } catch (t: Throwable) {
            loader.close()
            throw t
        }
    }

    private class OpenJar(
        private val file: File,
        override val classLoader: URLClassLoader,
        override val instance: BasePlugin,
        private val context: DesktopContext,
    ) : OpenPlugin {
        override val openedPrefs: Set<String> get() = context.openedPrefs
        override fun load() = if (instance is Plugin) instance.load(context) else instance.load()
        override fun linkProblems() = LinkageCheck.check(file, classLoader)
        override fun close() = classLoader.close()
    }

    companion object {
        private val ANNOTATION = "Lcom/lagradost/cloudstream3/plugins/CloudstreamPlugin;".toByteArray()

        private val MANIFEST_CLASS = Regex(""""pluginClassName"\s*:\s*"([^"]+)"""")

        /**
         * The plugin's entry class: `manifest.json`'s `pluginClassName` when the jar has one (converted `.cs3`s do; dex
         * drops the build-time annotation), else the class carrying `@CloudstreamPlugin` (found by its descriptor in
         * the class file's constant pool).
         */
        fun findEntryClass(jar: File): String? = ZipFile(jar).use { zip ->
            zip.getEntry("manifest.json")?.let { e ->
                MANIFEST_CLASS.find(zip.getInputStream(e).use { it.readBytes().decodeToString() })?.groupValues?.get(1)
            }?.takeIf { zip.getEntry(it.replace('.', '/') + ".class") != null }?.let { return@use it }
            zip.entries().asSequence().filter { it.name.endsWith(".class") }.firstOrNull { e ->
                val bytes = zip.getInputStream(e).use { it.readBytes() }
                indexOf(bytes, ANNOTATION) >= 0
            }?.name?.removeSuffix(".class")?.replace('/', '.')
        }

        private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }
    }
}
