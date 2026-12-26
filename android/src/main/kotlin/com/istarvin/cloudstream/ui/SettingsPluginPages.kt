package com.istarvin.cloudstream.ui

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.SavedServer
import desktop.api.PluginDto
import desktop.api.PrefTypes
import desktop.plugins.SettingField
import desktop.plugins.SettingOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The Plugins page, or one repository's or plugin's page below it. */
@Composable
internal fun PluginPages(place: SettingsPlace, vm: SettingsViewModel, actions: SettingsActions) {
    when {
        place.plugin != null -> PluginPage(place.plugin, vm)
        place.repo != null -> RepositoryPage(place, place.repo, vm, actions)
        else -> PluginsPage(place, vm, actions)
    }
}

/** Setting this device up like a saved server, which happens by itself only the first time. */
private fun LazyListScope.copySetup() = block("copy") {
    val app = LocalContext.current.app
    val servers by app.servers.list.collectAsState()
    val copies by app.setups.all.collectAsState()
    val busy by app.setups.busy.collectAsState()
    var withPlugins by rememberSaveable { mutableStateOf(false) }
    var asking by remember { mutableStateOf<SavedServer?>(null) }
    val desktops = servers.filterNot { it.onDevice }
    if (desktops.isEmpty()) return@block
    SettingsGroup(label = "Copy from a server") {
        row { SwitchRow("Copy plugin settings too", withPlugins, help = "They can hold logins, and replace the ones here.") { withPlugins = it } }
        desktops.forEach { server ->
            row {
                val at = copies?.get(server.baseUrl)?.at
                ActionRow("Copy from ${server.label}", help = at?.let { "Last copy ${ago(it)}, for when it can't be reached" }, enabled = !busy, busy = busy) { asking = server }
            }
        }
    }
    asking?.let { server ->
        ConfirmDialog(
            "Copy from ${server.label}?",
            "Adds its repositories and turns on the same plugins. Source priority, auto-play and skipping here are replaced" + (if (withPlugins) ", and so are plugin settings." else "."),
            confirm = "Copy", onDismiss = { asking = null },
        ) {
            asking = null
            app.scope.launch { app.setups.copyFrom(server, withPlugins) }
        }
    }
}

@Composable
private fun PluginsPage(place: SettingsPlace, vm: SettingsViewModel, actions: SettingsActions) {
    val c = vm.plugins
    val view = rememberSaveable(saver = PluginView.Saver) { PluginView() }
    var adding by rememberSaveable { mutableStateOf(false) }
    var showingLog by rememberSaveable { mutableStateOf(false) }
    val settings = (vm.settings as? Load.Ok)?.value
    val onDevice = LocalOnDevice.current
    val copying by LocalContext.current.app.setups.busy.collectAsState()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copying) {
        if (copied && !copying) vm.refresh()
        copied = copying
    }
    SettingsPageFrame(SettingsPage.Plugins.title) {
        val source = c.source
        if (source == null) return@SettingsPageFrame noPluginsYet(vm)
        source.error?.let { block("error") { Notice(it, danger = true) } }
        val updates = c.list.filter { it.hasUpdate() }
        if (updates.isNotEmpty()) block("updates") {
            SettingsGroup {
                row {
                    ActionRow(
                        "Update ${updates.size} ${if (updates.size == 1) "plugin" else "plugins"}", help = updates.joinToString(", ") { it.name },
                        icon = Lucide.CircleArrowUp, tone = Tone.Accent, enabled = !c.locked, busy = c.working == PluginsController.ALL,
                    ) { c.update() }
                }
            }
        }
        if (source.mode == "repo") {
            if (c.plugins is Load.Failed) noPluginsYet(vm)
            val repos = repositories(source, c.list)
            longGroup(
                repos, { "repo:${it.url}" }, label = "Repositories", detail = "${repos.size}".takeIf { repos.isNotEmpty() },
                note = "Plugins bring the providers you browse and watch from. Open a repository to turn its plugins on or off.",
                after = listOf({
                    ActionRow(if (repos.isEmpty()) "Add your first repository" else "Add a repository", lead = { IconTile(null, Lucide.Plus) }, enabled = !c.locked) {
                        c.addError = null
                        adding = true
                    }
                }),
            ) { repo ->
                LinkRow(
                    repo.name, Modifier.tvRemembersFocus("repo:${repo.url}"),
                    help = repo.error ?: when (c.plugins) {
                        is Load.Ok -> pluginCount(repo.plugins)
                        is Load.Failed -> "Couldn't load its plugins"
                        Load.Loading -> "Loading…"
                    },
                    helpTone = if (repo.error == null) Tone.Plain else Tone.Danger,
                    lead = { IconTile(repo.iconUrl, Lucide.Layers) },
                ) { actions.open(place.copy(repo = repo.url)) }
            }
        } else pluginList(vm, c.list, view, "No plugins found in the local extensions repo.") { actions.open(place.copy(plugin = it.id)) }
        hiddenPlugins(vm, actions)
        if (onDevice) copySetup()
        if (source.mode == "repo") block("update") {
            SettingsGroup(label = "Updates") {
                if (settings != null) row {
                    SwitchRow(
                        "Update plugins automatically", settings.autoUpdatePlugins,
                        help = "Checks at startup and every few hours, and installs newer versions.",
                    ) { on -> vm.save("auto_update_plugins", on) { it.copy(autoUpdatePlugins = on) } }
                }
                row {
                    ActionRow(
                        "Check for updates", enabled = !c.locked, busy = c.working == PluginsController.CHECK,
                        help = if (source.checkedAt == 0L) "Not checked yet" else "Last checked ${ago(source.checkedAt)}",
                    ) { c.checkUpdates() }
                }
            }
        } else block("build") {
            SettingsGroup(label = "Local build") {
                row {
                    ActionRow(
                        if (c.building) "Building…" else "Rebuild plugins", enabled = !c.locked && source.devAvailable, busy = c.building || c.working == PluginsController.REBUILD,
                        help = "Built from ${source.devPath}. New builds load on their own.",
                    ) { c.rebuild() }
                }
                row { ActionRow("Build log", help = "What the last build printed.") { showingLog = true } }
            }
        }
    }
    if (adding) TextDialog(
        "Add a repository", help = "Enter its address, or the short code its author gave you.", placeholder = "https://… or a short code",
        confirm = "Add", maxLength = 500, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        busy = c.working == PluginsController.ADD, error = c.addError, accept = { Regex("https?://\\S+|[A-Za-z0-9_-]+").matches(it) },
        onDismiss = { adding = false },
    ) { address -> c.addRepository(address) { adding = false } }
    if (showingLog) BuildLogSheet { showingLog = false }
}

private fun ago(time: Long): String {
    val now = System.currentTimeMillis()
    // Also when the server's clock is a little ahead.
    if (now - time < DateUtils.MINUTE_IN_MILLIS) return "just now"
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar { it.lowercase() }
}

/** What stands in for the plugins until they are in: their shape, or why they aren't. */
private fun LazyListScope.noPluginsYet(vm: SettingsViewModel) = block("waiting") {
    val failure = vm.plugins.plugins as? Load.Failed
    if (failure == null) SettingsPlaceholder() else RetryNotice("Couldn't load the plugins", failure.message, vm.plugins.retrying, vm::retry)
}

/** How many plugins the server has that this device doesn't list. */
private val SettingsViewModel.hiddenPlugins get() = (status?.plugins ?: 0) - plugins.list.size

private fun LazyListScope.hiddenPlugins(vm: SettingsViewModel, actions: SettingsActions) {
    if (vm.plugins.plugins !is Load.Ok) return
    val hidden = vm.hiddenPlugins
    if (hidden > 0) block("hidden") {
        SettingsGroup {
            row {
                LinkRow("$hidden NSFW ${if (hidden == 1) "plugin is" else "plugins are"} not listed", help = "Choose what this ${deviceNoun()} shows in General.") {
                    actions.open(SettingsPlace(SettingsPage.General))
                }
            }
        }
    }
}

/** What a plugin list is narrowed to. */
@Stable
private class PluginView(query: String = "", filter: PluginFilter = PluginFilter.All) {
    var query by mutableStateOf(query)
    var filter by mutableStateOf(filter)
    val narrowed get() = query.isNotBlank() || filter != PluginFilter.All

    companion object {
        val Saver = listSaver<PluginView, String>({ listOf(it.query, it.filter.name) }, { PluginView(it[0], PluginFilter.valueOf(it[1])) })
    }
}

private fun LazyListScope.pluginList(vm: SettingsViewModel, plugins: List<PluginDto>, view: PluginView, empty: String, onOpen: (PluginDto) -> Unit) {
    val c = vm.plugins
    if (c.plugins !is Load.Ok) return noPluginsYet(vm)
    if (plugins.isEmpty()) return block("empty") { SettingsGroup { row { SettingRow(empty) } } }
    if (plugins.size > 6) item("find") { FindPlugins(view) }
    val off = plugins.filter { !it.enabled }
    val shown = filterPlugins(plugins, view.query, view.filter) { it in c.changes }
    item("count") {
        // The label of the card below. Side by side while both fit; with a large font the button goes under the count.
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (view.narrowed) "${shown.size} of ${plugins.size} plugins" else pluginCount(plugins),
                // As high as the button, so it stays put when that comes or goes.
                Modifier.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 12.dp),
                style = MaterialTheme.typography.run { bodySmall.copy(fontWeight = FontWeight.SemiBold) }, color = Palette.muted,
            )
            if (off.size > 1 && !view.narrowed) TextButton(onClick = { c.setEnabled(off, true) }, enabled = !c.locked, modifier = Modifier.tvFocusIndicator()) {
                Text(if (off.size == plugins.size) "Turn on all" else "Turn on the other ${off.size}")
            }
        }
    }
    if (shown.isEmpty()) block("none") {
        SettingsGroup {
            row {
                SettingRow("No plugin matches") {
                    TextButton(onClick = { view.query = ""; view.filter = PluginFilter.All }, modifier = Modifier.tvFocusIndicator()) { Text("Show all") }
                }
            }
        }
    } else longGroup(shown, { "plugin:${it.id}" }) { p -> PluginRow(p, c) { onOpen(p) } }
}

@Composable
private fun FindPlugins(view: PluginView) {
    // The same gap under the field everywhere: a phone's chips have room inside their touch target, a TV's don't.
    Column(verticalArrangement = Arrangement.spacedBy(if (LocalTv.current) 12.dp else 4.dp)) {
        RemoteTextField(
            view.query, { view.query = it },
            Modifier.fillMaxWidth().semantics { contentDescription = "Find a plugin or provider" },
            placeholder = { Text("Find a plugin or provider") },
            leadingIcon = { Icon(Lucide.Search, null) },
            trailingIcon = if (view.query.isEmpty()) null else ({
                IconButton(onClick = { view.query = "" }, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.X, "Clear") }
            }),
            singleLine = true,
            // A filled pill like the chips under it, with a line only while it has the focus: as in the source picker.
            shape = CircleShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.surface,
                unfocusedContainerColor = Palette.surface,
                unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = Palette.accent,
            ),
        )
        val selected = remember { FocusRequester() }
        val tv = LocalTv.current
        Row(
            Modifier.horizontalScroll(rememberScrollState()).focusProperties { onEnter = { selected.requestFocus() } }.focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PluginFilter.entries.forEach { filter ->
                val on = view.filter == filter
                // Material keeps a 48dp touch target around the compact chip. On TV the chip is as large as that, so
                // that the focus ring is around the pill.
                FilterChip(
                    on, { view.filter = filter },
                    { Text(filter.label, Modifier.padding(horizontal = if (tv) 8.dp else 0.dp), style = MaterialTheme.typography.labelMedium) },
                    (if (on) Modifier.focusRequester(selected) else Modifier)
                        .then(if (tv) Modifier.heightIn(min = 48.dp) else Modifier).tvFocusIndicator(CircleShape),
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Palette.surface,
                        labelColor = Palette.muted,
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = Palette.text,
                    ),
                    border = null,
                )
            }
        }
    }
}

/** What stands in a plugin's way: why it isn't loaded, or what may go wrong while it is. */
private fun PluginDto.problem(): String? = error ?: when {
    failed -> "This plugin couldn't be loaded."
    missing -> "Not installed yet."
    else -> linkWarning()
}

private fun PluginDto.activity(c: PluginsController): String? = when {
    c.changes[id] == true -> "Turning on…"
    c.changes[id] == false -> "Turning off…"
    c.working == id || (c.working == PluginsController.ALL && hasUpdate()) -> "Installing…"
    else -> null
}

private fun PluginDto.versionText(): String? = version?.let { if (hasUpdate()) "Version $it → $available" else "Version $it" }

@Composable
private fun PluginRow(p: PluginDto, c: PluginsController, onOpen: () -> Unit) {
    val activity = p.activity(c)
    val problem = p.problem().takeIf { activity == null }
    SplitRow(
        p.name, interaction = Modifier.clickable(role = Role.Button, onClickLabel = "Open ${p.name}", onClick = onOpen),
        help = activity ?: problem ?: listOfNotNull(p.versionText(), p.otherProviders().joinToString(", ").ifEmpty { null }, "NSFW".takeIf { p.nsfw }).joinToString(" · "),
        helpTone = if (problem != null && p.enabled) Tone.Danger else if (p.hasUpdate() && activity == null) Tone.Warning else Tone.Plain,
        helpLines = 2,
        mainModifier = Modifier.tvRemembersFocus("plugin:${p.id}"),
        lead = { IconTile(p.iconUrl, Lucide.Puzzle) },
    ) { PluginSwitch(p, c) }
}

@Composable
private fun PluginSwitch(p: PluginDto, c: PluginsController) {
    // A control that turns disabled drops the remote's focus, so on TV it stays and only ignores presses.
    AppSwitch(
        c.changes[p.id] ?: p.enabled, { if (!c.locked) c.setEnabled(listOf(p), it) },
        Modifier.padding(end = 16.dp).tvFocusIndicator(CircleShape).semantics { contentDescription = "Turn on ${p.name}" },
        enabled = LocalTv.current || !c.locked,
    )
}

@Composable
private fun RepositoryPage(place: SettingsPlace, url: String, vm: SettingsViewModel, actions: SettingsActions) {
    val c = vm.plugins
    val source = c.source
    val repo = source?.let { from -> repositories(from, c.list).firstOrNull { it.url == url } }
    val view = rememberSaveable(saver = PluginView.Saver) { PluginView() }
    var removing by rememberSaveable { mutableStateOf(false) }
    // Only a desktop's server is shared with other devices.
    val others = if (LocalOnDevice.current) "" else ", for every device that uses this server"
    SettingsPageFrame(
        repo?.name ?: if (url == OTHER_REPOSITORY) "Other plugins" else hostOf(url),
        intro = if (url == OTHER_REPOSITORY) "Installed from repositories that are no longer in your list." else url,
    ) {
        if (source == null) return@SettingsPageFrame noPluginsYet(vm)
        if (repo == null) return@SettingsPageFrame block("missing") { Notice("This repository is no longer in your list.") }
        repo.error?.let { block("error") { Notice("Couldn't read this repository on the last check.", it, danger = true) } }
        pluginList(vm, repo.plugins, view, "This repository has no plugins to show.") { actions.open(place.copy(plugin = it.id)) }
        hiddenPlugins(vm, actions)
        if (url != OTHER_REPOSITORY) block("remove") {
            SettingsGroup {
                row {
                    ActionRow("Remove this repository", help = "Also removes the plugins you installed from it.", tone = Tone.Danger, enabled = !c.locked) { removing = true }
                }
            }
        }
    }
    if (removing && repo != null) ConfirmDialog(
        "Remove ${repo.name}?",
        when {
            c.plugins !is Load.Ok || vm.hiddenPlugins > 0 -> "Its plugins go with it$others."
            repo.plugins.isEmpty() -> "Nothing is installed from it."
            repo.plugins.size == 1 -> "Its plugin goes with it$others."
            else -> "Its ${repo.plugins.size} plugins go with it$others."
        } + " You can add it again later.",
        confirm = "Remove", onDismiss = { removing = false },
    ) {
        removing = false
        // Leave the page before its repository goes.
        actions.back()
        c.removeRepository(repo)
    }
}

@Composable
private fun PluginPage(id: String, vm: SettingsViewModel) {
    val c = vm.plugins
    val p = c.list.firstOrNull { it.id == id }
    val prefs = if (p != null && p.loaded && (p.settingsSchema.isNotEmpty() || p.settingsFiles.isNotEmpty())) vm.pluginPrefs(p) else null
    // Each version may keep different settings.
    LaunchedEffect(prefs, p?.version) { prefs?.load() }
    SettingsPageFrame(p?.name ?: id.substringBefore('@'), intro = p?.description?.ifBlank { null }) {
        if (c.plugins !is Load.Ok) return@SettingsPageFrame noPluginsYet(vm)
        if (p == null) return@SettingsPageFrame block("missing") { Notice(if (LocalOnDevice.current) "This plugin isn't installed any more." else "This plugin isn't on the server any more.") }
        val activity = p.activity(c)
        if (activity == null) p.problem()?.let { problem ->
            block("problem") { Notice(problem, p.linkage.drop(1).joinToString("\n").ifEmpty { null }, danger = p.enabled) }
        }
        block("switch") {
            SettingsGroup {
                row {
                    SwitchRow("Use this plugin", c.changes[id] ?: p.enabled, help = activity, enabled = LocalTv.current || !c.locked) { on ->
                        if (!c.locked) c.setEnabled(listOf(p), on)
                    }
                }
                val next = p.available
                if (next != null && (p.hasUpdate() || (p.missing && p.enabled))) row {
                    ActionRow(
                        if (p.missing) "Install version $next" else "Update to version $next", tone = Tone.Accent, icon = Lucide.CircleArrowUp,
                        help = p.version?.takeIf { !p.missing }?.let { "You have version $it." }, enabled = !c.locked, busy = c.working == id,
                    ) { c.update(p) }
                }
            }
        }
        if (prefs != null) block("settings") { PluginSettings(p, prefs) }
        block("about") {
            SettingsGroup(label = "About") {
                p.version?.let { version -> row { ValueRow("Version", "$version") } }
                p.previous?.let { previous ->
                    row { ActionRow("Go back to version $previous", help = "If the newer one doesn't work for you.", enabled = !c.locked, busy = c.working == id) { c.rollback(p) } }
                }
                p.otherProviders().let { names -> if (names.isNotEmpty()) row { SettingRow(if (names.size == 1) "Provider" else "Providers", help = names.joinToString(", ")) } }
                if (p.nsfw) row { SettingRow("NSFW", help = "It is left out of every list unless General says otherwise.") }
            }
        }
    }
}

@Composable
private fun PluginSettings(p: PluginDto, prefs: PluginPrefs) {
    when (val stored = prefs.stored) {
        Load.Loading -> SettingsPlaceholder()
        is Load.Failed -> RetryNotice("Couldn't load this plugin's settings", stored.message, prefs.loading, prefs::load)
        is Load.Ok -> {
            val fields = prefs.fields
            if (fields.isEmpty()) return SettingsNote("This plugin hasn't used any settings yet. They show up here once it has.")
            SettingsGroup(label = "Settings", note = "The names are the plugin's own.".takeIf { p.settingsSchema.isEmpty() }) {
                fields.forEach { field -> row { PluginField(field, prefs) } }
            }
        }
    }
}

/** A field a plugin declares or keeps. Cleared text goes back to the plugin's default. */
@Composable
private fun PluginField(f: SettingField, prefs: PluginPrefs) {
    val value = prefs.value(f)
    fun set(v: String) = prefs.set(f, v)
    when (f.type) {
        "boolean" -> SwitchRow(f.label, value == "true", help = f.help) { set(it.toString()) }
        "choice" -> {
            val current = f.options.firstOrNull { it.value == value } ?: SettingOption(value, value.ifEmpty { "Not set" })
            ChoiceRow(f.label, f.options, current, { it.label }, help = f.help) { set(it.value) }
        }
        else -> {
            val number = f.type == "int" || f.type == "long"
            val secret = f.type == "secret"
            TextRow(
                f.label, value, help = f.help, shown = if (value.isEmpty()) "Not set" else if (secret) "Saved" else value,
                placeholder = f.default?.let { "Default: $it" }, maxLength = 2000, secret = secret,
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, autoCorrectEnabled = false),
                accept = { it.isEmpty() || f.type == "stringSet" || PrefTypes.typed(f.type, it) != null },
            ) { set(it) }
        }
    }
}

@Composable
private fun BuildLogSheet(onDismiss: () -> Unit) {
    val api = LocalContext.current.app.api
    val log by produceState<Load<String>>(Load.Loading) {
        value = try {
            Load.Ok(api.buildLog())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Load.Failed(e.userMessage())
        }
    }
    AdaptiveSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Build log", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = if (LocalTv.current) 24.dp else 0.dp).semantics { heading() })
            when (val l = log) {
                Load.Loading -> Loading()
                is Load.Failed -> Text(l.message, color = Palette.danger)
                is Load.Ok -> Text(
                    l.value.takeLast(20_000).ifBlank { "No build has run yet." },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = Palette.muted,
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).tvFocusIndicator()) { Text("Close") }
        }
    }
}
