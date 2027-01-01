package com.istarvin.cloudstream.ui

import androidx.compose.ui.graphics.Shape
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.SavedServer
import com.istarvin.cloudstream.data.ServerSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A place in the settings: a page, a repository or plugin of the Plugins page, or a [LocalPart] of the one for local files. */
internal data class SettingsPlace(val page: SettingsPage, val repo: String? = null, val plugin: String? = null, val part: String? = null) {
    /** Where Back leads within the page; null leaves it. */
    val parent: SettingsPlace?
        get() = if (part != null) copy(part = null) else if (plugin != null) copy(plugin = null) else if (repo != null) copy(repo = null) else null

    companion object {
        fun of(route: SettingsRoute): SettingsPlace? = SettingsPage.of(route.page)?.let { SettingsPlace(it, route.repo, route.plugin, route.part) }

        val Saver = listSaver<SettingsPlace?, String?>(
            save = { if (it == null) emptyList() else listOf(it.page.id, it.repo, it.plugin, it.part) },
            restore = { saved -> SettingsPage.of(saved.firstOrNull())?.let { SettingsPlace(it, saved[1], saved[2], saved.getOrNull(3)) } },
        )
    }
}

/** What a settings page can ask of the screen around it. */
internal class SettingsActions(
    val open: (SettingsPlace) -> Unit,
    val back: () -> Unit,
    val signOut: () -> Unit,
    val pickServer: (SavedServer) -> Unit,
    val addServer: () -> Unit,
)

/** How a page is framed: alone under a bar with a Back button, or beside the list. */
internal class PageChrome(val alone: Boolean, val nested: Boolean, val onBack: () -> Unit, val snackbar: SnackbarHostState)

internal val LocalPageChrome = staticCompositionLocalOf<PageChrome> { error("Settings pages are drawn by SettingsScreen") }

/** "phone", "tablet" or "TV", for settings about the device they are kept on. */
@Composable
internal fun deviceNoun(): String = when {
    LocalTv.current -> "TV"
    LocalConfiguration.current.smallestScreenWidthDp >= 600 -> "tablet"
    else -> "phone"
}

/**
 * A list of pages, each saying what it is set to. Where there is room the open page sits beside the list; otherwise the
 * list fills the screen and [onOpen] shows a page as a screen of its own, so Back works as everywhere else in the app.
 */
@Composable
fun SettingsScreen(
    onUnpair: () -> Unit,
    onPickServer: (SavedServer) -> Unit,
    onAddServer: () -> Unit,
    route: SettingsRoute = SettingsRoute(),
    /** Null keeps every page within this screen. */
    onOpen: ((SettingsRoute) -> Unit)? = null,
    onBack: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
) {
    val tv = LocalTv.current
    val onDevice = LocalOnDevice.current
    // A page that isn't listed can still be asked for, from a saved state or a link: the list shows instead.
    val routed = remember(route, onDevice) { SettingsPlace.of(route)?.takeIf { it.page.listed(onDevice) } }
    // A page opened without leaving this screen: beside the list, or when there is nowhere to go.
    var picked by rememberSaveable(stateSaver = SettingsPlace.Saver) { mutableStateOf(null) }
    val snackbar = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current
    LifecycleResumeEffect(vm) {
        vm.refreshIfStale()
        onPauseOrDispose { }
    }
    LaunchedEffect(vm, lifecycle) {
        // A page being left must not take the messages of the one on screen.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.messages.collect { message ->
                launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(message)
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = tv || maxWidth >= 760.dp
        val place = picked?.takeIf { it.page.listed(onDevice) } ?: routed
        fun open(next: SettingsPlace) {
            if (beside || onOpen == null) picked = next else onOpen(SettingsRoute(next.page.id, next.repo, next.plugin, next.part))
        }
        fun back() {
            val from = picked
            when {
                from == null -> onBack()
                from.parent != null -> picked = from.parent
                routed == null -> picked = null
                else -> onBack()
            }
        }
        val actions = SettingsActions(::open, ::back, onUnpair, onPickServer, onAddServer)
        val chrome = PageChrome(alone = !beside, nested = place?.parent != null, onBack = ::back, snackbar = snackbar)
        val pages = rememberSaveableStateHolder()
        // The same content alone and beside the list, so turning the device keeps what was typed and picked in the page.
        val content = remember(vm) {
            movableContentOf { place: SettingsPlace, actions: SettingsActions ->
                pages.SaveableStateProvider(place.toString()) { SettingsPageContent(place, vm, actions) }
            }
        }
        CompositionLocalProvider(LocalPageChrome provides chrome) {
            when {
                beside -> ListAndPage(vm, place ?: SettingsPlace(SettingsPage.General), routed != null, actions, pages, content)
                place == null -> Box(Modifier.fillMaxSize()) {
                    SettingsList(vm, rememberLazyListState(), selected = null, onOpen = { open(SettingsPlace(it)) }, Modifier.fillMaxSize())
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBarSpace.current.bottom))
                }
                else -> {
                    BackHandler(enabled = picked != null) { back() }
                    content(place, actions)
                }
            }
        }
    }
}

/** The list with the open page next to it. A remote moves through the list and sees each page at once. */
@Composable
private fun ListAndPage(
    vm: SettingsViewModel, place: SettingsPlace, arrived: Boolean, actions: SettingsActions,
    pages: SaveableStateHolder, content: @Composable (SettingsPlace, SettingsActions) -> Unit,
) {
    val tv = LocalTv.current
    val focus = LocalFocusManager.current
    val current = remember { FocusRequester() }
    val page = remember { FocusRequester() }
    var inPage by remember { mutableStateOf(false) }
    // The side the remote was on. It stays there when what had the focus goes away, such as a finished update.
    var wasInPage by remember { mutableStateOf(false) }
    // Set when the page's own content changes under the remote, or the screen opens on a page: focus has to follow.
    var enter by remember { mutableStateOf(arrived) }
    BackHandler(enabled = place.parent != null || (tv && inPage)) {
        if (place.parent != null) { enter = true; actions.back() } else current.requestFocus()
    }
    // A failure takes its "Try again" with it once a try works, and that can be all there was to focus on the page.
    // So does each step of connecting to a hub, which puts other rows on the page, and a title that was set right among those to check.
    listOf(
        vm.problem != null, vm.plugins.plugins is Load.Failed, (vm.sync.status as? Load.Ok)?.value?.state,
        vm.local.library is Load.Failed, (vm.local.titles as? Load.Ok)?.value?.count { it.match == LocalMatch.UNSURE },
    ).forEach { now ->
        val stay = remember(now) { tv && now != true && inPage }
        if (stay) LaunchedEffect(now) {
            repeat(2) { withFrameNanos { } }
            repeat(40) {
                if (inPage || page.requestFocus()) return@LaunchedEffect
                delay(80)
            }
        }
    }
    Row(Modifier.fillMaxSize().then(if (tv) Modifier.focusProperties { onEnter = { if (wasInPage) page.requestFocus() } }.focusGroup() else Modifier)) {
        SettingsList(
            vm, rememberLazyListState(), selected = place.page,
            onOpen = { page ->
                // The remote's focus has already opened the page, so OK goes into it. A mouse or TalkBack skips the focus.
                if (tv && page == place.page) focus.moveFocus(FocusDirection.Right) else actions.open(SettingsPlace(page))
            },
            // Coming back from the page always lands on its row, whatever is level with it.
            Modifier.width(if (tv) 308.dp else 288.dp).fillMaxHeight().onFocusChanged { if (it.hasFocus) wasInPage = false }
                .focusProperties { onEnter = { current.requestFocus() } }.focusGroup(),
            current = current,
            onFocus = { page -> if (tv && page != place.page) { enter = false; actions.open(SettingsPlace(page)) } },
        )
        if (!tv) VerticalDivider(color = Palette.line)
        Box(
            Modifier.weight(1f).fillMaxHeight().padding(start = if (tv) 16.dp else 0.dp).onFocusChanged { inPage = it.hasFocus; if (it.hasFocus) wasInPage = true }
                // From the list a page starts at its top, not at whatever is level with the list's row.
                .focusRequester(page).focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Right) page.requestFocus() } }.focusGroup(),
        ) {
            if (!tv) content(place, actions) else pages.SaveableStateProvider(place.toString()) {
                val memory = rememberSaveable(saver = FocusMemory.Saver) { FocusMemory() }
                val entering = remember(memory) { memory.placed = !enter; enter }
                if (entering) LaunchedEffect(memory) {
                    // The row this page was left from takes the focus by itself, unless it is gone. Otherwise the page
                    // starts at its top, as soon as its rows are there.
                    delay(if (memory.key == null) 20 else 400)
                    repeat(40) {
                        if (memory.placed || inPage || page.requestFocus()) return@LaunchedEffect
                        delay(80)
                    }
                }
                CompositionLocalProvider(LocalFocusMemory provides memory) {
                    SettingsPageContent(place, vm, SettingsActions({ enter = true; actions.open(it) }, { enter = true; actions.back() }, actions.signOut, actions.pickServer, actions.addServer))
                }
            }
        }
    }
}

@Composable
private fun SettingsPageContent(place: SettingsPlace, vm: SettingsViewModel, actions: SettingsActions) {
    when (place.page) {
        SettingsPage.General -> GeneralPage(vm)
        SettingsPage.Player -> PlayerPage(vm)
        SettingsPage.Subtitles -> SubtitlesPage(vm)
        SettingsPage.Updates -> UpdatesPage()
        SettingsPage.Plugins -> PluginPages(place, vm, actions)
        SettingsPage.Local -> LocalPages(place, vm, actions)
        SettingsPage.Autoplay -> AutoplayPage(vm)
        SettingsPage.Priority -> PriorityPage(vm)
        SettingsPage.Downloads -> DownloadsPage(vm)
        SettingsPage.DesktopPlayer -> DesktopPlayerPage(vm)
        SettingsPage.Browser -> BrowserPage(vm)
        SettingsPage.Sync -> SyncPage(vm)
        SettingsPage.Servers -> ServersPage(vm, actions)
    }
}

/** The name the server in use goes by. */
@Composable
internal fun serverName(): String {
    val app = LocalContext.current.app
    val servers by app.servers.list.collectAsState()
    return servers.firstOrNull { it.baseUrl == app.api.server?.baseUrl }?.label ?: "the server"
}

/** With [selected] null the list has the screen to itself and its rows lead to pages; otherwise it is the pane beside one. */
@Composable
private fun SettingsList(
    vm: SettingsViewModel,
    state: LazyListState,
    selected: SettingsPage?,
    onOpen: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
    current: FocusRequester? = null,
    onFocus: (SettingsPage) -> Unit = {},
) {
    val app = LocalContext.current.app
    val tv = LocalTv.current
    val onDevice = LocalOnDevice.current
    val server = serverName()
    val servers by app.servers.list.collectAsState()
    val player by vm.player.collectAsState()
    val deviceName by app.cast.name.collectAsState()
    val castHere by app.cast.receiver.collectAsState()
    val nsfw by app.api.showNsfwChoice.collectAsState()
    val update by app.updater.state.collectAsState()
    val settings = (vm.settings as? Load.Ok)?.value
    fun summary(page: SettingsPage): Summary? = when (page) {
        SettingsPage.General -> if (onDevice) onDeviceGeneralSummary(nsfw ?: settings?.showNsfw ?: false) else generalSummary(deviceName, castHere)
        SettingsPage.Player -> player?.let { playerSummary(it, tv) }
        SettingsPage.Subtitles -> player?.let(::subtitleSummary)
        SettingsPage.Updates -> updatesSummary(app.updater.installedVersion, update)
        SettingsPage.Plugins -> vm.plugins.source?.let { source -> (vm.plugins.plugins as? Load.Ok)?.let { pluginsSummary(it.value, source) } }
        SettingsPage.Local -> (vm.local.library as? Load.Ok)?.let { localSummary(it.value) }
        SettingsPage.Autoplay -> settings?.let(::autoplaySummary)
        SettingsPage.Priority -> settings?.let { prioritySummary(it, vm.profiles.draft != null) }
        SettingsPage.Downloads -> settings?.let { downloadsSummary(it, vm.status?.downloads) }
        SettingsPage.DesktopPlayer -> settings?.let { desktopPlayerSummary(it, vm.status) }
        SettingsPage.Browser -> (vm.browser as? Load.Ok)?.let { browserSummary(it.value) }
        SettingsPage.Sync -> (vm.sync.status as? Load.Ok)?.let { syncSummary(it.value) }
        // The one in the app is always in the list, and isn't one that was saved.
        SettingsPage.Servers -> serversSummary(server, servers.count { !it.onDevice }, vm.problem != null, onDevice)
    }
    val pending = vm.problem == null
    val beside = selected != null
    val inset = if (beside) 12.dp else 16.dp
    val bar = LocalBarSpace.current
    LazyColumn(
        modifier.testTag("settings-list"), state,
        contentPadding = PaddingValues(start = inset, end = inset, top = bar.top, bottom = 24.dp + bar.bottom),
    ) {
        item("title") {
            Text(
                "Settings", style = MaterialTheme.typography.run { if (beside || LocalCatalogLayout.current.short) headlineSmall else headlineLarge },
                // Beside a page it is level with that page's title.
                modifier = Modifier.padding(start = if (beside) 12.dp else 4.dp, top = if (beside) 22.dp else 24.dp, bottom = 20.dp).semantics { heading() },
            )
        }
        SettingsArea.entries.forEachIndexed { index, area ->
            val pages = SettingsPage.entries.filter { it.area == area && it.listed(onDevice) }
            item("label-$area") {
                Box(Modifier.padding(top = if (index == 0) 0.dp else GroupGap)) {
                    when (area) {
                        SettingsArea.Device -> SettingsGroupLabel("This ${deviceNoun()}")
                        SettingsArea.Server ->
                            if (onDevice) SettingsGroupLabel("Plugins, files, playback and sync")
                            else SettingsGroupLabel("Server", if (beside) "Shared by every device" else "$server, shared by every device")
                        SettingsArea.Account -> SettingsGroupLabel(if (onDevice) "Connection" else "Account")
                    }
                }
            }
            if (area == SettingsArea.Server && vm.problem != null) item("problem") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    RetryNotice(if (onDevice) DEVICE_NOT_ANSWERING else "Can't reach $server", vm.problem, vm.retrying) {
                        // The notice goes when it works, and the remote's focus would leave the settings with it.
                        if (tv) current?.requestFocus()
                        vm.retry()
                    }
                }
            }
            itemsIndexed(pages, key = { _, page -> page.id }) { i, page ->
                Box(Modifier.padding(bottom = if (selected == null) 0.dp else RowGap)) {
                    if (selected == null) JoinedRow(i, pages.size) { PageRow(page, summary(page), pending, Modifier.clickable(role = Role.Button) { onOpen(page) }) }
                    else PageRow(
                        page, summary(page), pending,
                        (if (page == selected && current != null) Modifier.focusRequester(current) else Modifier)
                            .onFocusChanged { if (it.isFocused) onFocus(page) }
                            .selectable(page == selected, role = Role.Tab) { onOpen(page) },
                        selected = page == selected,
                    )
                }
            }
        }
    }
}

/**
 * A page in the list. [selected] is null where the row leads to the page instead of showing it alongside. [pending] says
 * that a missing [summary] is still on its way.
 */
@Composable
private fun PageRow(page: SettingsPage, summary: Summary?, pending: Boolean, modifier: Modifier = Modifier, selected: Boolean? = null) {
    val shape = if (selected == null) LocalRowShape.current else MaterialTheme.shapes.control
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected == null) Palette.surface else if (selected) Palette.accentSoft else Color.Transparent)
            // Beside an open page the list is plain, without a card or its lines.
            .then(if (selected == null) Modifier.rowDivider(lead = true) else Modifier)
            .then(if (selected == null) Modifier.rowFocus(shape) else Modifier.listFocus(shape)).then(modifier)
            .heightIn(min = 56.dp).padding(horizontal = if (selected == null) 16.dp else 12.dp, vertical = if (LocalTv.current) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBadge(page.icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(page.titleFor(LocalOnDevice.current), style = rowTitleStyle(), color = if (selected == true) Palette.accent else Palette.text)
            // Takes its line before it is known, so the list doesn't jump when the server answers.
            if (summary != null || pending) Text(
                summary?.text.orEmpty(), style = rowHelpStyle(), color = toneColor(summary?.tone ?: Tone.Plain),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected == null) Icon(Lucide.ChevronRight, null, Modifier.size(20.dp), tint = Palette.muted)
    }
}

/** The focus outline of a page in the list beside an open one, which stands free instead of in a card. */
@Composable
private fun Modifier.listFocus(shape: Shape): Modifier = if (LocalTv.current) tvFocusIndicator(shape) else rowFocus(shape)

/** The frame every settings page shares: its title, a line about it, its groups and an optional bar for unsaved changes. */
@Composable
internal fun SettingsPageFrame(
    title: String,
    modifier: Modifier = Modifier,
    intro: String? = null,
    bottomBar: @Composable () -> Unit = {},
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val chrome = LocalPageChrome.current
    val tv = LocalTv.current
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val bar = LocalBarSpace.current
    Scaffold(
        // Its own title bar stays, below the bar of a wide window; beside the list the page scrolls under that.
        modifier = if (chrome.alone) modifier.padding(top = bar.top).nestedScroll(scroll.nestedScrollConnection) else modifier,
        topBar = {
            if (chrome.alone) TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                navigationIcon = { IconButton(onClick = chrome.onBack) { Icon(Lucide.ArrowLeft, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.bg, scrolledContainerColor = Palette.surface),
                scrollBehavior = scroll,
            )
        },
        // As content insets the space would lose the system's bar, which the main screen has taken out already.
        bottomBar = { Box(Modifier.heightIn(min = bar.bottom), contentAlignment = Alignment.BottomCenter) { bottomBar() } },
        snackbarHost = { SnackbarHost(chrome.snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        // Over the navigation, or over the page's own bar.
        val covered = padding.calculateBottomPadding()
        // A remote only reaches what is on screen, so there the list ends above that bar.
        val below = 32.dp + if (tv) 0.dp else covered
        LazyColumn(
            Modifier.padding(top = padding.calculateTopPadding(), bottom = if (tv) covered else 0.dp)
                // Alone in a wide window it is in the middle; beside the list it starts next to that.
                .then(if (chrome.alone) Modifier.fillMaxWidth().wrapContentWidth() else Modifier)
                .fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth().testTag("settings-content"),
            state = state,
            contentPadding = if (chrome.alone) PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = below)
            else PaddingValues(start = if (tv) 8.dp else 24.dp, end = if (tv) 8.dp else 24.dp, top = 12.dp + bar.top, bottom = below),
        ) {
            if (!chrome.alone) item("title") {
                Row(Modifier.padding(bottom = if (intro == null) 8.dp else 0.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    // A remote has its own Back button.
                    if (chrome.nested && !tv) IconButton(onClick = chrome.onBack) { Icon(Lucide.ArrowLeft, "Back") }
                    Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = if (chrome.nested && !tv) 4.dp else 0.dp).semantics { heading() })
                }
            }
            if (intro != null) item("intro") {
                // It lines up with the page's title, or with the group labels where a back arrow stands before the title.
                val inset = if (chrome.alone || (chrome.nested && !tv)) 16.dp else 0.dp
                Text(intro, style = MaterialTheme.typography.bodyMedium, color = Palette.muted, modifier = Modifier.padding(start = inset, end = inset, bottom = 20.dp))
            }
            content()
        }
    }
}

/** The settings that live on the server, once they are in: their shape until then, or why they aren't. */
internal fun LazyListScope.whenLoaded(vm: SettingsViewModel, content: LazyListScope.(ServerSettings) -> Unit) {
    val loaded = vm.settings
    if (vm.problem != null) block("problem") {
        val away = if (LocalOnDevice.current) DEVICE_NOT_ANSWERING else "Can't reach the server"
        RetryNotice(if (loaded is Load.Ok) away else "Couldn't load these settings", vm.problem, vm.retrying, vm::retry)
    }
    when (loaded) {
        Load.Loading -> block("loading") { SettingsPlaceholder() }
        is Load.Failed -> Unit
        is Load.Ok -> content(loaded.value)
    }
}
