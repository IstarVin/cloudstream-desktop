package desktop.plugins

import java.io.File

/** Where plugin files come from: a published repo's `plugins.json` ([RepoSource]) or a developer's own build ([DevPlugins]). */
interface PluginSource {
    /** Every plugin this source offers, with the metadata of the version it would load. */
    fun discover(): List<ModuleInfo>

    /** The jar to load for the plugin with id [id] ([ModuleInfo.id]), or null when there's none yet. */
    fun jar(id: String): File?

    /** Why [jar] is null, for the plugins page. */
    fun missingReason(id: String): String

    /** A problem with the source as a whole (no extensions repo, repo unreachable), or null. */
    val error: String?
}

/** Dev mode: plugins built here from their source code, and loaded again whenever they were built. */
interface DevPlugins : PluginSource {
    /** The folder with the source code, for the settings. */
    val path: String
    val buildOnStart: Boolean

    /** When [id] was last built (a file time), or 0 if it never was. */
    fun builtAt(id: String): Long

    suspend fun build(ids: Collection<String>): BuildResult

    data class BuildResult(val ok: Boolean, val output: String, val failed: Set<String>)
}
