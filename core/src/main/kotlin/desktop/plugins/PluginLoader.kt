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

/** The preference files plugins keep their settings in, for the settings form. All plugins share them by name. */
interface PluginPrefs {
    /** The saved values of [file] by key, typed as in [desktop.api.PrefTypes]. */
    fun all(file: String): Map<String, Any?>
    /** The keys plugins have asked [file] for, saved or not, with the default they passed. */
    fun requested(file: String): Map<String, String>
    /** Makes [values] all there is in [file]. */
    fun replace(file: String, values: Map<String, Any>)
}
