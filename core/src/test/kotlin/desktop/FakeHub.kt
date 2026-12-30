package desktop

import desktop.sync.Change
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.UUID

/** Stands in for the hub's store (hub/src/sync.ts), which has tests of its own. Pages are small here, so that there are some. */
class FakeHub(@Volatile var page: Int = 3) : AutoCloseable {
    private class Item(val change: Change, val seq: Long)

    private val items = LinkedHashMap<Pair<String, String>, Item>()
    private val staged = ArrayList<Change>()
    private var upload = ""
    private var seq = 0L
    var generation = UUID.randomUUID().toString()
        private set

    /** Answers every request with this status instead. */
    @Volatile var failing = 0
    /** How far its clock is ahead. */
    @Volatile var ahead = 0L
    /** Runs before a request is answered. */
    @Volatile var before: (path: String) -> Unit = {}

    val counts: Map<String, Int> get() = synchronized(this) { items.values.filter { it.change.value != null }.groupingBy { it.change.kind }.eachCount() }
    fun value(kind: String, key: String): String? = synchronized(this) { items[kind to key]?.change?.value }

    fun wipe() = synchronized(this) {
        items.clear()
        seq = 0
        generation = UUID.randomUUID().toString()
    }

    private val server = LocalServer { ex ->
        val body = Json.parseToJsonElement(ex.requestBody.readBytes().decodeToString()) as JsonObject
        val path = ex.requestURI.path.removePrefix("/api/server/")
        before(path)
        if (failing != 0) return@LocalServer ex.respond(failing, """{"error":"Out of order"}""", "application/json")
        val (code, answer) = synchronized(this) { answer(path, body) }
        ex.respond(code, answer.toString(), "application/json")
    }
    val url get() = server.url
    override fun close() = server.close()

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.changes(now: Long) = Json.decodeFromJsonElement<List<Change>>(getValue("changes")).map { if (it.changed > now + 5000) it.copy(changed = now + 5000) else it }

    private fun answer(path: String, body: JsonObject): Pair<Int, JsonObject> {
        val now = System.currentTimeMillis() + ahead
        fun said(vararg more: Pair<String, kotlinx.serialization.json.JsonElement>) =
            JsonObject(mapOf("generation" to JsonPrimitive(generation), "seq" to JsonPrimitive(seq), "now" to JsonPrimitive(now)) + more)
        val conflict = 409 to buildJsonObject { put("error", JsonPrimitive("Try again")) }
        return when (path) {
            "sync/status" -> 200 to said("counts" to Json.encodeToJsonElement(counts))
            "sync" -> {
                if (body.text("generation") != generation) return 200 to said("replaced" to JsonPrimitive(true))
                val before = seq
                for (c in body.changes(now)) if (c.changed > (items[c.kind to c.key]?.change?.changed ?: -1)) items[c.kind to c.key] = Item(c, ++seq)
                val since = body.getValue("since").jsonPrimitive.long
                val due = items.values.filter { it.seq in since + 1..before }.sortedBy { it.seq }
                val some = due.take(page)
                val more = due.size > some.size
                200 to said(
                    "changes" to Json.encodeToJsonElement(some.map { it.change }), "more" to JsonPrimitive(more),
                    "seq" to JsonPrimitive(if (more) some.last().seq else seq),
                )
            }
            "sync/replace" -> {
                if (body.text("generation") != generation) return conflict
                if (body.getValue("first").jsonPrimitive.boolean) { upload = body.text("upload"); staged.clear() }
                if (body.text("upload") != upload) return conflict
                staged += body.changes(now)
                if (body.getValue("last").jsonPrimitive.boolean) {
                    wipe()
                    staged.forEach { items[it.kind to it.key] = Item(it, ++seq) }
                    staged.clear()
                }
                200 to said()
            }
            else -> 404 to JsonObject(mapOf("error" to JsonNull))
        }
    }
}
