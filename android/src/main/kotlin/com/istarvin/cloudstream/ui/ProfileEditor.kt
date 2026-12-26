package com.istarvin.cloudstream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.json
import desktop.player.SourceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Picks and edits the server's source profiles, for the settings and for the pickers above a list of links. What it
 * sends goes through the [saver] of the screen it is on, so the links there are ranked by it at once.
 */
internal class ProfileEditor(
    private val saver: SettingsSaver,
    private val read: suspend () -> ServerSettings,
    private val scope: CoroutineScope,
    /** Says in a line what came of a save. */
    private val tell: (String) -> Unit,
    /** The server has answered a save, with all of its settings. */
    private val onAnswer: () -> Unit = {},
) {
    private val edits = ProfileDraft()

    /** The settings as the screen should show them; null until they have loaded. */
    val settings: ServerSettings? get() = saver.shown
    /** The profile with the edits that aren't saved yet; null when there are none. */
    val draft: SourceProfile? get() = edits.profile
    val saving: Boolean get() = edits.saving
    /** Source names added by hand. They are listed first, and aren't a change until their priority is one. */
    var addedSources by mutableStateOf(emptySet<String>())
        private set

    /** The profiles as the server has them, so edits stay a draft until their save has succeeded. */
    private val stored get() = saver.stored?.sourceProfiles.orEmpty()

    /** Lays the edits over what the [saver] has read or saved since. */
    fun rebase() = edits.rebase(stored)

    fun edit(change: (SourceProfile) -> SourceProfile) {
        edits.edit(settings?.activeProfile ?: return, change)
    }

    fun addSource(name: String) {
        addedSources = addedSources + name
    }

    val canUndoReset: Boolean get() = edits.canUndoReset
    fun reset() { edits.reset(settings?.activeProfile ?: return) }
    fun undoReset() { edits.undoReset(settings?.activeProfile ?: return) }

    fun discard() {
        if (saving) return
        edits.discard()
        addedSources = emptySet()
    }

    /** Makes the profile [id] the active one, on every device. */
    fun select(id: Int) {
        if (id == settings?.sourceProfile) return
        submit("Couldn't switch profile.") { saver.save("source_profile", JsonPrimitive(id)) { it.copy(sourceProfile = id) } }
    }

    /** Saves the edits. [onSaved] isn't called when the server refuses them: they are still there then. */
    fun save(onSaved: () -> Unit = {}) {
        val apply = edits.send() ?: return
        val name = draft?.name
        submit("Couldn't save the change.", done = { saved ->
            edits.finish(saved, stored)
            if (saved) {
                addedSources = emptySet()
                tell("$name saved")
                onSaved()
            }
        }) {
            saver.savePart("source_profiles", read, { json.encodeToJsonElement(it.sourceProfiles) }) {
                it.copy(sourceProfiles = apply(it.sourceProfiles))
            }
        }
    }

    private fun submit(failure: String, done: (Boolean) -> Unit = {}, send: suspend () -> Unit) {
        scope.launch {
            // The screen can be closed right after; the change is saved all the same.
            withContext(NonCancellable) {
                val saved = try {
                    send()
                    onAnswer()
                    rebase()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    tell("$failure ${e.userMessage()}")
                    false
                }
                done(saved)
            }
        }
    }
}
