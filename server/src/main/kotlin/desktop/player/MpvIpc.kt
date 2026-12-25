package desktop.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

open class MpvError(message: String) : IOException(message)

/** mpv's JSON IPC over its unix socket: commands with request ids, and a stream of events. */
class MpvIpc private constructor(private val channel: SocketChannel, private val timeoutMs: Long) {
    private val log = LoggerFactory.getLogger(MpvIpc::class.java)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val ids = AtomicLong()
    private val _events = Channel<JsonObject>(Channel.UNLIMITED)
    /** Every event since the connection opened, in order and for one reader; `ipc-closed` is the last. None is dropped. */
    val events: ReceiveChannel<JsonObject> = _events
    @Volatile var closed = false
        private set

    private val reader = Thread({ readLoop() }, "mpv-ipc-reader").apply { isDaemon = true; start() }

    private fun readLoop() {
        try {
            Channels.newReader(channel, Charsets.UTF_8).buffered().useLines { lines ->
                for (line in lines) {
                    val msg = runCatching { Json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: continue
                    val id = (msg["request_id"] as? JsonPrimitive)?.long
                    if (id != null && "event" !in msg) {
                        pending.remove(id)?.complete(msg)
                    } else if ("event" in msg) {
                        _events.trySend(msg)
                    }
                }
            }
        } catch (e: IOException) {
            log.debug("mpv IPC closed: {}", e.message)
        } finally {
            closed = true
            pending.values.forEach { it.completeExceptionally(MpvError("mpv exited")) }
            _events.trySend(buildJsonObject { put("event", "ipc-closed") })
            _events.close()
        }
    }

    private fun send(obj: JsonObject) = synchronized(channel) {
        val bytes = (obj.toString() + "\n").toByteArray()
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) channel.write(buf)
    }

    /**
     * Runs a command and returns its `data`. Throws [MpvError] if mpv reports an error or doesn't answer. The command is
     * sent before this suspends, so commands reach mpv in the order they were called.
     */
    suspend fun command(vararg args: Any?): JsonElement = request(args, async = false, timeoutMs)

    /** [command] for one that fetches something: mpv answers other commands meanwhile, and it may take as long as a slow host does. */
    suspend fun commandAsync(vararg args: Any?): JsonElement = request(args, async = true, ASYNC_TIMEOUT_MS)

    private suspend fun request(args: Array<out Any?>, async: Boolean, timeout: Long): JsonElement {
        val id = ids.incrementAndGet()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val reply = try {
            // Checked after registering: the reader fails what is pending once it has set this.
            if (closed) throw MpvError("mpv is not running")
            try {
                send(buildJsonObject {
                    put("command", JsonArray(args.map(::toJson)))
                    put("request_id", id)
                    if (async) put("async", true)
                })
            } catch (e: IOException) {
                throw MpvError("mpv is not running")
            }
            // Not withTimeout: callers take its exception for their own cancellation.
            withTimeoutOrNull(timeout) { deferred.await() } as JsonObject? ?: throw MpvError("${args.firstOrNull()}: mpv didn't answer")
        } finally {
            pending.remove(id)
        }
        val error = reply["error"]?.jsonPrimitive?.content
        if (error != "success") throw MpvError("${args.firstOrNull()}: $error")
        return reply["data"] ?: JsonNull
    }

    /** Fire-and-forget variant for commands whose result doesn't matter (OSD messages, script messages). */
    fun post(vararg args: Any?) {
        if (closed) return
        runCatching {
            send(buildJsonObject {
                put("command", JsonArray(args.map(::toJson)))
            })
        }
    }

    fun close() {
        runCatching { channel.close() }
    }

    companion object {
        private const val ASYNC_TIMEOUT_MS = 60_000L

        fun connect(socket: Path, timeoutMs: Long = 10_000): MpvIpc {
            val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
            ch.connect(UnixDomainSocketAddress.of(socket))
            return MpvIpc(ch, timeoutMs)
        }

        private fun toJson(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to toJson(x) })
            is List<*> -> JsonArray(v.map(::toJson))
            else -> JsonPrimitive(v.toString())
        }
    }
}
