package desktop.api

/** The types a preference can have on Android, by the names [PrefEntry.type] uses. */
object PrefTypes {
    /** Converts a loosely typed value (from JSON or the settings form) to the stored type. */
    fun typed(type: String, v: Any): Any? = when (type) {
        "boolean" -> v as? Boolean ?: v.toString().toBooleanStrictOrNull()
        "int" -> (v as? Number)?.toInt() ?: v.toString().toIntOrNull()
        "long" -> (v as? Number)?.toLong() ?: v.toString().toLongOrNull()
        "float" -> (v as? Number)?.toFloat() ?: v.toString().toFloatOrNull()
        "stringSet" -> (v as? Collection<*>)?.map { it.toString() }?.toSet()
        else -> v.toString()
    }

    fun typeOf(v: Any): String = when (v) {
        is Boolean -> "boolean"
        is Int -> "int"
        is Long -> "long"
        is Float -> "float"
        is Set<*> -> "stringSet"
        else -> "string"
    }
}
