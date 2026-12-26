package desktop.device

import android.content.Context
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import dalvik.system.PathClassLoader
import desktop.plugins.OpenPlugin
import desktop.plugins.PluginLoader
import desktop.plugins.PluginPackage
import desktop.plugins.RepoSource
import org.json.JSONObject
import java.io.File
import java.util.Properties

/** The `.cs3` as the repo publishes it, which is Android code already. */
internal object DexPackage : PluginPackage {
    override fun pick(entry: RepoSource.Entry): PluginPackage.Download? =
        entry.url?.let { PluginPackage.Download(it, entry.fileHash, entry.fileSize, "cs3", convert = false) }

    override val converterVersion = 0
    override fun convert(downloaded: File): File = downloaded
}

/**
 * Loads a `.cs3`, one class loader each. A plugin runs in the app's own process, so one that takes the process down while it loads
 * would do so at every start. [loading] names the plugin being loaded, and one still named there when the app starts is left out
 * until the next start, as it may have been the system that closed the app. The second time in a row it stays out until it is
 * turned off and on.
 */
internal class DexPluginLoader(private val context: Context, override val prefs: DevicePrefs, private val loading: File) : PluginLoader {
    private val strikesFile = File(loading.path + "-strikes")
    /** By plugin id, how many times in a row the app closed while it was loading. */
    private val strikes = Properties().apply {
        // Not worth the start of the whole server: a file that can't be read counts as none.
        try { if (strikesFile.exists()) strikesFile.inputStream().use(::load) } catch (_: Exception) { clear() }
    }
    private val leftOut: MutableSet<String>

    init {
        val crashed = loading.takeIf { it.exists() }?.readText().orEmpty()
        if (crashed.isNotEmpty()) strike(crashed, strikesOf(crashed) + 1)
        loading.delete()
        leftOut = strikes.stringPropertyNames().filterTo(HashSet()) { it == crashed || strikesOf(it) >= 2 }
    }

    private fun strikesOf(id: String) = strikes.getProperty(id)?.toIntOrNull() ?: 0

    private fun strike(id: String, count: Int) {
        if (count == strikesOf(id)) return
        if (count == 0) strikes.remove(id) else strikes.setProperty(id, "$count")
        // The app may be about to go down, so the file is only ever replaced as a whole.
        val next = File(strikesFile.path + ".tmp")
        next.outputStream().use { strikes.store(it, null) }
        next.renameTo(strikesFile)
    }

    override fun turnedOff(id: String) {
        leftOut -= id
        strike(id, 0)
    }

    override fun open(file: File, id: String, name: String): OpenPlugin {
        check(id !in leftOut) { "The app closed while this plugin was loading. Turn the plugin off and on to try it again" }
        // Android 14 refuses to run code from a file that can still be written.
        check(file.setReadOnly()) { "Couldn't make ${file.name} read-only" }
        loading.writeText(id)
        try {
            val loader = PathClassLoader(file.path, context.classLoader)
            val manifest = loader.getResourceAsStream("manifest.json")?.use { it.readBytes().decodeToString() } ?: error("No manifest.json in ${file.name}")
            val instance = loader.loadClass(JSONObject(manifest).getString("pluginClassName")).getDeclaredConstructor().newInstance() as BasePlugin
            return OpenDex(id, instance, loader, PluginContext(context, prefs))
        } catch (t: Throwable) {
            survived(id)
            throw t
        }
    }

    private fun survived(id: String) {
        loading.delete()
        strike(id, 0)
    }

    private inner class OpenDex(
        private val id: String,
        override val instance: BasePlugin,
        override val classLoader: ClassLoader,
        private val context: PluginContext,
    ) : OpenPlugin {
        override val openedPrefs: Set<String> get() = context.openedPrefs

        override fun load() = try {
            if (instance is Plugin) instance.load(context) else instance.load()
        } finally {
            survived(id)
        }

        /** Android looks references up when they're first used, and the first that fails is noted then. */
        override fun linkProblems(): List<String> = emptyList()
        override fun close() = Unit
    }
}
