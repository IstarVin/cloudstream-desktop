package desktop.sync

import desktop.api.PrefTypes
import desktop.config.Settings
import desktop.db.Database
import desktop.plugins.PluginHost
import desktop.plugins.PluginPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.slf4j.LoggerFactory

/**
 * What people set in plugins. Plugins keep cookies, links and other caches in the same files, which are worthless or harmful
 * on another machine, and nothing tells them apart. So a value is shared when somebody saved it in the settings form, and when
 * joining, if the plugin declares it as a setting or keeps it in a file of its own that has nothing declared.
 */
class PluginSettingsPart(
    private val db: Database,
    private val settings: Settings,
    private val journal: SyncJournal,
    private val host: PluginHost,
    private val scope: CoroutineScope,
) : SyncPart {
    @Serializable
    private data class Pref(val type: String, val value: String? = null, val values: List<String>? = null)

    private val log = LoggerFactory.getLogger(PluginSettingsPart::class.java)
    /** The files [apply] changed something in, until the plugins that use them are loaded again. */
    private val changed = HashSet<String>()

    init {
        host.onPrefsSaved = ::noteSaved
    }

    override val kinds get() = if (settings.bool(Settings.SYNC_PLUGIN_SETTINGS)) setOf(SyncKind.PLUGIN_SETTING) else emptySet()

    /** Which settings a plugin has shows once it is loaded. */
    override suspend fun ready() {
        if (kinds.isNotEmpty()) host.installed.await()
    }

    override fun all(): List<LocalItem> {
        if (kinds.isEmpty()) return emptyList()
        val keys = LinkedHashSet<Pair<String, String>>()
        for (loaded in host.plugins.mapNotNull { it.loaded }) {
            if (loaded.settingsSchema.isNotEmpty()) loaded.settingsSchema.mapNotNullTo(keys) { field -> field.file?.let { it to field.key } }
            else for (file in loaded.plugin.openedPrefs - PluginPrefs.SHARED_FILE) host.prefs.all(file).keys.mapTo(keys) { file to it }
        }
        journal.keys(SyncKind.PLUGIN_SETTING).mapTo(keys) { key -> syncKeyParts(key).let { it[0] to it[1] } }
        val files = keys.map { it.first }.distinct().associateWith(host.prefs::all)
        return keys.mapNotNull { (file, key) ->
            files.getValue(file)[key]?.takeIf { it != "" }?.let { LocalItem(SyncKind.PLUGIN_SETTING, syncKey(file, key), encode(it), changed = null) }
        }
    }

    override fun value(kind: String, key: String): String? {
        val (file, name) = syncKeyParts(key)
        return host.prefs.all(file)[name]?.let(::encode)
    }

    private fun noteSaved(before: Map<String, Map<String, Any?>>, after: Map<String, Map<String, Any?>>) {
        if (!journal.active || kinds.isEmpty()) return
        db.transaction {
            for ((file, now) in after) {
                val then = before[file].orEmpty()
                for (name in then.keys + now.keys) {
                    // The form leaves out what is empty, which isn't a change.
                    val value = now[name].takeIf { it != "" }
                    if (value == then[name].takeIf { it != "" }) continue
                    val key = syncKey(file, name)
                    if (value != null) journal.mark(SyncKind.PLUGIN_SETTING, key)
                    else if (journal.entry(SyncKind.PLUGIN_SETTING, key) != null) journal.mark(SyncKind.PLUGIN_SETTING, key, deleted = true)
                }
            }
        }
    }

    override fun apply(change: Change, journal: SyncJournal) {
        val (file, name) = syncKeyParts(change.key)
        set(file, name, change.value?.let { decode(syncJson.decodeFromString<Pref>(it)) })
    }

    override fun clear(coming: List<Change>) {
        // What comes is written over what is here, which leaves alone what is the same.
        val kept = coming.filter { it.value != null }.mapTo(HashSet()) { it.key }
        for (item in all()) if (item.key !in kept) syncKeyParts(item.key).let { (file, name) -> set(file, name, null) }
    }

    private fun set(file: String, name: String, value: Any?) {
        if (host.prefs.all(file)[name] == value) return
        host.prefs.set(file, name, value)
        synchronized(changed) { changed += file }
    }

    /** Many plugins read their settings only while they load. */
    override fun applied(kinds: Set<String>) {
        val files = synchronized(changed) { changed.toSet().also { changed.clear() } }
        if (files.isEmpty()) return
        scope.launch {
            runCatching { host.reloadUsing(files) }.onFailure { log.warn("Couldn't load plugins again after their settings changed: {}", it.message) }
        }
    }

    private fun encode(value: Any): String = syncJson.encodeToString(
        if (value is Set<*>) Pref(PrefTypes.typeOf(value), values = value.map { it.toString() }.sorted())
        else Pref(PrefTypes.typeOf(value), value.toString()),
    )

    private fun decode(pref: Pref): Any = requireNotNull(PrefTypes.typed(pref.type, requireNotNull(pref.values ?: pref.value) { "No value" })) { "Not a ${pref.type}" }
}
