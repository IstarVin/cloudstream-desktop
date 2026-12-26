package com.istarvin.cloudstream.data

import android.util.Log
import desktop.api.PluginDto
import desktop.api.PluginSettingsDto
import desktop.api.PluginSourceDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** What "This device" takes over from a desktop, as it was [at] some time. */
@Serializable
data class Setup(
    val server: String,
    val at: Long,
    val repos: List<String>,
    /** The plugins that were on, by id. A desktop with a local extensions repo knows its plugins by name only. */
    val enabled: List<String>,
    /** The settings in [KEYS] the desktop has. */
    val settings: JsonObject,
    /** What the plugins keep, by preference file. It can hold logins, so it's null unless the person asked for it. */
    val pluginSettings: PluginSettingsDto? = null,
) {
    /** What to change in [current], this device's settings. It only adds repositories and plugins to those there are. */
    fun patch(current: JsonObject): JsonObject = JsonObject(
        settings + mapOf(
            REPOS to jsonStrings(current.strings(REPOS) + repos),
            ENABLED to jsonStrings(current.strings(ENABLED) + enabled.filter { '@' in it }),
        ),
    )

    /** What the plugins that were on are among [plugins]: ids to turn on, and the names of those that aren't there. */
    fun match(plugins: List<PluginDto>): Pair<List<String>, List<String>> {
        // By name alone, the copy from the earliest repository is meant.
        val byName = plugins.sortedBy { p -> repos.indexOf(p.repo).let { if (it < 0) Int.MAX_VALUE else it } }.groupBy { it.name }
        val ids = plugins.mapTo(HashSet()) { it.id }
        val found = enabled.associateWith { if ('@' in it) it.takeIf(ids::contains) else byName[it]?.first()?.id }
        return found.values.filterNotNull() to found.filterValues { it == null }.keys.map { it.substringBefore('@') }
    }

    companion object {
        const val REPOS = "plugin_repo_urls"
        const val ENABLED = "enabled_plugins"
        private val KEYS = setOf("source_profile", "source_profiles", "autoplay_best", "autoplay_next", "skip_segments", "auto_update_plugins")

        fun of(server: String, at: Long, source: PluginSourceDto, settings: JsonObject, pluginSettings: PluginSettingsDto?) = Setup(
            server, at,
            repos = source.repoUrls.filter { it.startsWith("http") },
            // The desktop keeps the choices for both kinds of source in one list.
            enabled = settings.strings(ENABLED).filter { ('@' in it) == (source.mode == "repo") },
            settings = JsonObject(settings.filterKeys { it in KEYS }),
            pluginSettings = pluginSettings,
        )
    }
}

private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
private fun jsonStrings(values: List<String>) = JsonArray(values.distinct().map(::JsonPrimitive))

/**
 * Copies of the desktops' setups, so that "This device" is ready before a desktop goes away. One is taken at most once a day while
 * its desktop is in use, and used the first time the app runs on its own server; after that only when asked for.
 */
class Setups(
    private val file: File,
    private val prefs: Prefs,
    private val api: Api,
    private val scope: CoroutineScope,
    private val replacePluginSettings: suspend (PluginSettingsDto) -> Unit,
) {
    /** By server address. Null until read. */
    private val _all = MutableStateFlow<Map<String, Setup>?>(null)
    val all: StateFlow<Map<String, Setup>?> = _all

    private val _busy = MutableStateFlow(false)
    /** A setup is being put in place. */
    val busy: StateFlow<Boolean> = _busy

    private val _message = MutableStateFlow<String?>(null)
    /** How that went, until [said]. */
    val message: StateFlow<String?> = _message

    private val turn = Mutex()
    private var refreshing: Job? = null

    private suspend fun copies(): Map<String, Setup> = _all.value ?: turn.withLock {
        _all.value ?: withContext(Dispatchers.IO) {
            // A copy that can't be read back, say after the phone was restored from a backup, is taken again soon.
            runCatching { json.decodeFromString<Map<String, Setup>>(SessionVault.open(file.readText())) }.getOrDefault(emptyMap())
        }.also { _all.value = it }
    }

    private suspend fun change(edit: (Map<String, Setup>) -> Map<String, Setup>) {
        copies()
        turn.withLock {
            val next = edit(_all.value.orEmpty())
            withContext(Dispatchers.IO) {
                val whole = File(file.path + ".tmp")
                whole.writeText(SessionVault.seal(json.encodeToString(next)))
                check(whole.renameTo(file)) { "Couldn't save the copy" }
            }
            _all.value = next
        }
    }

    fun said() { _message.value = null }

    /** The app came on screen or moved to another server. */
    fun check() {
        val server = api.server ?: return
        if (server.onDevice) {
            scope.launch { firstUse() }
            return
        }
        refreshing?.cancel()
        refreshing = scope.launch {
            // The screen that opens goes first.
            delay(START_MS)
            val age = System.currentTimeMillis() - (copies()[server.baseUrl]?.at ?: 0)
            if (age !in 0..DAY_MS) attempt("copy the setup") { refresh(server) }
        }
    }

    private suspend fun refresh(server: ServerConfig) {
        val setup = read(server, prefs.copyPluginSettings())
        // Signed out or forgotten meanwhile.
        if (api.server?.baseUrl != server.baseUrl) return
        // Or the plugins' settings aren't wanted any more.
        val wanted = if (prefs.copyPluginSettings()) setup else setup.copy(pluginSettings = null)
        change { it + (server.baseUrl to wanted) }
    }

    private suspend fun read(server: ServerConfig, withPluginSettings: Boolean): Setup {
        val desktop = Api(server).also { it.showNsfw = api.showNsfw }
        val plugins = if (withPluginSettings) desktop.plugins().filter { it.enabled && it.settingsFiles.isNotEmpty() } else emptyList()
        val files = plugins.flatMap { p -> desktop.pluginSettings(p.id).files.entries }
            .associate { (name, entries) -> name to entries.filter { it.key.isNotBlank() && it.value != null } }.filterValues { it.isNotEmpty() }
        return Setup.of(
            server.baseUrl, System.currentTimeMillis(), desktop.pluginSource(), desktop.settingsJson(),
            PluginSettingsDto(files).takeIf { withPluginSettings },
        )
    }

    /** Whether copies hold the plugins' settings from now on. Turning it off also takes them out of the copies there are. */
    suspend fun includePluginSettings(on: Boolean) {
        prefs.setCopyPluginSettings(on)
        val server = api.server
        if (!on) change { all -> all.mapValues { it.value.copy(pluginSettings = null) } }
        else if (server != null && !server.onDevice) attempt("copy the plugins' settings") { refresh(server) }
    }

    fun forget(server: String) { scope.launch { if (server in copies()) attempt("drop a copy") { change { it - server } } } }

    /** Sets this device up like the desktop used last, unless that was done before or something is set up here already. */
    private suspend fun firstUse() {
        if (prefs.setupApplied()) return
        val setup = copies().values.filter { it.repos.isNotEmpty() }.maxByOrNull { it.at } ?: return
        attempt("set up this device") {
            whileBusy {
                if (api.settingsJson().let { it.strings(Setup.REPOS) + it.strings(Setup.ENABLED) }.isEmpty()) apply(setup) else prefs.setSetupApplied()
            }
        }
    }

    /**
     * Sets this device up like [server]: as it is now if it can be reached, else from the copy. [withPluginSettings] takes the plugins'
     * settings along, in place of those here.
     */
    suspend fun copyFrom(server: SavedServer, withPluginSettings: Boolean) {
        whileBusy { copy(server, withPluginSettings) }
    }

    private suspend fun copy(server: SavedServer, withPluginSettings: Boolean) {
        val now = try {
            withTimeoutOrNull(READ_MS) { read(server.config, withPluginSettings) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val setup = now ?: copies()[server.baseUrl]
        if (setup == null) _message.value = "${server.label} can't be reached, and there is no copy of its setup yet."
        else try {
            apply(if (withPluginSettings) setup else setup.copy(pluginSettings = null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _message.value = "Couldn't copy the setup. ${e.message.orEmpty()}".trim()
        }
    }

    /** One setup at a time; another one asked for meanwhile is dropped. */
    private suspend fun whileBusy(block: suspend () -> Unit) {
        if (!_busy.compareAndSet(expect = false, update = true)) return
        try {
            block()
        } finally {
            _busy.value = false
        }
    }

    private suspend fun apply(setup: Setup) {
        check(api.onDevice) { "The app has moved to another server." }
        // First, as plugins read some of it while they load.
        setup.pluginSettings?.takeIf { it.files.isNotEmpty() }?.let { replacePluginSettings(it) }
        val before = api.settingsJson()
        val started = System.currentTimeMillis()
        api.updateSettings(setup.patch(before))
        prefs.setSetupApplied()
        // Repositories that were here already aren't read again.
        val read = before.strings(Setup.REPOS).containsAll(setup.repos) || awaitRepos(started)
        _message.value = summary(setup, if (read) turnOn(setup) else null)
    }

    /** Whether the repositories have been read since [since]. */
    private suspend fun awaitRepos(since: Long): Boolean = withTimeoutOrNull(INDEX_MS) {
        var source = api.pluginSource()
        while (source.checkedAt < since && source.error == null) {
            delay(500)
            source = api.pluginSource()
        }
        source.checkedAt >= since
    } ?: false

    /** Turns on the plugins known by name, which takes the repositories' lists. Returns the names that none of them has. */
    private suspend fun turnOn(setup: Setup): List<String> {
        var (ids, missing) = setup.match(api.plugins())
        // The list follows the repositories a moment later.
        for (again in 1..5) {
            if (missing.isEmpty()) break
            delay(500)
            setup.match(api.plugins()).let { ids = it.first; missing = it.second }
        }
        val on = api.settingsJson().strings(Setup.ENABLED)
        if (!on.containsAll(ids)) api.updateSettings(JsonObject(mapOf(Setup.ENABLED to jsonStrings(on + ids))))
        return missing
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Tried again the next time the app opens.
            Log.w("Setups", "Couldn't $what", e)
        }
    }

    internal companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val START_MS = 5_000L
        const val READ_MS = 20_000L
        const val INDEX_MS = 60_000L

        /** [missing] are the plugins that no repository has, or null if the repositories couldn't be read. */
        fun summary(setup: Setup, missing: List<String>?): String {
            fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
            val repos = count(setup.repos.size, "repository", "repositories")
            if (missing == null) {
                val byHand = if (setup.enabled.all { '@' in it }) "" else " Turn plugins on later."
                return "Copied $repos, but couldn't read ${if (setup.repos.size == 1) "it" else "them"}.$byHand"
            }
            val done = "Copied $repos and ${count(setup.enabled.size - missing.size, "plugin", "plugins")}."
            return if (missing.isEmpty()) done else "$done Not in those repositories: ${missing.joinToString(", ")}."
        }
    }
}
