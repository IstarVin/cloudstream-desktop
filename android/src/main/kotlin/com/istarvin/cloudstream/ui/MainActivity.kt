package com.istarvin.cloudstream.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayTargets
import com.istarvin.cloudstream.data.SavedServer
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.data.SharedLinks
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
/** Searches every source, or only [provider]. */
@Serializable data class SearchRoute(val q: String = "", val provider: String? = null)
@Serializable data object LibraryRoute
@Serializable data object DownloadsRoute
/** The settings: the list of pages, or a [page] of it ([SettingsPage.id]) down to one [repo], [plugin] or [part] ([LocalPart]). */
@Serializable data class SettingsRoute(val page: String? = null, val repo: String? = null, val plugin: String? = null, val part: String? = null)
@Serializable data class SectionRoute(val provider: String, val section: Int, val row: String, val name: String, val horizontal: Boolean = false)
@Serializable data class TitleRoute(val provider: String, val url: String)

class MainActivity : ComponentActivity() {
    /** A link shared to the app, waiting to be opened once the app is paired. */
    private var sharedLink by mutableStateOf<String?>(null)
    /** A notification about downloads was pressed. */
    private var openDownloads by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity (rotation) gets the same intent again; only a fresh launch carries a new share.
        if (savedInstanceState == null) take(intent)
        // The app is always dark: light status and navigation bar icons.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Root(sharedLink, onSharedLinkHandled = { sharedLink = null }, openDownloads, onDownloadsOpened = { openDownloads = false })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        // Reopening from Recents replays the original share; it was already handled.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action == OPEN_DOWNLOADS) openDownloads = true
        if (intent.action != Intent.ACTION_SEND) return
        val link = SharedLinks.extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
        if (link == null) Toast.makeText(this, "No web link in what was shared", Toast.LENGTH_SHORT).show() else sharedLink = link
    }

    private var volumeToast: Toast? = null

    /**
     * While this device controls another's player, the volume keys set that device's volume. The media session does
     * this with the app hidden; on screen the keys come here first, and Android may not route them while it's paused.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val up = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> true
            KeyEvent.KEYCODE_VOLUME_DOWN -> false
            else -> return super.onKeyDown(keyCode, event)
        }
        val volume = app.media.adjustRemoteVolume(up) ?: return super.onKeyDown(keyCode, event)
        val name = PlayTargets.controlled(app.cast.devices.value, app.cast.id)?.name ?: "Remote"
        volumeToast?.cancel()
        volumeToast = Toast.makeText(this, "$name volume: $volume", Toast.LENGTH_SHORT).also { it.show() }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && app.media.remote != null) true
        else super.onKeyUp(keyCode, event)

    companion object {
        /** Opens the Downloads page, when the app is on the server those of a notification are on: its own. */
        const val OPEN_DOWNLOADS = "com.istarvin.cloudstream.OPEN_DOWNLOADS"
    }
}

@Composable
private fun Root(sharedLink: String?, onSharedLinkHandled: () -> Unit, openDownloads: Boolean, onDownloadsOpened: () -> Unit) {
    val context = LocalContext.current
    val api = context.app.api
    val servers = context.app.servers
    // The server in use, by address; null shows sign-in.
    var current by remember { mutableStateOf(api.server?.baseUrl) }
    var pairMessage by remember { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        api.unauthorized.collect { refused ->
            // A late answer from a server the app has switched away from says nothing about this one.
            if (refused != api.server) return@collect
            pairMessage = "Your session expired or was revoked. Sign in again."
            context.app.cast.stop()
            current = null
        }
    }

    fun use(config: ServerConfig) {
        servers.use(config)
        pairMessage = null
        picking = false
        adding = false
        current = config.baseUrl
    }
    fun useThisDevice() = use(ServerConfig(ServerConfig.THIS_DEVICE, ""))
    fun pick(server: SavedServer) { if (server.baseUrl == current) picking = false else use(server.config) }

    val setupNews by context.app.setups.news.collectAsState()
    setupNews?.let { news ->
        // A toast cuts off after two lines, and is gone before a list of names is read.
        if (news.problem) AppDialog(context.app.setups::said, "Copying the setup", answer = DialogButton("OK", context.app.setups::said)) { Text(news.text) }
        else LaunchedEffect(news) {
            Toast.makeText(context, news.text, Toast.LENGTH_LONG).show()
            context.app.setups.said()
        }
    }

    val server = current
    if (server == null) {
        val saved by servers.list.collectAsState()
        PairScreen(
            message = pairMessage,
            // The one that was refused is already in the address field.
            saved = saved.filter { it.baseUrl != api.server?.baseUrl && !it.onDevice },
            onSaved = { use(it.config) },
            onThisDevice = ::useThisDevice,
            onPaired = ::use,
        )
        return
    }
    val onDevice = server == ServerConfig.THIS_DEVICE
    CompositionLocalProvider(LocalOnDevice provides onDevice, LocalUseThisDevice provides if (onDevice) null else ::useThisDevice) {
        ServerScope(server) {
            MainScaffold(
                sharedLink, onSharedLinkHandled, openDownloads, onDownloadsOpened,
                onUnpair = {
                    api.server?.let(servers::forget)
                    current = null
                },
                onSwitchServer = { picking = true },
                onPickServer = ::pick,
                onAddServer = { adding = true },
            )
            DeviceRequestPrompt()
        }
    }
    if (picking) ServerSheet(onPick = ::pick, onAdd = { picking = false; adding = true }, onDismiss = { picking = false })
    if (adding) AddServerDialog(onAdded = ::use, onDismiss = { adding = false })
}

internal data class Tab(val label: String, val icon: ImageVector, val route: Any) {
    /** Whether [entry] is this tab's first screen, not one opened from it. */
    fun isRoot(entry: NavBackStackEntry) = entry.destination.hasRoute(route::class) && !entry.isDetail()
}

/** Screens opened over another one, which Back returns to. */
private fun NavBackStackEntry.isDetail(): Boolean =
    destination.hasRoute<TitleRoute>() || destination.hasRoute<SectionRoute>() ||
        (destination.hasRoute<SettingsRoute>() && toRoute<SettingsRoute>().page != null)

internal val Tabs = listOf(
    Tab("Home", Lucide.House, HomeRoute),
    Tab("Search", Lucide.Search, SearchRoute()),
    Tab("Library", Lucide.Library, LibraryRoute),
    Tab("Downloads", Lucide.Download, DownloadsRoute),
    Tab("Settings", Lucide.Settings2, SettingsRoute()),
)

/** The Downloads tab's icon, with the number of downloads still going on a badge (none at 0). */
@Composable
internal fun TabIcon(tab: Tab, active: Int, tint: ComposeColor, size: androidx.compose.ui.unit.Dp) {
    if (tab.route != DownloadsRoute || active <= 0) {
        Icon(tab.icon, null, Modifier.size(size), tint = tint)
        return
    }
    BadgedBox(badge = { Badge(Modifier.clearAndSetSemantics { }) { Text(if (active > 99) "99+" else "$active") } }) {
        Icon(tab.icon, null, Modifier.size(size), tint = tint)
    }
}

/** What a screen reader says for a tab with a count; null where the label alone says it. */
internal fun tabDescription(tab: Tab, active: Int): String? =
    if (tab.route == DownloadsRoute && active > 0) "${tab.label}, $active active" else null

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainScaffold(
    sharedLink: String?,
    onSharedLinkHandled: () -> Unit,
    openDownloads: Boolean,
    onDownloadsOpened: () -> Unit,
    onUnpair: () -> Unit,
    onSwitchServer: () -> Unit,
    onPickServer: (SavedServer) -> Unit,
    onAddServer: () -> Unit,
) {
    val nav = rememberNavController()
    val onDevice = LocalOnDevice.current
    val tabs = Tabs
    val context = LocalContext.current
    // Every settings page works on the same state, and it outlives the pages: this server's own scope.
    val settingsOwner = checkNotNull(LocalViewModelStoreOwner.current)
    // A shared page link opens that title through the provider whose site it is on.
    LaunchedEffect(sharedLink) {
        val link = sharedLink ?: return@LaunchedEffect
        try {
            val provider = SharedLinks.findProvider(context.app.api.providers(), link)
            if (provider != null) nav.navigate(TitleRoute(provider.name, link))
            else Toast.makeText(context, "No installed provider matches ${SharedLinks.hostOf(link) ?: "that link"}", Toast.LENGTH_LONG).show()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, "Couldn't open the shared link: ${e.userMessage()}", Toast.LENGTH_LONG).show()
        }
        onSharedLinkHandled()
    }
    val entry by nav.currentBackStackEntryAsState()
    // The tab the open screen belongs to. A title or section keeps the tab it was opened from, also after a restart.
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(entry) {
        val e = entry ?: return@LaunchedEffect
        val own = tabs.indexOfFirst { e.destination.hasRoute(it.route::class) }
        if (own >= 0) tab = own else tab = e.savedStateHandle["tab"] ?: tab.also { e.savedStateHandle["tab"] = it }
    }
    // The Downloads badge needs the live list while the app is on screen (the screen itself shares the same stream).
    val downloads = context.app.downloads
    val scope = rememberCoroutineScope()
    val activeDownloads by downloads.activeCount.collectAsState()
    LifecycleStartEffect(Unit) {
        val release = downloads.use(scope)
        onStopOrDispose { release() }
    }
    if (onDevice && !LocalTv.current) AskToNotify(activeDownloads > 0)
    LifecycleStartEffect(Unit) {
        context.app.updater.checkDaily()
        onStopOrDispose { }
    }
    AppUpdatePrompts(onDownload = {
        // The page shows how the download goes and can cancel it. The settings' list says it too.
        val settings = nav.currentBackStackEntry?.takeIf { it.destination.hasRoute<SettingsRoute>() }?.toRoute<SettingsRoute>()
        if (settings == null || (settings.page != null && settings.page != SettingsPage.Updates.id)) nav.navigate(SettingsRoute(SettingsPage.Updates.id))
    })
    fun open(target: Tab, restore: Boolean = target.route != HomeRoute) {
        nav.navigate(target.route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            // Home always returns to the catalog, even when its saved stack contains a title.
            restoreState = restore
        }
    }
    LaunchedEffect(openDownloads) {
        if (!openDownloads) return@LaunchedEffect
        // Until the first screen is there, there is nothing to navigate.
        nav.currentBackStackEntryFlow.first()
        if (onDevice) open(tabs.first { it.route == DownloadsRoute }, restore = false)
        onDownloadsOpened()
    }
    /** Choosing the open tab goes back to its first screen. */
    fun choose(target: Tab) {
        if (target != tabs[tab]) return open(target)
        while (nav.currentBackStackEntry?.let(target::isRoot) == false) {
            // Opened from another tab's shortcut, so its first screen isn't below it.
            if (nav.previousBackStackEntry == null || !nav.popBackStack()) return open(target, restore = false)
        }
    }
    val toTitle: (String, String) -> Unit = { provider, url -> nav.navigate(TitleRoute(provider, url)) }
    val tv = LocalTv.current
    val railFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    // The focus memory of the screen that is open.
    val shown = remember { ShownScreen() }
    var onRail by remember { mutableStateOf(false) }
    var anyFocus by remember { mutableStateOf(false) }
    val window = LocalWindowInfo.current
    // Back on the rail can change the tab; the remote's focus goes along.
    LaunchedEffect(tab) { if (tv && onRail) railFocus.requestFocus() }
    // Nothing has the focus when the app starts, and what had it can go away under the remote, such as a finished download.
    // Start in the content then: the rail opens over the page while it has the focus.
    LaunchedEffect(tv, anyFocus, window.isWindowFocused) {
        if (!tv || anyFocus || !window.isWindowFocused) return@LaunchedEffect
        // A screen that just opened places it by itself first, and one that still loads may have nothing to focus yet.
        repeat(50) {
            delay(200)
            if (contentFocus.requestFocus()) return@LaunchedEffect
        }
        railFocus.requestFocus()
    }
    val windowSize = with(LocalDensity.current) { window.containerSize.toSize().toDpSize() }
    val wide = !tv && windowSize.width >= 600.dp
    // A phone on its side: no room for large headings.
    val short = !tv && windowSize.height < 480.dp
    val slideDistance = with(LocalDensity.current) { 32.dp.roundToPx() }
    val forwardOffset = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -slideDistance else slideDistance
    val edgeMargin = with(LocalDensity.current) { 8.dp.roundToPx() }
    val motion = remember(forwardOffset, edgeMargin) { NavigationMotion(forwardOffset, edgeMargin) }

    val labels = rememberBarLabels()
    LaunchedEffect(entry) { labels.reset() }
    val backdrop = rememberBackdrop()
    val density = LocalDensity.current
    val barsInset = with(density) { WindowInsets.systemBars.getBottom(this).toDp() }
    // A TV keeps the whole window clear of the system's bars.
    val statusBar = if (tv) 0.dp else with(density) { WindowInsets.systemBars.getTop(this).toDp() }
    var nowPlaying by remember { mutableStateOf(0.dp) }
    var checks by remember { mutableStateOf(false) }
    // The keyboard covers the bar at the bottom, and the screen then ends above the keyboard.
    val space = when {
        tv -> BarSpace(top = 12.dp, bottom = 12.dp)
        WindowInsets.isImeVisible -> BarSpace(top = if (wide) BarGapTop + CompactBarHeight else 0.dp)
        wide -> BarSpace(top = BarGapTop + CompactBarHeight, bottom = barsInset + nowPlaying)
        else -> BarSpace(bottom = barsInset + BarGap + BarHeight + nowPlaying)
    }

    Box(Modifier.fillMaxSize().onFocusChanged { anyFocus = it.hasFocus }) {
        Row(
            Modifier.fillMaxSize()
                .then(if (tv) Modifier else Modifier.nestedScroll(labels))
                // For the glass of the bar and of what opens over the page.
                .backdropSource(backdrop)
                // The top is each screen's to keep clear of ([Screen]): a title's page and Home's hero draw under the status bar.
                .windowInsetsPadding(if (tv) WindowInsets.systemBars else WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
                // The keyboard's height includes the bar at the bottom, so it comes before that is taken out: the bar is
                // in the space the screens are told to keep.
                .imePadding().consumeWindowInsets(WindowInsets.systemBars),
        ) {
            // Peer tabs crossfade; details move along a shared axis, reversed for Back. A back gesture previews the
            // pop with Android's predictive-back motion (the detail shrinks away) and the same motion commits it.
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                // A wide window's extra side space. On touch screens the gutter grows instead, except around the settings,
                // whose own padding doesn't.
                val side = if (maxWidth >= 900.dp) 20.dp else 0.dp
                CompositionLocalProvider(
                    LocalCatalogLayout provides (maxWidth - if (tv) RailSpace else 0.dp).let { CatalogLayout(expanded = it >= 720.dp, television = tv, short = short, width = it) },
                    LocalSavedTitles provides rememberSavedTitles(context.app.api),
                    // The browser checks stand under the bar, and the screen under them.
                    LocalBarSpace provides if (checks) space.copy(top = 0.dp) else space,
                    LocalStatusBar provides if (checks) 0.dp else statusBar,
                    LocalPageBackdrop provides backdrop.takeUnless { tv },
                    LocalMenuBackdrop provides backdrop,
                ) {
                    Column(Modifier.widthIn(max = 1400.dp).fillMaxSize()) {
                        Box(if (tv) Modifier.padding(start = RailSpace) else Modifier) { BrowserChecks(top = statusBar + space.top, onShown = { checks = it }) }
                        NavHost(
                            nav, startDestination = HomeRoute, modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().focusRequester(contentFocus).focusGroup(),
                            enterTransition = { motion.enter(detail = targetState.isDetail()) },
                            exitTransition = { motion.exit(detail = targetState.isDetail()) },
                            popEnterTransition = { motion.enter(detail = initialState.isDetail(), back = true) },
                            popExitTransition = { motion.exit(detail = initialState.isDetail(), back = true) },
                            predictivePopEnterTransition = { motion.predictiveEnter(detail = initialState.isDetail()) },
                            predictivePopExitTransition = { edge -> motion.predictiveExit(detail = initialState.isDetail(), swipeEdge = edge) },
                        ) {
                            composable<HomeRoute> {
                                // Home keeps clear of the status bar itself, while it has no hero.
                                Screen(railFocus, shown, { onRail }, underStatusBar = true, underRail = true) {
                                    HomeScreen(
                                        onTitle = toTitle,
                                        onSection = { p, s, row, name, horizontal -> nav.navigate(SectionRoute(p, s, row, name, horizontal)) },
                                        // Over Home, so Back returns to it.
                                        onManage = { nav.navigate(SettingsRoute(SettingsPage.Plugins.id)) },
                                        onLocal = { nav.navigate(SettingsRoute(SettingsPage.Local.id)) },
                                        onSwitchServer = onSwitchServer,
                                        onPickServer = onPickServer,
                                        onSearch = { query, source ->
                                            nav.navigate(SearchRoute(query, source)) {
                                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                                launchSingleTop = true
                                            }
                                        },
                                    )
                                }
                            }
                            composable<SearchRoute> {
                                val r = it.toRoute<SearchRoute>()
                                Screen(railFocus, shown, { onRail }, underRail = true) { SearchScreen(initial = r.q, initialSource = r.provider, onTitle = toTitle) }
                            }
                            composable<LibraryRoute> { Screen(railFocus, shown, { onRail }) { LibraryScreen(onTitle = toTitle, onBrowse = { open(tabs.first()) }) } }
                            composable<DownloadsRoute> { Screen(railFocus, shown, { onRail }) { DownloadsScreen(onTitle = toTitle, onBrowse = { open(tabs.first()) }) } }
                            composable<SettingsRoute> { settings ->
                                val vm = viewModel(settingsOwner) { SettingsViewModel(context.app) }
                                // Two quick taps must not open a page twice, or leave two.
                                val ready = { settings.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
                                Screen(railFocus.takeUnless { settings.isDetail() }, shown, { onRail }) {
                                    Box(if (tv) Modifier.padding(start = 28.dp, end = 32.dp) else Modifier.padding(horizontal = side), propagateMinConstraints = true) {
                                        SettingsScreen(
                                            onUnpair = onUnpair, onPickServer = onPickServer, onAddServer = onAddServer,
                                            route = settings.toRoute(),
                                            onOpen = { if (ready()) nav.navigate(it) }, onBack = { if (ready()) nav.popBackStack() },
                                            vm = vm,
                                        )
                                    }
                                }
                            }
                            composable<SectionRoute> {
                                val r = it.toRoute<SectionRoute>()
                                Screen(null, shown, { onRail }) { SectionScreen(r.provider, r.section, r.row, r.name, r.horizontal, onTitle = toTitle, onBack = { nav.popBackStack() }) }
                            }
                            composable<TitleRoute> {
                                val r = it.toRoute<TitleRoute>()
                                Screen(null, shown, { onRail }, underStatusBar = true, underRail = true) {
                                    // Downloads and Search open over the title, so Back returns to it.
                                    TitleScreen(
                                        r.provider, r.url,
                                        onTitle = toTitle,
                                        onBack = { nav.popBackStack() },
                                        onDownloads = { nav.navigate(DownloadsRoute) { launchSingleTop = true } },
                                        onSearch = { query -> nav.navigate(SearchRoute(query)) { launchSingleTop = true } },
                                        onMatch = { name -> nav.navigate(SettingsRoute(SettingsPage.Local.id, part = LocalPart.find(name))) { launchSingleTop = true } },
                                    )
                                }
                            }
                        }
                        // The remote for the device this one plays on, like the web UI's now-playing bar.
                        if (tv) NowPlayingBar(Modifier.padding(start = RailSpace + 32.dp, end = 32.dp, bottom = 8.dp), onTitle = toTitle)
                    }
                }
            }
        }
        if (tv) TvRail(tabs, tab, activeDownloads, railFocus, onRail, { onRail = it }, ::choose, Modifier.align(Alignment.CenterStart)) {
            shown.memory?.let { it.last ?: it.start } ?: contentFocus
        }
        if (!tv) Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.widthIn(max = 760.dp).onSizeChanged { nowPlaying = with(density) { it.height.toDp() } }) {
                CompositionLocalProvider(LocalPageBackdrop provides backdrop, LocalMenuBackdrop provides backdrop) { NowPlayingBar(onTitle = toTitle) }
            }
            if (!wide) FloatingBar(tabs, tab, activeDownloads, labels, backdrop, ::choose, Modifier.padding(bottom = BarGap))
        }
        if (wide) FloatingBar(
            tabs, tab, activeDownloads, labels = null, backdrop, ::choose,
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(top = BarGapTop),
        )
    }
}

/** The focus memory of the screen that is open, for the rail to lead back into it. */
private class ShownScreen(var memory: FocusMemory? = null)

/**
 * One destination. It remembers what a remote was on, so coming back lands there again. On a tab ([rail] given) Back
 * first goes to the rail, which then leads out of the app. It starts below the status bar, unless it draws [underStatusBar],
 * and on a TV beside the rail, unless its shelves and pictures pass [underRail].
 */
@Composable
private fun Screen(
    rail: FocusRequester?, shown: ShownScreen, onRail: () -> Boolean, underStatusBar: Boolean = false, underRail: Boolean = false, content: @Composable () -> Unit,
) {
    val memory = rememberSaveable(saver = FocusMemory.Saver) { FocusMemory() }
    // Opened from the rail, which keeps the focus so the remote can go on to the next tab.
    remember(memory) { memory.also { it.placed = onRail() } }
    DisposableEffect(memory) {
        shown.memory = memory
        onDispose { if (shown.memory === memory) shown.memory = null }
    }
    if (rail != null) BackHandler(enabled = LocalTv.current && !onRail()) { rail.requestFocus() }
    val rails = if (LocalTv.current) RailSpace else 0.dp
    CompositionLocalProvider(LocalFocusMemory provides memory, LocalRailSpace provides if (underRail) rails else 0.dp) {
        Box(Modifier.fillMaxSize().padding(start = if (underRail) 0.dp else rails, top = if (underStatusBar) 0.dp else LocalStatusBar.current), propagateMinConstraints = true) { content() }
    }
}
