package com.istarvin.cloudstream.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import desktop.api.Quality
import desktop.player.SourceProfile
import kotlinx.serialization.json.JsonPrimitive

private val Quality.label get() = when (this) {
    Quality.Unknown -> "Auto or unknown"
    Quality.P2160 -> "4K (2160p)"
    else -> "${value}p"
}

/** How many sources without a priority of their own are listed before the rest are folded away. */
private const val PlainSources = 6

private enum class Adding { Source, Keyword }

@Composable
internal fun PriorityPage(vm: SettingsViewModel) {
    val tv = LocalTv.current
    val s = (vm.settings as? Load.Ok)?.value
    val changes = vm.draft?.let { draft -> s?.let { profileChanges(draft, it.sourceProfiles) } } ?: 0
    val unsaved = changes > 0 || vm.savingProfile
    var adding by rememberSaveable { mutableStateOf<Adding?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val save = remember { FocusRequester() }
    var onPage by remember { mutableStateOf(false) }
    var onBar by remember { mutableStateOf(false) }
    // The bar can be a long way down the page: a remote gets to it with Back, which then leaves on the second press.
    // From the list or the tabs Back is theirs, or there would be no way out of a page with unsaved changes.
    BackHandler(enabled = tv && unsaved && onPage && !onBar) { save.requestFocus() }

    SettingsPageFrame(
        SettingsPage.Priority.title,
        intro = "A link's source, quality and keywords are added together. The highest total plays first, and " +
            "${SourceProfile.AUTO_PLAY_PRIORITY} or more starts auto-play right away.",
        modifier = Modifier.onFocusChanged { onPage = it.hasFocus },
        bottomBar = { if (unsaved) SaveBar(changes, vm, Modifier.onFocusChanged { onBar = it.hasFocus }, save) },
    ) {
        whenLoaded(vm) { settings ->
            // The one being edited, even if another device has switched profiles since.
            val saved = vm.draft?.let { draft -> settings.sourceProfiles.firstOrNull { it.id == draft.id } } ?: settings.activeProfile
            val shown = vm.draft ?: saved
            block("profile") {
                SettingsGroup(note = "Auto-play, fallback and the source pickers use this profile on every device. Switching keeps the current stream playing.") {
                    row {
                        ChoiceRow(
                            "Active profile", settings.sourceProfiles.map { it.id }, settings.sourceProfile,
                            { id -> settings.sourceProfiles.firstOrNull { it.id == id }?.name ?: "Profile $id" },
                            help = if (unsaved) "Save or discard your changes to switch." else null, enabled = !unsaved,
                        ) { id -> vm.save("source_profile", JsonPrimitive(id)) { it.copy(sourceProfile = id) } }
                    }
                }
            }

            // Ordered by what is saved, so a row stays where it is while its number changes.
            val names = (settings.sourceProfiles.flatMap { it.sourcePriorities.keys } + vm.addedSources + shown.sourcePriorities.keys).distinct()
            val (own, plain) = names.partition { it in saved.sourcePriorities || it in shown.sourcePriorities }
            val listed = own.sortedWith(compareByDescending<String> { saved.sourcePriorities[it] ?: Int.MAX_VALUE }.thenBy { it.lowercase() })
            val rest = plain.sortedBy { it.lowercase() }
            val folded = if (showAll || rest.size <= PlainSources) 0 else rest.size - PlainSources
            longGroup(
                listed + rest.take(rest.size - folded), { "source:$it" }, label = "Sources",
                note = "Sources that aren't listed count as 1. A name has to match the source's label exactly.",
                after = listOfNotNull(
                    if (folded > 0) ({ ActionRow("Show $folded more sources") { showAll = true } }) else null,
                    { ActionRow("Add a source", icon = Icons.Rounded.Add) { adding = Adding.Source } },
                ),
            ) { name ->
                val value = shown.sourcePriorities[name]
                PriorityRow(
                    name, value ?: 1, plain = value == null, note = changed(value, saved.sourcePriorities[name]),
                    extra = if (value == null) null else Extra(Icons.Rounded.Replay, "Put $name back to 1") {
                        vm.editProfile { it.copy(sourcePriorities = it.sourcePriorities - name) }
                    },
                    reserve = true,
                ) { n -> vm.editProfile { it.copy(sourcePriorities = it.sourcePriorities + (name to n)) } }
            }

            longGroup(Quality.entries.sortedByDescending { if (it == Quality.Unknown) -1 else it.value }, { "quality:${it.name}" }, label = "Quality") { q ->
                val value = shown.priorityOf(q)
                val before = saved.priorityOf(q)
                PriorityRow(
                    q.label, value, plain = value == q.defaultPriority,
                    note = if (value != before) "Changed" else if (value != q.defaultPriority) "Normally ${q.defaultPriority}" else null,
                    changed = value != before,
                ) { n -> vm.editProfile { it.copy(qualityPriorities = it.qualityPriorities + (q.value to n)) } }
            }

            val keywords = shown.keywordPriorities.keys.sortedBy { it.lowercase() }
            longGroup(
                keywords, { "keyword:$it" }, label = "Keywords",
                note = "Added when a link's name or source contains the word, to tell links from one source apart. For example, x265 at 5 and REMUX at −5.",
                after = if (keywords.size >= SourceProfile.MAX_KEYWORDS) emptyList()
                else listOf({ ActionRow("Add a keyword", icon = Icons.Rounded.Add) { adding = Adding.Keyword } }),
            ) { keyword ->
                val value = shown.keywordPriorities.getValue(keyword)
                PriorityRow(
                    keyword, value, note = changed(value, saved.keywordPriorities[keyword]),
                    extra = Extra(Icons.Rounded.Close, "Remove $keyword") { vm.editProfile { it.copy(keywordPriorities = it.keywordPriorities - keyword) } },
                ) { n -> vm.editProfile { it.copy(keywordPriorities = it.keywordPriorities + (keyword to n)) } }
            }

            block("hidden") {
                SettingsGroup(label = "Hidden links", note = "The stream that is playing always stays visible.") {
                    row {
                        SwitchRow("Hide links that failed", shown.hideFailedSources, help = "Until you play something else.") { on ->
                            vm.editProfile { it.copy(hideFailedSources = on) }
                        }
                    }
                    row {
                        SwitchRow("Hide links below 0", shown.hideNegativeSources, help = "Auto-play skips them too.") { on ->
                            vm.editProfile { it.copy(hideNegativeSources = on) }
                        }
                    }
                }
            }
            block("about") {
                SettingsGroup(label = "This profile") {
                    row { TextRow("Name", shown.name, placeholder = "Profile ${shown.id}", maxLength = 80, accept = { true }) { name -> vm.editProfile { it.copy(name = name) } } }
                    row {
                        val untouched = shown.copy(name = "") == SourceProfile(shown.id, "")
                        ActionRow("Start over", help = "Puts every priority and hidden-link setting back to normal.", enabled = !untouched) {
                            vm.editProfile { SourceProfile(it.id, it.name) }
                        }
                    }
                }
            }
        }
    }

    when (adding) {
        Adding.Source -> TextDialog(
            "Add a source", help = "It has to match the source's name in the links list exactly.", placeholder = "Source name", confirm = "Add",
            onDismiss = { adding = null },
        ) { name -> adding = null; vm.addSource(name) }
        Adding.Keyword -> TextDialog(
            "Add a keyword", help = "Counts for every link whose name or source contains it.", placeholder = "x265, REMUX…", confirm = "Add", maxLength = 100,
            onDismiss = { adding = null },
        ) { word ->
            adding = null
            vm.editProfile { p -> if (p.keywordPriorities.keys.any { it.equals(word, ignoreCase = true) }) p else p.copy(keywordPriorities = p.keywordPriorities + (word to 1)) }
        }
        null -> Unit
    }
}

private fun changed(value: Int?, before: Int?): String? = when {
    value == before -> null
    before == null -> "New"
    else -> "Changed"
}

/** A button after the number, to put it back or remove it. */
private class Extra(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** A priority and the buttons to change it. [plain] ones have their usual value and stay in the background. */
@Composable
private fun PriorityRow(
    label: String,
    value: Int,
    plain: Boolean = false,
    note: String? = null,
    changed: Boolean = note != null,
    extra: Extra? = null,
    /** Keeps the place of [extra] when there is none, so the numbers of a group line up. */
    reserve: Boolean = false,
    onChange: (Int) -> Unit,
) {
    // The name needs room of its own next to the controls; with a narrow screen or large text they go below it.
    val density = LocalDensity.current
    val room = with(density) { LocalWindowInfo.current.containerSize.width.toDp() } / density.fontScale
    val stacked = room < if (extra != null || reserve) 340.dp else 270.dp
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChange((value - 1).coerceAtLeast(-1000)) }, enabled = value > -1000, modifier = Modifier.tvFocusIndicator()) {
                Icon(Icons.Rounded.Remove, "Lower the priority of $label")
            }
            Text(
                "$value".replace('-', '−'), Modifier.widthIn(min = 32.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge.merge(TabularNumbers),
                color = if (value < 0) Palette.danger else if (plain) Palette.muted else Palette.text,
            )
            IconButton(onClick = { onChange((value + 1).coerceAtMost(1000)) }, enabled = value < 1000, modifier = Modifier.tvFocusIndicator()) {
                Icon(Icons.Rounded.Add, "Raise the priority of $label")
            }
            if (extra != null) IconButton(onClick = extra.onClick, modifier = Modifier.tvFocusIndicator()) {
                Icon(extra.icon, extra.label, Modifier.size(20.dp), tint = Palette.muted)
            } else if (reserve) Spacer(Modifier.size(48.dp))
        }
    }
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = if (plain && !changed) Palette.muted else Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = if (changed) Palette.warning else Palette.muted)
        }
    }
    val surface = Modifier.fillMaxWidth().clip(LocalRowShape.current).background(Palette.surface)
    if (stacked) Column(surface.padding(start = 16.dp, end = 4.dp, top = 10.dp)) {
        name(Modifier)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { controls() }
    } else Row(surface.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        name(Modifier.weight(1f).padding(end = 8.dp))
        controls()
    }
}

@Composable
private fun SaveBar(changes: Int, vm: SettingsViewModel, modifier: Modifier, save: FocusRequester) {
    // A control that turns disabled drops the remote's focus, so on TV they stay and only ignore presses.
    val enabled = LocalTv.current || !vm.savingProfile
    Column(modifier.fillMaxWidth().background(Palette.surface).padding(bottom = LocalBarSpace.current.bottom)) {
        HorizontalDivider(color = Palette.line)
        Row(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (vm.savingProfile) "Saving…" else "$changes unsaved ${if (changes == 1) "change" else "changes"}",
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = vm::discardProfile, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) { Text("Discard") }
            Button(
                onClick = vm::saveProfile, enabled = enabled, shape = MaterialTheme.shapes.control,
                modifier = Modifier.heightIn(min = 48.dp).focusRequester(save).tvFocusIndicator(onAccent = true),
            ) { Text("Save") }
        }
    }
}
