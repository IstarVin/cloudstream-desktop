package desktop.plugins

import com.lagradost.cloudstream3.plugins.BasePlugin

/** Turns a plugin's file into running code, the way the machine this runs on needs it. */
interface PluginLoader {
    val prefs: PluginPrefs

    /**
     * Opens [file], a copy made for this one load, as the plugin [name] with the id [id]. None of its own setup has run yet, see
     * [OpenPlugin.load]. Whatever was opened is closed again when this throws.
     */
    fun open(file: java.io.File, id: String, name: String): OpenPlugin

    /** The plugin [id] is off. Whatever was held against it is forgotten, as turning it on again means trying it again. */
    fun turnedOff(id: String) = Unit
}

/** A plugin whose classes can be loaded, until it is closed. */
interface OpenPlugin : AutoCloseable {
    val instance: BasePlugin
    val classLoader: ClassLoader
    /** Names of the preference files the plugin has opened so far. */
    val openedPrefs: Set<String>

    /** Runs the plugin's own `load`, which registers its providers and extractors. */
    fun load()

    /** References into the host runtime that won't link; empty where the host doesn't check. */
    fun linkProblems(): List<String>
}

/** How a plugin asked for a preference: as which of the types in [desktop.api.PrefTypes], and with what default. */
data class RequestedPref(val type: String, val default: String)

/** The preference files plugins keep their settings in, for the settings form. All plugins share them by name. */
interface PluginPrefs {
    /** The saved values of [file] by key, typed as in [desktop.api.PrefTypes]. */
    fun all(file: String): Map<String, Any?>
    /** The keys plugins have asked [file] for, saved or not. */
    fun requested(file: String): Map<String, RequestedPref>
    /** Makes [values] all there is in [file]. */
    fun replace(file: String, values: Map<String, Any>)
    /** Saves one value and leaves the rest of [file]; null removes it. */
    fun set(file: String, key: String, value: Any?)

    companion object {
        /** The file the app itself keeps things in, which every plugin can use. Mostly what plugins cache. */
        const val SHARED_FILE = "app"
    }
}
