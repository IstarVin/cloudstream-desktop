package com.istarvin.cloudstream.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.istarvin.cloudstream.data.ServerSettings
import desktop.api.Quality
import desktop.player.SourceProfile
import kotlinx.coroutines.launch

private val Quality.label get() = when (this) {
    Quality.Unknown -> "Auto or unknown"
    Quality.P2160 -> "4K (2160p)"
    else -> "${value}p"
}

/** How many levels the table shows before the ones in the middle are folded away. */
private const val TableRows = 5

private enum class Adding { Source, Keyword }

/** The rows of the Sources group. */
private sealed interface SourceItem {
    val key: String

    data object Find : SourceItem { override val key = "sources:find" }
    data object None : SourceItem { override val key = "sources:none" }
    data class Source(val name: String) : SourceItem { override val key = "source:$name" }
    /** Opens and closes the sources without a priority of their own. */
    data class Others(val count: Int) : SourceItem { override val key = "sources:others" }
    data class Add(val name: String) : SourceItem { override val key = "sources:add" }
}

@Composable
internal fun PriorityPage(vm: SettingsViewModel) = PriorityPage(vm.profiles) { content -> whenLoaded(vm, content) }

/** The page for the profiles of [profiles]. [groups] draws what it is given once the settings are there. */
@Composable
internal fun PriorityPage(
    profiles: ProfileEditor,
    /** Sources to offer besides those the profiles name. */
    knownSources: List<String> = emptyList(),
    onSaved: () -> Unit = {},
    groups: LazyListScope.(LazyListScope.(ServerSettings) -> Unit) -> Unit,
) {
    val tv = LocalTv.current
    val s = profiles.settings
    val changes = profiles.draft?.let { draft -> s?.let { profileChanges(draft, it.sourceProfiles) } } ?: 0
    val unsaved = changes > 0 || profiles.saving
    var adding by rememberSaveable { mutableStateOf<Adding?>(null) }
    var deleting by rememberSaveable { mutableStateOf<Int?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var othersOpen by rememberSaveable { mutableStateOf(false) }
    var allLevels by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // The table keeps its height while the profile is edited, even if it has fewer rows then.
    var tableHeight by remember { mutableIntStateOf(0) }
    val save = remember { FocusRequester() }
    var onPage by remember { mutableStateOf(false) }
    var onBar by remember { mutableStateOf(false) }
    // The bar can be a long way down the page: a remote gets to it with Back, which then leaves on the second press.
    // From the list or the tabs Back is theirs, or there would be no way out of a page with unsaved changes.
    BackHandler(enabled = tv && unsaved && onPage && !onBar) { save.requestFocus() }

    /** Edits the profile from the row [key], which stays where it is although what is above it can grow. */
    fun edit(key: String, change: (SourceProfile) -> SourceProfile) {
        list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { list.requestScrollToItem(it.index, -it.offset) }
        profiles.edit(change)
    }

    SettingsPageFrame(
        SettingsPage.Priority.title,
        intro = if (LocalOnDevice.current) "Which sources and qualities play first."
        else "Which sources and qualities play first, on every device that uses this server.",
        modifier = Modifier.onFocusChanged { onPage = it.hasFocus },
        bottomBar = { if (unsaved) SaveBar(changes, profiles, onSaved, Modifier.onFocusChanged { onBar = it.hasFocus }, save) },
        state = list,
    ) {
        groups { settings ->
            // The one being edited, even if another device has switched profiles since.
            val saved = profiles.draft?.let { draft -> settings.sourceProfiles.firstOrNull { it.id == draft.id } } ?: settings.activeProfile
            val shown = profiles.draft ?: saved
            block("profile") {
                SettingsGroup(note = "Auto-play, fallback and the source pickers use this profile. Switching keeps the current stream playing.") {
                    row {
                        ChoiceRow(
                            "Active profile", settings.sourceProfiles.map { it.id }, shown.id,
                            { id -> settings.sourceProfiles.firstOrNull { it.id == id }?.name ?: "Profile $id" },
                            help = if (unsaved) "Save or discard your changes to switch." else null, enabled = !unsaved,
                        ) { id -> profiles.select(id) }
                    }
                    val others = settings.sourceProfiles.filter { it.id != shown.id }
                    if (others.isNotEmpty()) row {
                        // One row for both, so that a remote stays on it.
                        val from = profiles.replaced?.from
                        var choosing by rememberSaveable { mutableStateOf(false) }
                        ActionRow(
                            if (from != null) "Undo the copy" else "Copy from another profile",
                            help = if (from != null) "Copied from $from. Nothing is saved until you save this profile."
                            else "Replaces everything in this profile but its name.",
                        ) {
                            tableHeight = 0
                            if (from != null) profiles.undo() else choosing = true
                        }
                        if (choosing) ChoiceSheet(
                            "Copy from", others.map { it.id }, null, { id -> others.firstOrNull { it.id == id }?.name.orEmpty() }, onDismiss = { choosing = false },
                        ) { id ->
                            choosing = false
                            id?.let(profiles::copyFrom)
                        }
                    }
                    if (settings.sourceProfiles.size < SourceProfile.MAX_COUNT) row {
                        ActionRow("Add a profile", enabled = !unsaved) { profiles.add() }
                    }
                }
            }

            block("table") {
                val levels = shown.levels()
                // A remote can't scroll through a table that is one stop and taller than the screen.
                val rows = if (allLevels && !tv) levels else levels.folded(TableRows)
                SettingsGroup(
                    label = "What plays first",
                    note = "A link's source and quality are added together, and its keywords on top. The highest total plays first.",
                ) {
                    row {
                        PriorityTable(
                            shown, rows, missing = if (tv) levels.size - rows.size else 0, autoplay = settings.autoplayBest,
                            Modifier.heightIn(min = if (unsaved) with(density) { tableHeight.toDp() } else 0.dp)
                                .onSizeChanged { tableHeight = it.height },
                        )
                    }
                    if (!tv && levels.size > TableRows) row {
                        FoldRow(if (allLevels) "Show fewer" else "Show ${levels.size - TableRows} more", allLevels) {
                            tableHeight = 0
                            allLevels = !allLevels
                        }
                    }
                }
            }

            block("autoplay") {
                SettingsGroup(
                    note = if (settings.autoplayBest) "The first link to reach this total plays right away. If none does, the best one plays once all links are in."
                    else "Has no effect while playing the best link automatically is off.",
                ) {
                    row {
                        val usual = shown.autoPlayPriority == SourceProfile.AUTO_PLAY_PRIORITY
                        PriorityRow(
                            "Auto-play score", shown.autoPlayPriority, plain = usual, was = was(shown.autoPlayPriority, saved.autoPlayPriority),
                            note = if (usual) null else "Normally ${SourceProfile.AUTO_PLAY_PRIORITY}", spoken = "the auto-play score",
                            extra = if (usual) null else Extra(Lucide.RotateCcw, "Put the auto-play score back to ${SourceProfile.AUTO_PLAY_PRIORITY}") {
                                edit("autoplay") { it.copy(autoPlayPriority = SourceProfile.AUTO_PLAY_PRIORITY) }
                            },
                        ) { n -> edit("autoplay") { it.copy(autoPlayPriority = n) } }
                    }
                }
            }

            // Which part a source is in and its place there follow what is saved, so that a row never moves away while
            // its number changes.
            val names = (knownSources + profiles.addedSources + settings.sourceProfiles.flatMap { it.sourcePriorities.keys } + shown.sourcePriorities.keys).distinct()
            val wanted = query.trim()
            val (own, others) = names.filter { it.contains(wanted, ignoreCase = true) }.partition { it in saved.sourcePriorities || it in profiles.addedSources }
            val sources = buildList {
                add(SourceItem.Find)
                own.sortedWith(compareByDescending<String> { saved.sourcePriorities[it] ?: Int.MAX_VALUE }.thenBy { it.lowercase() })
                    .forEach { add(SourceItem.Source(it)) }
                if (own.isEmpty() && wanted.isEmpty()) add(SourceItem.None)
                // One or two aren't worth a row that opens them.
                val fold = others.size > 2 && wanted.isEmpty()
                if (fold) add(SourceItem.Others(others.size))
                others.sortedBy { it.lowercase() }.filter { !fold || othersOpen || it in shown.sourcePriorities }.forEach { add(SourceItem.Source(it)) }
                if (wanted.isNotEmpty() && wanted !in names) add(SourceItem.Add(wanted))
            }
            longGroup(sources, { it.key }, label = "Sources", note = "Sources that aren't listed count as $UsualSource.") { item ->
                when (item) {
                    SourceItem.Find ->
                        // Typing on a TV covers what it would find, so there a name is only typed to add it.
                        if (tv) ActionRow("Add a source", icon = Lucide.Plus) { adding = Adding.Source }
                        else FindSourceRow(
                            query, { query = it },
                            onFocus = {
                                // To the top, or the keyboard would cover what is found.
                                val at = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.key }?.index
                                if (at != null) scope.launch { list.animateScrollToItem(at) }
                            },
                        ) {
                            if (wanted.isNotEmpty() && own.isEmpty() && others.isEmpty()) { profiles.addSource(wanted); query = "" }
                        }
                    SourceItem.None -> SettingRow("Every source counts as $UsualSource", help = "Add the ones you prefer or want to avoid.")
                    is SourceItem.Others -> FoldRow("${item.count} other sources", othersOpen) { othersOpen = !othersOpen }
                    is SourceItem.Add -> ActionRow("Add “${item.name}”", help = "Has to match the name in an episode's list of sources exactly.", icon = Lucide.Plus) {
                        profiles.addSource(item.name)
                        query = ""
                    }
                    is SourceItem.Source -> {
                        val name = item.name
                        val value = shown.sourcePriorities[name]
                        PriorityRow(
                            name, value ?: UsualSource, plain = value == null, was = was(value, saved.sourcePriorities[name]),
                            extra = if (value == null) null else Extra(Lucide.RotateCcw, "Put $name back to $UsualSource") {
                                edit(item.key) { it.copy(sourcePriorities = it.sourcePriorities - name) }
                            },
                        ) { n -> edit(item.key) { it.withSource(name, n, saved) } }
                    }
                }
            }

            longGroup(Quality.entries.sortedByDescending { if (it == Quality.Unknown) -1 else it.value }, { "quality:${it.name}" }, label = "Quality") { q ->
                val key = "quality:${q.name}"
                val value = shown.priorityOf(q)
                val usual = value == q.defaultPriority
                PriorityRow(
                    q.label, value, plain = usual, was = was(value, saved.priorityOf(q)),
                    note = if (usual) null else "Normally ${minus(q.defaultPriority)}",
                    extra = if (usual) null else Extra(Lucide.RotateCcw, "Put ${q.label} back to ${minus(q.defaultPriority)}") {
                        edit(key) { it.copy(qualityPriorities = it.qualityPriorities - q.value) }
                    },
                ) { n -> edit(key) { it.copy(qualityPriorities = it.qualityPriorities + (q.value to n)) } }
            }

            val keywords = shown.keywordPriorities.keys.sortedBy { it.lowercase() }
            longGroup(
                keywords, { "keyword:$it" }, label = "Keywords",
                note = "Added when a link's name or source contains the word, to tell links from one source apart. For example, x265 at 5 and REMUX at −5.",
                after = if (keywords.size >= SourceProfile.MAX_KEYWORDS) emptyList()
                else listOf({ ActionRow("Add a keyword", icon = Lucide.Plus) { adding = Adding.Keyword } }),
            ) { keyword ->
                val key = "keyword:$keyword"
                val value = shown.keywordPriorities.getValue(keyword)
                PriorityRow(
                    keyword, value, was = was(value, saved.keywordPriorities[keyword]),
                    extra = Extra(Lucide.X, "Remove $keyword") { profiles.edit { it.copy(keywordPriorities = it.keywordPriorities - keyword) } },
                ) { n -> edit(key) { it.copy(keywordPriorities = it.keywordPriorities + (keyword to n)) } }
            }

            block("hidden") {
                SettingsGroup(label = "Hidden links", note = "The stream that is playing always stays visible.") {
                    row {
                        SwitchRow("Hide links that failed", shown.hideFailedSources, help = "Until you play something else.") { on ->
                            edit("hidden") { it.copy(hideFailedSources = on) }
                        }
                    }
                    row {
                        SwitchRow("Hide links below 0", shown.hideNegativeSources, help = "Auto-play skips them too.") { on ->
                            edit("hidden") { it.copy(hideNegativeSources = on) }
                        }
                    }
                }
            }
            block("about") {
                SettingsGroup(label = "This profile") {
                    row { TextRow("Name", shown.name, placeholder = "Profile ${shown.id}", maxLength = 80, accept = { true }) { name -> profiles.edit { it.copy(name = name) } } }
                    row {
                        // One row for both, so that a remote stays on it.
                        val undo = profiles.replaced?.let { it.from == null } == true
                        ActionRow(
                            if (undo) "Undo the reset" else "Start over",
                            help = if (undo) "Nothing is saved until you save this profile." else "Puts every priority and hidden-link setting back to normal.",
                            enabled = undo || !shown.isUsual,
                        ) {
                            tableHeight = 0
                            if (undo) profiles.undo() else profiles.reset()
                        }
                    }
                    if (settings.sourceProfiles.size > 1) row {
                        ActionRow("Delete this profile", tone = Tone.Danger, enabled = !profiles.saving) { deleting = shown.id }
                    }
                }
            }
        }
    }

    val leaving = s?.sourceProfiles?.firstOrNull { it.id == deleting }
    if (leaving != null) ConfirmDialog(
        "Delete ${leaving.name}?", deletionText(leaving.id, s, unsaved), "Delete", onDismiss = { deleting = null },
    ) {
        deleting = null
        profiles.delete(leaving.id)
    }

    when (adding) {
        Adding.Source -> TextDialog(
            "Add a source", help = "It has to match the name in an episode's list of sources exactly.", placeholder = "Source name", confirm = "Add",
            onDismiss = { adding = null },
        ) { name ->
            adding = null
            val listed = (knownSources + s?.sourceProfiles.orEmpty().flatMap { it.sourcePriorities.keys }).firstOrNull { it.equals(name, ignoreCase = true) }
            profiles.addSource(listed ?: name)
        }
        Adding.Keyword -> TextDialog(
            "Add a keyword", help = "Counts for every link whose name or source contains it.", placeholder = "x265, REMUX…", confirm = "Add", maxLength = 100,
            onDismiss = { adding = null },
        ) { word ->
            adding = null
            profiles.edit { p -> if (p.keywordPriorities.keys.any { it.equals(word, ignoreCase = true) }) p else p.copy(keywordPriorities = p.keywordPriorities + (word to 1)) }
        }
        null -> Unit
    }
}

/** What deleting the profile [id] of [settings] comes to. */
private fun deletionText(id: Int, settings: ServerSettings, unsaved: Boolean): String {
    val after = settings.withoutProfile(id)
    val next = after.sourceProfiles.first().name
    val moves = when ((after.sourceProfile != settings.sourceProfile) to (after.downloadSourceProfile != settings.downloadSourceProfile)) {
        true to true -> " Playback and downloads switch to $next."
        true to false -> " Playback switches to $next."
        false to true -> " Downloads switch to $next."
        else -> ""
    }
    return "Its priorities are lost on every device${if (unsaved) ", and so are your unsaved changes" else ""}.$moves"
}

private fun minus(n: Int) = "$n".replace('-', '−')

/** What a value was before it was edited, if it was. */
private fun was(value: Int?, before: Int?): String? = when {
    value == before -> null
    before == null -> "New"
    else -> "Was ${minus(before)}"
}

/** Shows or hides the rows that belong to it. */
@Composable
private fun FoldRow(label: String, open: Boolean, onClick: () -> Unit) {
    SettingRow(label, Modifier.semantics { stateDescription = if (open) "Expanded" else "Collapsed" }, onClick = onClick) {
        Icon(if (open) Lucide.ChevronUp else Lucide.ChevronDown, null, Modifier.size(20.dp), tint = Palette.muted)
    }
}

/** Narrows the sources down to what is typed. The keyboard's Done adds it when there is none of that name. */
@Composable
private fun FindSourceRow(query: String, onQuery: (String) -> Unit, onFocus: () -> Unit, onDone: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    Box(Modifier.fillMaxWidth().clip(LocalRowShape.current).background(cardColor()).rowDivider().padding(horizontal = 16.dp, vertical = 12.dp)) {
        RemoteTextField(
            query, { onQuery(it.replace("\n", "").take(200)) },
            Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) onFocus() }.semantics { contentDescription = "Find or add a source" }, singleLine = true,
            placeholder = { Text("Find or add a source") },
            leadingIcon = { Icon(Lucide.Search, null, Modifier.size(20.dp), tint = Palette.muted) },
            trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = { onQuery("") }) { Icon(Lucide.X, "Clear", Modifier.size(20.dp)) } }),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); onDone() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.surface2, unfocusedContainerColor = Palette.surface2,
                unfocusedBorderColor = Palette.line, focusedBorderColor = Palette.accent,
            ),
        )
    }
}

/** The qualities most links have, best first; [wide] ones only where there is room. */
private enum class TableColumn(val quality: Quality, val label: String, val wide: Boolean = false) {
    Uhd(Quality.P2160, "4K"), Qhd(Quality.P1440, "1440p", wide = true), Fhd(Quality.P1080, "1080p"),
    Hd(Quality.P720, "720p"), Sd(Quality.P480, "480p"), Auto(Quality.Unknown, "Auto"),
}

/**
 * What a profile's numbers come to: the total of each source with each quality. [missing] levels are said to be left
 * out. With [autoplay], totals that start it at once are marked.
 */
@Composable
private fun PriorityTable(profile: SourceProfile, rows: List<PriorityLevel>, missing: Int, autoplay: Boolean, modifier: Modifier) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(LocalRowShape.current).background(cardColor()).rowDivider()
            // A remote only scrolls to what takes the focus.
            .then(if (LocalTv.current) Modifier.tvRowFocus().focusable() else Modifier).then(modifier)
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 14.dp),
    ) {
        val columns = TableColumn.entries.filter { !it.wide || maxWidth >= 500.dp }
        val number = MaterialTheme.typography.bodyMedium.merge(TabularNumbers)
        Column {
            Row(Modifier.heightIn(min = 36.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(NameWeight))
                columns.forEach {
                    Text(it.label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.muted, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
                }
            }
            rows.forEach { level ->
                val name = if (!level.rest) level.sources.first() else if (rows.size > 1 || level.sources.isNotEmpty()) "Any other source" else "Any source"
                val more = if (level.rest) 0 else level.sources.size - 1
                val totals = columns.map { level.value + profile.priorityOf(it.quality) }
                val said = columns.zip(totals).joinToString { (column, total) -> "${column.label} $total" }
                Row(
                    Modifier.heightIn(min = 44.dp).padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = "$name${if (more > 0) " and $more more" else ""}: $said" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(NameWeight).padding(end = 8.dp)) {
                        Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium, lineHeight = 18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (more > 0) Text("and $more more", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal), color = Palette.muted)
                    }
                    totals.forEach { total ->
                        val now = autoplay && total >= profile.autoPlayPriority
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(
                                minus(total),
                                Modifier.widthIn(min = 32.dp).clip(TotalShape).background(if (now) Palette.accentSoft else Color.Transparent).padding(horizontal = 4.dp, vertical = 6.dp),
                                style = if (now) number.copy(fontWeight = FontWeight.SemiBold) else number,
                                color = if (now) Palette.accent else if (total < 0) Palette.danger else Palette.muted,
                                textDecoration = if (total < 0 && profile.hideNegativeSources) TextDecoration.LineThrough else null,
                                textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                            )
                        }
                    }
                }
            }
            val legend = MaterialTheme.typography.bodySmall
            if (missing > 0) Text("$missing more in between", Modifier.padding(top = 6.dp), style = legend, color = Palette.muted)
            if (autoplay) Row(
                Modifier.padding(top = 10.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    minus(profile.autoPlayPriority), Modifier.clip(TotalShape).background(Palette.accentSoft).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = legend.merge(TabularNumbers).copy(fontWeight = FontWeight.SemiBold), color = Palette.accent,
                )
                Text("or more starts auto-play right away", style = legend, color = Palette.muted)
            }
        }
    }
}

/** The names' part of the table's width, against 1 for each quality. */
private const val NameWeight = 2.6f
private val TotalShape = RoundedCornerShape(8.dp)

/** A button after the number, to put it back or remove it. */
private class Extra(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** A priority and the buttons to change it. [plain] ones have their usual value and stay in the background. */
@Composable
private fun PriorityRow(
    label: String,
    value: Int,
    plain: Boolean = false,
    /** What it was, when it was edited. */
    was: String? = null,
    note: String? = null,
    /** Its place is kept when there is none, so that the numbers of all rows line up. */
    extra: Extra? = null,
    /** What the number is, for screen readers. */
    spoken: String = "the priority of $label",
    onChange: (Int) -> Unit,
) {
    // The name needs room of its own next to the controls; with a narrow screen or large text they go below it.
    val density = LocalDensity.current
    val room = with(density) { LocalWindowInfo.current.containerSize.width.toDp() } / density.fontScale
    val stacked = room < 340.dp
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChange((value - 1).coerceAtLeast(-1000)) }, enabled = value > -1000, modifier = Modifier.tvFocusIndicator()) {
                Icon(Lucide.Minus, "Lower $spoken")
            }
            Text(
                minus(value), Modifier.widthIn(min = 32.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge.merge(TabularNumbers),
                color = if (value < 0) Palette.danger else if (plain) Palette.muted else Palette.text,
            )
            IconButton(onClick = { onChange((value + 1).coerceAtMost(1000)) }, enabled = value < 1000, modifier = Modifier.tvFocusIndicator()) {
                Icon(Lucide.Plus, "Raise $spoken")
            }
            if (extra != null) IconButton(onClick = extra.onClick, modifier = Modifier.tvFocusIndicator()) {
                Icon(extra.icon, extra.label, Modifier.size(20.dp), tint = Palette.muted)
            } else Spacer(Modifier.size(48.dp))
        }
    }
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(label, style = rowTitleStyle(), color = if (plain && was == null) Palette.muted else Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            (was ?: note)?.let { Text(it, style = rowHelpStyle(), color = if (was != null) Palette.warning else Palette.muted) }
        }
    }
    val surface = Modifier.fillMaxWidth().clip(LocalRowShape.current).background(cardColor()).rowDivider()
    if (stacked) Column(surface.padding(start = 16.dp, end = 4.dp, top = 10.dp)) {
        name(Modifier)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { controls() }
    } else Row(surface.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        name(Modifier.weight(1f).padding(end = 8.dp))
        controls()
    }
}

@Composable
private fun SaveBar(changes: Int, profiles: ProfileEditor, onSaved: () -> Unit, modifier: Modifier, save: FocusRequester) {
    // A control that turns disabled drops the remote's focus, so on TV they stay and only ignore presses.
    val enabled = LocalTv.current || !profiles.saving
    Column(
        modifier.fillMaxWidth().background(Palette.surface).padding(bottom = LocalBarSpace.current.bottom),
        horizontalAlignment = if (LocalPageChrome.current.alone) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        HorizontalDivider(color = Palette.line)
        Row(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (profiles.saving) "Saving…" else "$changes unsaved ${if (changes == 1) "change" else "changes"}",
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = profiles::discard, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) { Text("Discard") }
            Button(
                onClick = { profiles.save(onSaved) }, enabled = enabled, shape = MaterialTheme.shapes.control,
                modifier = Modifier.heightIn(min = 48.dp).focusRequester(save).tvFocusIndicator(onAccent = true),
            ) { Text("Save") }
        }
    }
}
