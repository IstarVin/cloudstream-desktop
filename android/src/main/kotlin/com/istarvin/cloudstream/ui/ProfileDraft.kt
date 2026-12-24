package com.istarvin.cloudstream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import desktop.api.Quality
import desktop.player.SourceProfile

/**
 * The edits to a source profile that aren't saved yet. The profile can change on another device meanwhile, so the edits
 * are laid over whatever is stored by then instead of replacing it.
 */
internal class ProfileDraft {
    /** The profile as edited; null when there are no edits. */
    var profile by mutableStateOf<SourceProfile?>(null)
        private set
    /** The stored profile the edits started from. */
    private var base: SourceProfile? = null
    /** What is on its way to the server. Edits made meanwhile start from it once it is stored. */
    private var sent by mutableStateOf<SourceProfile?>(null)
    val saving: Boolean get() = sent != null

    /** Edits the profile being edited, or [active] when there is none. */
    fun edit(active: SourceProfile, change: (SourceProfile) -> SourceProfile) = set(change(profile ?: active), base ?: active)

    fun discard() { if (!saving) set(null, null) }

    /** Takes over what has changed in the [stored] profiles. During a save that waits for [finish]. */
    fun rebase(stored: List<SourceProfile>) {
        if (saving) return
        val edited = profile ?: return
        val from = base ?: return
        val now = stored.firstOrNull { it.id == edited.id } ?: return
        if (now != from) set(rebaseProfile(edited, from, now), now)
    }

    /** Starts a save: the edits as a change to the stored profiles, or null when there is nothing to send. */
    fun send(): ((List<SourceProfile>) -> List<SourceProfile>)? {
        if (saving) return null
        val from = base ?: return null
        val edited = profile?.let { it.copy(name = it.name.trim().ifEmpty { "Profile ${it.id}" }) } ?: return null
        profile = edited
        sent = edited
        return { stored -> stored.map { if (it.id == edited.id) rebaseProfile(edited, from, it) else it } }
    }

    /** Ends the save. If it [succeeded], only what was edited since is still a draft. */
    fun finish(succeeded: Boolean, stored: List<SourceProfile>) {
        val from = if (succeeded) sent else base
        sent = null
        set(profile, from)
        rebase(stored)
    }

    /** Edits that come to nothing are none, but during a save they can be the way back from what is being stored. */
    private fun set(edited: SourceProfile?, from: SourceProfile?) {
        profile = edited?.takeIf { saving || (from != null && profileChanges(it, listOf(from)) > 0) }
        base = from.takeIf { profile != null }
    }
}

/** The priority a quality has in this profile, its own or the usual one. */
internal fun SourceProfile.priorityOf(quality: Quality) = qualityPriorities[quality.value] ?: quality.defaultPriority

/** How many values of [edited] differ from the saved profile it edits; 0 when there is no such profile any more. */
internal fun profileChanges(edited: SourceProfile, saved: List<SourceProfile>): Int {
    val old = saved.firstOrNull { it.id == edited.id } ?: return 0
    fun differing(a: Map<String, Int>, b: Map<String, Int>) = (a.keys + b.keys).count { a[it] != b[it] }
    return differing(edited.sourcePriorities, old.sourcePriorities) +
        differing(edited.keywordPriorities, old.keywordPriorities) +
        Quality.entries.count { edited.priorityOf(it) != old.priorityOf(it) } +
        listOf(
            edited.name.trim() != old.name,
            edited.hideFailedSources != old.hideFailedSources,
            edited.hideNegativeSources != old.hideNegativeSources,
        ).count { it }
}

/**
 * [edited], which started from [base], on top of the profile as it is [saved] now: only what was edited differs from it,
 * so saving doesn't undo what another device has changed meanwhile.
 */
internal fun rebaseProfile(edited: SourceProfile, base: SourceProfile, saved: SourceProfile): SourceProfile {
    fun <T> pick(edited: T, before: T, now: T) = if (edited == before) now else edited
    fun <K> merge(edited: Map<K, Int>, before: Map<K, Int>, now: Map<K, Int>): Map<K, Int> = buildMap {
        (now.keys + edited.keys).forEach { key -> pick(edited[key], before[key], now[key])?.let { put(key, it) } }
    }
    return saved.copy(
        name = pick(edited.name, base.name, saved.name),
        sourcePriorities = merge(edited.sourcePriorities, base.sourcePriorities, saved.sourcePriorities),
        qualityPriorities = merge(edited.qualityPriorities, base.qualityPriorities, saved.qualityPriorities),
        keywordPriorities = merge(edited.keywordPriorities, base.keywordPriorities, saved.keywordPriorities),
        hideFailedSources = pick(edited.hideFailedSources, base.hideFailedSources, saved.hideFailedSources),
        hideNegativeSources = pick(edited.hideNegativeSources, base.hideNegativeSources, saved.hideNegativeSources),
    )
}
