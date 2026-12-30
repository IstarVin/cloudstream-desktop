package com.lagradost.cloudstream3.plugins

data class PluginData(val internalName: String, val filePath: String)

/** The app's plugin manager. The server manages plugins itself, so to a plugin there are none. */
object PluginManager {
    fun getPluginsOnline(): Array<PluginData> = emptyArray()
    fun unloadPlugin(@Suppress("UNUSED_PARAMETER") absolutePath: String) {}
}
