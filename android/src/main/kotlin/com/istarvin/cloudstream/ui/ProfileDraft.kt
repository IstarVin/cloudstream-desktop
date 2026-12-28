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
    /** What [undo] takes back, until the next edit. */
    var replaced by mutableStateOf<Replaced?>(null)
        private set
    val saving: Boolean get() = sent != null

    /** Edits the profile being edited, or [active] when there is none. */
    fun edit(active: SourceProfile, change: (SourceProfile) -> SourceProfile) = set(change(profile ?: active), base ?: active)

    /** Puts everything but the name back to normal. */
    fun reset(active: SourceProfile) = replace(active, SourceProfile(), from = null)

    /** Puts everything in [source] but its name in the place of the profile's own. */
    fun copy(active: SourceProfile, source: SourceProfile) = replace(active, source, from = source.name)

    private fun replace(active: SourceProfile, source: SourceProfile, from: String?) {
        val before = profile ?: active
        edit(active) { source.copy(id = it.id, name = it.name) }
        if (profile != null) replaced = Replaced(before, from)
    }

    fun undo(active: SourceProfile) {
        val before = replaced?.before ?: return
        edit(active) { before }
    }

    fun discard() { if (!saving) set(null, null) }

    /** Takes over what has changed in the [stored] profiles. During a save that waits for [finish]. */
    fun rebase(stored: List<SourceProfile>) {
        if (saving) return
        val edited = profile ?: return
        val from = base ?: return
        val now = stored.firstOrNull { it.id == edited.id }
        // Deleted on another device, and the edits with it.
        if (now == null) {
            if (stored.isNotEmpty()) set(null, null)
            return
        }
        if (now == from) return
        val before = replaced?.let { it.copy(before = rebaseProfile(it.before, from, now)) }
        set(rebaseProfile(edited, from, now), now)
        if (profile != null) replaced = before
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
        replaced = null
    }
}

/** The profile as it was [before] all of it was replaced: by the entries of the profile named [from], or by a reset when that is null. */
internal data class Replaced(val before: SourceProfile, val from: String?)

/** What a source counts as when the profile doesn't list it. */
internal const val UsualSource = 1

/** Sources that count the same, so that they share a row in the table of what plays first. */
internal data class PriorityLevel(val value: Int, val sources: List<String>) {
    /** Every source the profile doesn't list is on this level too. */
    val rest: Boolean get() = value == UsualSource
}

/** The profile's sources by what they count as, best first. The level of the unlisted sources is always there. */
internal fun SourceProfile.levels(): List<PriorityLevel> =
    (sourcePriorities.entries.groupBy({ it.value }, { it.key }) + if (UsualSource in sourcePriorities.values) emptyMap() else mapOf(UsualSource to emptyList()))
        .map { (value, names) -> PriorityLevel(value, names.sortedBy { it.lowercase() }) }.sortedByDescending { it.value }

/** At most [count] of the levels: the best, the unlisted sources and the worst say the most. */
internal fun List<PriorityLevel>.folded(count: Int): List<PriorityLevel> {
    if (size <= count) return this
    val kept = (listOfNotNull(firstOrNull { it.rest }, last()) + this).distinct().take(count)
    return filter { it in kept }
}

/** With [name] at [value]. Back at the usual value it leaves the profile, unless the [saved] one has it listed at that. */
internal fun SourceProfile.withSource(name: String, value: Int, saved: SourceProfile): SourceProfile = copy(
    sourcePriorities = if (value == UsualSource && saved.sourcePriorities[name] != UsualSource) sourcePriorities - name
    else sourcePriorities + (name to value),
)

/** Whether the profile has nothing but usual values, whatever its name. */
internal val SourceProfile.isUsual: Boolean
    get() = sourcePriorities.isEmpty() && keywordPriorities.isEmpty() && !hideFailedSources && !hideNegativeSources &&
        autoPlayPriority == SourceProfile.AUTO_PLAY_PRIORITY &&
        Quality.entries.all { priorityOf(it) == it.defaultPriority }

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
            edited.autoPlayPriority != old.autoPlayPriority,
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
        autoPlayPriority = pick(edited.autoPlayPriority, base.autoPlayPriority, saved.autoPlayPriority),
    )
}
