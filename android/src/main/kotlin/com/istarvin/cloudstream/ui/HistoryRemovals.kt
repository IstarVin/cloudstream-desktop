package com.istarvin.cloudstream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import desktop.api.HistoryEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal val HistoryEntry.key: String get() = "$provider\n$url"

/**
 * Removing a history entry deletes its progress for good, so the delete waits while Undo is offered (the web UI's
 * history-removal.svelte.ts). One entry waits at a time: removing another deletes the one before. [delete] reports its own
 * failures, and [scope] must outlive the screen.
 */
internal class HistoryRemovals(private val scope: CoroutineScope, private val delete: suspend (HistoryEntry) -> Unit) {
    /** Removed from view, not yet deleted: what Undo brings back. */
    var pending by mutableStateOf<HistoryEntry?>(null)
        private set
    private var deleting by mutableStateOf(emptySet<String>())

    /** Whether the list leaves this entry out. */
    fun hides(entry: HistoryEntry) = entry.key == pending?.key || entry.key in deleting

    fun add(entry: HistoryEntry) {
        commit()
        pending = entry
    }

    fun undo() {
        pending = null
    }

    /** Undo is no longer offered, or the screen is being left: delete what waits. */
    fun commit() {
        val entry = pending ?: return
        deleting = deleting + entry.key
        pending = null
        scope.launch {
            try {
                delete(entry)
            } finally {
                deleting = deleting - entry.key
            }
        }
    }
}
