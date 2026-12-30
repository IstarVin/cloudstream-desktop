package desktop.device

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import desktop.plugins.PluginPrefs
import desktop.plugins.RequestedPref
import java.util.concurrent.ConcurrentHashMap

/**
 * The preference files of plugins, as Android's own. Their names get a prefix, because a plugin picks any name it likes and
 * the app's own files are in the same folder.
 */
internal class DevicePrefs(private val base: Context) : PluginPrefs {
    /** By file, the keys plugins have read, with the type and the default they gave: the settings form lists those never saved, too. */
    private val requested = ConcurrentHashMap<String, ConcurrentHashMap<String, RequestedPref>>()

    fun open(file: String): SharedPreferences =
        Recording(base.getSharedPreferences("plugin-" + file.replace(UNSAFE, "_"), Context.MODE_PRIVATE), requested.getOrPut(file) { ConcurrentHashMap() })

    override fun all(file: String): Map<String, Any?> = open(file).all
    override fun requested(file: String): Map<String, RequestedPref> = requested[file].orEmpty()

    override fun replace(file: String, values: Map<String, Any>) {
        val editor = open(file).edit().clear()
        for ((key, value) in values) editor.put(key, value)
        check(editor.commit()) { "Couldn't save $file" }
    }

    override fun set(file: String, key: String, value: Any?) {
        val editor = open(file).edit()
        if (value == null) editor.remove(key) else editor.put(key, value)
        check(editor.commit()) { "Couldn't save $file" }
    }

    private fun SharedPreferences.Editor.put(key: String, value: Any) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is Set<*> -> putStringSet(key, value.mapTo(HashSet()) { it.toString() })
            else -> putString(key, value.toString())
        }
    }

    private class Recording(private val prefs: SharedPreferences, private val requested: ConcurrentHashMap<String, RequestedPref>) : SharedPreferences by prefs {
        /** Android throws when the saved value has another type than the one asked for; the desktop gives the default. */
        private fun <T> read(key: String?, type: String, default: T, noted: String? = default?.toString(), get: () -> T): T {
            if (key != null) requested.putIfAbsent(key, RequestedPref(type, noted.orEmpty()))
            return try { get() } catch (_: ClassCastException) { default }
        }

        override fun getString(key: String?, defValue: String?): String? = read(key, "string", defValue) { prefs.getString(key, defValue) }
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            read(key, "stringSet", defValues, defValues?.joinToString(",")) { prefs.getStringSet(key, defValues) }
        override fun getInt(key: String?, defValue: Int): Int = read(key, "int", defValue) { prefs.getInt(key, defValue) }
        override fun getLong(key: String?, defValue: Long): Long = read(key, "long", defValue) { prefs.getLong(key, defValue) }
        override fun getFloat(key: String?, defValue: Float): Float = read(key, "float", defValue) { prefs.getFloat(key, defValue) }
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = read(key, "boolean", defValue) { prefs.getBoolean(key, defValue) }
    }

    private companion object {
        val UNSAFE = Regex("[^A-Za-z0-9._-]")
    }
}

/** The Context a plugin gets. One per plugin, to know which preference files it opened. */
internal class PluginContext(base: Context, private val prefs: DevicePrefs) : ContextWrapper(base) {
    val openedPrefs: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        openedPrefs += name
        return prefs.open(name)
    }

    override fun getApplicationContext(): Context = this
}
