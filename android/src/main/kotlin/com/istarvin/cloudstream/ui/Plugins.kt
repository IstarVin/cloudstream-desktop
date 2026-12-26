package com.istarvin.cloudstream.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.istarvin.cloudstream.data.Api
import desktop.api.PluginDto
import desktop.api.PluginSettingsDto
import desktop.api.PluginSourceDto
import desktop.api.PrefEntry
import desktop.plugins.SettingField
import desktop.api.StatusDto
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Which plugins a list shows. */
enum class PluginFilter(val label: String) { All("All"), On("On"), Off("Off"), Attention("Need attention") }

private fun PluginDto.isIn(state: String) = status.equals(state, ignoreCase = true)
val PluginDto.loaded get() = isIn("loaded")
val PluginDto.failed get() = isIn("error")
val PluginDto.missing get() = isIn("missing")

fun PluginDto.hasUpdate(): Boolean = !missing && available != null && version != null && available!! > version!!

/** A loaded plugin that won't fully link against the server's runtime. */
fun PluginDto.linkWarning(): String? = when {
    !loaded -> null
    runtimeLinkage != null -> runtimeLinkage
    linkage.isEmpty() -> null
    else -> "${linkage.size} ${if (linkage.size == 1) "call" else "calls"} into the runtime won't link, e.g. ${linkage.first()}"
}

fun PluginDto.needsAttention(): Boolean = failed || missing || linkWarning() != null

/** A plugin's providers, unless it only has one that repeats its own name. */
fun PluginDto.otherProviders(): List<String> =
    if (providers.size == 1 && providers.single().equals(name, ignoreCase = true)) emptyList() else providers

/**
 * The plugins whose name, description or providers contain [query] and that pass [filter], by name. One that is being
 * turned on or off stays whatever the filter, so it doesn't vanish mid-change.
 */
fun filterPlugins(all: List<PluginDto>, query: String, filter: PluginFilter, changing: (String) -> Boolean = { false }): List<PluginDto> {
    val q = query.trim()
    return all.filter { p ->
        (q.isEmpty() || (listOf(p.name, p.description.orEmpty()) + p.providers).any { it.contains(q, ignoreCase = true) }) &&
            (changing(p.id) || when (filter) {
                PluginFilter.All -> true
                PluginFilter.On -> p.enabled
                PluginFilter.Off -> !p.enabled
                PluginFilter.Attention -> p.needsAttention()
            })
    }.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
}

/** One repository with what the server has from it (repo mode). */
data class Repository(
    val url: String,
    val name: String,
    val iconUrl: String? = null,
    /** Why its index couldn't be read on the last check. */
    val error: String? = null,
    val plugins: List<PluginDto> = emptyList(),
)

/** The [Repository.url] of the plugins whose repository isn't in the list any more. */
const val OTHER_REPOSITORY = "other"

fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

/** Every repository of [source] in priority order with its plugins, then the plugins that belong to none of them. */
fun repositories(source: PluginSourceDto, plugins: List<PluginDto>): List<Repository> {
    val listed = source.repoUrls.map { url ->
        val info = source.repos.firstOrNull { it.url == url }
        Repository(url, info?.name?.ifBlank { null } ?: hostOf(url), info?.iconUrl, info?.error, plugins.filter { it.repo == url })
    }
    val other = plugins.filter { it.repo == null || it.repo !in source.repoUrls }
    return if (other.isEmpty()) listed else listed + Repository(OTHER_REPOSITORY, "Other plugins", plugins = other)
}

/** "9 of 14 plugins on", for a repository's row and page. */
fun pluginCount(plugins: List<PluginDto>): String {
    if (plugins.isEmpty()) return "No plugins"
    val on = plugins.count { it.enabled }
    val noun = if (plugins.size == 1) "plugin" else "plugins"
    return when {
        on < plugins.size -> "$on of ${plugins.size} $noun on"
        on == 1 -> "1 $noun on"
        else -> "All $on $noun on"
    }
}

/** Whether switching a plugin [on] or off has worked; null while the server is still loading or unloading it. */
fun switchOutcome(p: PluginDto?, on: Boolean, building: Boolean): Boolean? = when {
    p == null -> false
    p.enabled != on -> null
    !on -> if (p.isIn("disabled")) true else null
    p.loaded -> true
    p.failed || (p.missing && !building) -> false
    else -> null
}

private fun List<String>.named(): String = joinToString(", ")

/**
 * The server's plugins and what the settings can do with them. The server answers a switch before it has loaded or
 * unloaded the plugin, so each one keeps the state asked for until its plugin has settled.
 */
@Stable
class PluginsController(private val api: Api, private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    var plugins by mutableStateOf<Load<List<PluginDto>>>(Load.Loading)
        private set
    var source by mutableStateOf<PluginSourceDto?>(null)
        private set
    var status by mutableStateOf<StatusDto?>(null)
        private set

    /** The state each plugin is being switched to, by id. */
    val changes = mutableStateMapOf<String, Boolean>()

    /** What is running ([CHECK], [ALL], [ADD], [REBUILD] or a plugin's id), so its own row can say so. */
    var working by mutableStateOf<String?>(null)
        private set
    /** Why the last repository couldn't be added. */
    var addError by mutableStateOf<String?>(null)

    val list: List<PluginDto> get() = (plugins as? Load.Ok)?.value.orEmpty()
    /** The server is building or loading plugins. */
    val building: Boolean get() = status?.building == true
    /** Something is changing the plugins already; the server takes one change at a time. */
    val locked: Boolean get() = working != null || changes.isNotEmpty() || building

    /** Reading the list again after a failure, which stays until a try works. */
    var retrying by mutableStateOf(false)
    private var reading: Job? = null

    /** Reads everything again, and keeps at it while the server is still loading plugins. */
    fun refresh() {
        reading?.cancel()
        reading = scope.launch {
            read()
            while (building) {
                delay(2000)
                read()
            }
        }
    }

    private suspend fun read() = coroutineScope {
        val list = async { result { api.plugins() } }
        val from = async { result { api.pluginSource() } }
        val state = async { result { api.status() } }
        plugins = list.await().fold({ Load.Ok(it) }, { plugins as? Load.Ok ?: Load.Failed(it.userMessage()) })
        // Nothing can be listed without knowing where the plugins come from.
        from.await().onSuccess { source = it }.onFailure { if (source == null) plugins = Load.Failed(it.userMessage()) }
        // Without an answer there is nothing to follow.
        status = state.await().getOrElse { status?.copy(building = false) }
        retrying = false
    }

    private suspend fun <T> result(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    fun setEnabled(plugins: List<PluginDto>, on: Boolean) {
        val targets = plugins.filter { it.id !in changes }
        if (targets.isEmpty()) return
        targets.forEach { changes[it.id] = on }
        scope.launch {
            try {
                if (targets.size == 1) api.setPluginEnabled(targets.single().id, on) else setAll(targets, on)
                val failed = follow(targets, on)
                report(targets, on, failed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tell(e.userMessage())
            } finally {
                targets.forEach { changes.remove(it.id) }
            }
            refresh()
        }
    }

    /** One request for all of them: the server reads and writes the whole list, so several at once would undo each other. */
    private suspend fun setAll(targets: List<PluginDto>, on: Boolean) {
        val ids = targets.map { it.id }.toSet()
        val enabled = api.settings().enabledPlugins.toSet()
        val next = (if (on) enabled + ids else enabled - ids).sorted()
        api.updateSettings(JsonObject(mapOf("enabled_plugins" to JsonArray(next.map(::JsonPrimitive)))))
    }

    /** Waits until every plugin of [targets] has settled; the names of those that failed. */
    private suspend fun follow(targets: List<PluginDto>, on: Boolean): List<String> {
        val waiting = targets.associate { it.id to it.name }.toMutableMap()
        val failed = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + 120_000 + targets.size * 10_000L
        while (true) {
            val current = api.plugins()
            val state = api.status()
            plugins = Load.Ok(current)
            status = state
            for ((id, name) in waiting.toMap()) {
                val worked = switchOutcome(current.firstOrNull { it.id == id }, on, state.building) ?: continue
                waiting.remove(id)
                changes.remove(id)
                if (!worked) failed += name
            }
            if (waiting.isEmpty()) return failed
            check(System.currentTimeMillis() < deadline) {
                "${if (api.onDevice) "This" else "The server"} is taking longer than expected. Open this page again to check on it."
            }
            delay(750)
        }
    }

    private fun report(targets: List<PluginDto>, on: Boolean, failed: List<String>) {
        val state = if (on) "on" else "off"
        val done = targets.size - failed.size
        val what = if (targets.size == 1) targets.single().name else "$done plugins"
        tell(
            when {
                failed.isEmpty() -> "$what turned $state"
                done == 0 -> "Couldn't turn $state ${failed.named()}"
                else -> "$what turned $state. ${failed.named()} couldn't be loaded."
            },
        )
    }

    private fun run(key: String, block: suspend () -> Unit) {
        if (working != null) return
        working = key
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (key == ADD) addError = e.userMessage() else tell(e.userMessage())
            } finally {
                working = null
            }
            // Updated plugins can add or drop providers.
            refresh()
        }
    }

    fun checkUpdates() = run(CHECK) {
        val found = api.checkPluginUpdates().also { source = it }.updates.size
        tell(if (found == 0) "Every plugin is up to date" else "$found ${if (found == 1) "update" else "updates"} found")
    }

    /** Installs the newest version of [p], or of every plugin that has one. */
    fun update(p: PluginDto? = null) = run(p?.id ?: ALL) {
        val result = api.updatePlugins(p?.let { listOf(it.id) })
        source = result.source
        tell(
            when {
                result.failed.isNotEmpty() -> "Some plugins weren't updated. " + result.failed.entries.joinToString("; ") { "${it.key}: ${it.value}" }
                p != null -> "${p.name} updated"
                else -> "Plugins updated"
            },
        )
    }

    fun rollback(p: PluginDto) = run(p.id) {
        source = api.rollbackPlugin(p.id)
        tell("${p.name} is back at version ${p.previous}")
    }

    fun addRepository(address: String, onAdded: () -> Unit) {
        addError = null
        if (address in source?.repoUrls.orEmpty()) { addError = "This repository is already in your list."; return }
        run(ADD) {
            source = api.addRepository(address)
            tell("Repository added. Open it to turn on its plugins.")
            onAdded()
        }
    }

    /** The server drops the plugins installed from it. */
    fun removeRepository(repo: Repository) = run(repo.url) {
        // From what the server has now: a repository missing from the list sent back would be removed as well.
        val urls = api.pluginSource().repoUrls - repo.url
        api.updateSettings(JsonObject(mapOf("plugin_repo_urls" to JsonArray(urls.map(::JsonPrimitive)))))
        tell("${repo.name} removed")
        // It answers before it starts unloading them.
        delay(400)
    }

    /** Dev mode: builds the local extensions repo; the new plugins load on their own. */
    fun rebuild() = run(REBUILD) {
        api.rebuildPlugins()
        tell("Rebuilding plugins")
        delay(400)
    }

    companion object {
        const val CHECK = "check"
        const val ALL = "all"
        const val ADD = "add-repo"
        const val REBUILD = "rebuild"
    }
}

private val LoginKey = Regex("pass|token|secret|cookie|api_?key", RegexOption.IGNORE_CASE)

/**
 * The rows for a plugin that declares no settings: all it keeps, by the names it uses itself. A plugin written for the phone
 * app has a settings screen of its own, which can't be shown. What sounds like a login isn't written out.
 */
internal fun ownFields(saved: PluginSettingsDto): List<SettingField> = saved.files.flatMap { (file, entries) ->
    entries.filter { it.key.isNotBlank() }.map { SettingField(file = file, key = it.key, type = if (it.type == "string" && LoginKey.containsMatchIn(it.key)) "secret" else it.type, label = it.key, default = it.default?.ifEmpty { null }) }
}

/** [entry] in place of the one with its key, or added. */
internal fun PluginSettingsDto.with(file: String, entry: PrefEntry): PluginSettingsDto {
    val old = files[file].orEmpty()
    return PluginSettingsDto(files + (file to if (old.any { it.key == entry.key }) old.map { if (it.key == entry.key) entry else it } else old + entry))
}

/** Only what has a value; the rest are keys the plugin has asked for. */
private fun PluginSettingsDto.saved() = PluginSettingsDto(files.mapValues { (_, list) -> list.filter { it.key.isNotBlank() && !it.value.isNullOrEmpty() } })

/** The settings a plugin declares, or else keeps, saved through its preference files one change at a time. */
@Stable
internal class PluginPrefs(private val plugin: PluginDto, private val api: Api, private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    var stored by mutableStateOf<Load<PluginSettingsDto>>(Load.Loading)
        private set
    /** Reading and saving take turns, so an answer never holds the values from before a change. */
    private val turn = Mutex()

    var loading by mutableStateOf(false)
        private set

    /** Reads the settings again; what is shown stays until the answer is in. */
    fun load() {
        loading = true
        scope.launch {
            turn.withLock {
                stored = try {
                    Load.Ok(api.pluginSettings(plugin.id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    stored as? Load.Ok ?: Load.Failed(e.userMessage())
                }
            }
            loading = false
        }
    }

    /** The rows to show. A plugin's own keys are only known once they have been read. */
    val fields: List<SettingField>
        get() = plugin.settingsSchema.ifEmpty { (stored as? Load.Ok)?.let { ownFields(it.value) }.orEmpty() }

    private fun fileOf(files: PluginSettingsDto, f: SettingField) = f.file ?: files.files.keys.firstOrNull() ?: plugin.name

    /** What is saved for [f], or its default; empty when it has neither. */
    fun value(f: SettingField): String {
        val files = (stored as? Load.Ok)?.value ?: return f.default.orEmpty()
        return files.files[fileOf(files, f)]?.firstOrNull { it.key == f.key }?.value ?: f.default.orEmpty()
    }

    /** Saves [value] for [f]; an empty one goes back to the default. */
    fun set(f: SettingField, value: String) {
        scope.launch {
            turn.withLock {
                val before = (stored as? Load.Ok)?.value ?: return@withLock
                val file = fileOf(before, f)
                // The kinds only a declared setting has are kept as text.
                val type = if (f.type == "secret" || f.type == "choice") "string" else f.type
                val next = before.with(file, PrefEntry(f.key, type, value.ifEmpty { null }, f.default))
                // Those without a value stay on the screen, as rows to fill in.
                stored = Load.Ok(next)
                stored = try {
                    Load.Ok(api.savePluginSettings(plugin.id, next.saved()))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    tell("Couldn't save the change. ${e.userMessage()}")
                    Load.Ok(before)
                }
            }
        }
    }
}
