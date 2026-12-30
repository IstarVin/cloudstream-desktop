package desktop.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** The hub couldn't be reached or refused. The message is for people. */
class HubFailure(message: String, val status: Int = 0) : RuntimeException(message)

/** Where the hub is and what this server signs its requests with. The key never leaves through the API. */
@Serializable
data class HubAccess(val url: String, val key: String, val serverId: String) {
    companion object {
        private val KEY = Regex("csk_[a-f0-9]{64}")

        /** Throws when [url] or [key] can't be right. The key only ever goes out encrypted, or to this very machine. */
        fun of(url: String, key: String, serverId: String): HubAccess {
            val uri = runCatching { URI(url.trim().trimEnd('/')) }.getOrNull()
            require(uri?.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.path.isNullOrEmpty()) {
                "Enter the hub's address, like https://cloudstream-auth.example.workers.dev"
            }
            require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1"))) { "The hub's address must start with https://" }
            require(KEY.matches(key.trim())) { "That isn't an API key. Make one on the hub's Servers page; it starts with csk_" }
            return HubAccess(uri.toString(), key.trim(), serverId)
        }
    }
}

/** The requests a server makes to the hub, see docs/SYNC.md. */
class HubClient(private val access: HubAccess, private val serverName: String, private val http: OkHttpClient = defaultClient) {
    @Serializable
    data class Status(val generation: String, val seq: Long, val now: Long, val counts: Map<String, Int> = emptyMap())

    @Serializable
    data class Answer(
        val generation: String, val now: Long, val seq: Long = 0, val changes: List<Change> = emptyList(), val more: Boolean = false,
        /** The hub's data isn't what the server was part of any more. Nothing was taken. */
        val replaced: Boolean = false,
    )

    @Serializable
    private data class SyncRequest(val serverId: String, val serverName: String, val generation: String, val since: Long, val changes: List<Change>)

    @Serializable
    private data class ReplaceRequest(
        val serverId: String, val serverName: String, val generation: String, val upload: String, val first: Boolean, val last: Boolean, val changes: List<Change>,
    )

    @Serializable
    private data class StatusRequest(val serverId: String, val serverName: String)

    suspend fun status(): Status = post("sync/status", json.encodeToString(StatusRequest(access.serverId, serverName)))

    suspend fun sync(generation: String, since: Long, changes: List<Change>): Answer =
        post("sync", json.encodeToString(SyncRequest(access.serverId, serverName, generation, since, changes)))

    /** One batch of an [upload] that takes the place of everything with its [last]. */
    suspend fun replace(generation: String, upload: String, first: Boolean, last: Boolean, changes: List<Change>): Answer =
        post("sync/replace", json.encodeToString(ReplaceRequest(access.serverId, serverName, generation, upload, first, last, changes)))

    private suspend inline fun <reified T> post(path: String, body: String): T = json.decodeFromString(send(path, body))

    private suspend fun send(path: String, body: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${access.url}/api/server/$path")
            .header("Authorization", "Bearer ${access.key}")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        try {
            http.newCall(request).execute().use { response ->
                val text = response.body.string()
                val answer = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull()
                if (response.isSuccessful && answer != null) return@use text
                val said = answer?.get("error")?.jsonPrimitive?.contentOrNull
                throw HubFailure(
                    when {
                        response.code == 401 -> "The hub doesn't accept this server's API key"
                        // A Worker from before sync, or no hub at all.
                        response.code == 404 || answer == null -> "There is no hub with sync at ${access.url}"
                        else -> said ?: "The hub answered with an error (${response.code})"
                    },
                    response.code,
                )
            }
        } catch (e: IOException) {
            throw HubFailure("Can't reach the hub: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private companion object {
        // A deleted item is one with "value": null, so nulls are written.
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** The key goes to the address that was entered and nowhere else. */
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()
        }
    }
}
