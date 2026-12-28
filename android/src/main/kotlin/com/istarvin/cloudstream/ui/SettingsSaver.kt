package com.istarvin.cloudstream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.istarvin.cloudstream.data.ServerSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Saves the server's settings and shows each change at once. Changes still on their way are laid over the server's last
 * answer, so a switch doesn't jump back while it saves, and returns to the stored value if the server refuses it.
 */
internal class SettingsSaver(private val send: suspend (JsonObject) -> ServerSettings) {
    private val turn = Mutex()
    private val pending = mutableListOf<(ServerSettings) -> ServerSettings>()
    private var saves = 0

    /** The server's last answer, without the changes still on their way. */
    var stored: ServerSettings? = null
        private set

    /** The settings as the screen should show them; null until they have loaded. */
    var shown by mutableStateOf<ServerSettings?>(null)
        private set

    /** Reads the settings again. An answer overtaken by a save is dropped: it could hold the value from before it. */
    suspend fun load(fetch: suspend () -> ServerSettings) {
        val before = saves
        val loaded = fetch()
        if (saves == before) {
            stored = loaded
            show()
        }
    }

    /** Sends [value] for the setting [key], showing [change] meanwhile. Throws when the server refuses it. */
    suspend fun save(key: String, value: JsonElement, change: (ServerSettings) -> ServerSettings) = submit(change) { JsonObject(mapOf(key to value)) }

    /**
     * The same for a setting that is sent whole when [change] is about a part of it, such as one of the profiles. [value]
     * is taken from settings that are [read] just before, as an old copy would undo changes made elsewhere.
     */
    suspend fun savePart(
        key: String, read: suspend () -> ServerSettings, value: (ServerSettings) -> JsonElement, change: (ServerSettings) -> ServerSettings,
    ) = savePart(read, { JsonObject(mapOf(key to value(it))) }, change)

    /** The same for several settings that have to change together, as the [patch] made of the changed settings. */
    suspend fun savePart(read: suspend () -> ServerSettings, patch: (ServerSettings) -> JsonObject, change: (ServerSettings) -> ServerSettings) =
        submit(change) { patch(change(read())) }

    private suspend fun submit(change: (ServerSettings) -> ServerSettings, patch: suspend () -> JsonObject) {
        saves++
        pending += change
        show()
        try {
            // One at a time: answers carry every setting, so an earlier one arriving late would undo a later change.
            turn.withLock { stored = send(patch()) }
        } finally {
            saves++
            pending -= change
            show()
        }
    }

    private fun show() {
        shown = stored?.let { pending.fold(it) { settings, change -> change(settings) } }
    }
}
