package desktop.compat

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import desktop.api.PrefTypes

/** Each preference is stored as `{"t": type, "v": value}`, so ints, longs and floats survive a round trip. */
object PrefsCodec {
    private val mapper = ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)

    fun encode(values: Map<String, Any>): String =
        mapper.writeValueAsString(values.toSortedMap().mapValues { (_, v) -> mapOf("t" to PrefTypes.typeOf(v), "v" to v) })

    fun decode(text: String): Map<String, Any> {
        val root = runCatching { mapper.readValue(text, Map::class.java) }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, Any>()
        for ((k, entry) in root) {
            val m = entry as? Map<*, *> ?: continue
            val v = m["v"] ?: continue
            out[k.toString()] = PrefTypes.typed(m["t"]?.toString() ?: "string", v) ?: continue
        }
        return out
    }
}
