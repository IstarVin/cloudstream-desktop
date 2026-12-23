package com.istarvin.cloudstream.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.navigation.NavDestination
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
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
@Serializable data class SearchRoute(val q: String = "")
@Serializable data object LibraryRoute
@Serializable data object DownloadsRoute
@Serializable data object SettingsRoute
@Serializable data class SectionRoute(val provider: String, val section: Int, val row: String, val name: String)
@Serializable data class TitleRoute(val provider: String, val url: String)

class MainActivity : ComponentActivity() {
    /** A link shared to the app, waiting to be opened once the app is paired. */
    private var sharedLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity (rotation) gets the same intent again; only a fresh launch carries a new share.
        if (savedInstanceState == null) takeSharedLink(intent)
        // The app is always dark: light status and navigation bar icons.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Root(sharedLink, onSharedLinkHandled = { sharedLink = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeSharedLink(intent)
    }

    private fun takeSharedLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        // Reopening from Recents replays the original share; it was already handled.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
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
}

@Composable
private fun Root(sharedLink: String?, onSharedLinkHandled: () -> Unit) {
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
    fun pick(server: SavedServer) { if (server.baseUrl == current) picking = false else use(server.config) }

    val server = current
    if (server == null) {
        val saved by servers.list.collectAsState()
        PairScreen(
            message = pairMessage,
            // The one that was refused is already in the address field.
            saved = saved.filter { it.baseUrl != api.server?.baseUrl },
            onSaved = { use(it.config) },
            onPaired = ::use,
        )
        return
    }
    ServerScope(server) {
        MainScaffold(
            sharedLink, onSharedLinkHandled,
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
    if (picking) ServerSheet(onPick = ::pick, onAdd = { picking = false; adding = true }, onDismiss = { picking = false })
    if (adding) AddServerDialog(onAdded = ::use, onDismiss = { adding = false })
}

private data class Tab(val label: String, val icon: ImageVector, val route: Any)

/** The Downloads tab's icon, with the number of downloads still going on a badge (none at 0). */
@Composable
private fun TabIcon(tab: Tab, active: Int, tint: ComposeColor, size: androidx.compose.ui.unit.Dp) {
    if (tab.route != DownloadsRoute || active <= 0) {
        Icon(tab.icon, null, Modifier.size(size), tint = tint)
        return
    }
    BadgedBox(badge = { Badge(Modifier.clearAndSetSemantics { }) { Text(if (active > 99) "99+" else "$active") } }) {
        Icon(tab.icon, null, Modifier.size(size), tint = tint)
    }
}

/** What a screen reader says for a tab with a count; null where the label alone says it. */
private fun tabDescription(tab: Tab, active: Int): String? =
    if (tab.route == DownloadsRoute && active > 0) "${tab.label}, $active active" else null

@Composable
private fun MainScaffold(
    sharedLink: String?,
    onSharedLinkHandled: () -> Unit,
    onUnpair: () -> Unit,
    onSwitchServer: () -> Unit,
    onPickServer: (SavedServer) -> Unit,
    onAddServer: () -> Unit,
) {
    val nav = rememberNavController()
    val context = LocalContext.current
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
    val tabs = listOf(
        Tab("Home", Icons.Rounded.Home, HomeRoute),
        Tab("Search", Icons.Rounded.Search, SearchRoute()),
        Tab("Library", Icons.Rounded.VideoLibrary, LibraryRoute),
        Tab("Downloads", Icons.Rounded.Download, DownloadsRoute),
        Tab("Settings", Icons.Rounded.Settings, SettingsRoute),
    )
    val entry by nav.currentBackStackEntryAsState()
    val dest = entry?.destination
    // The Downloads badge needs the live list while the app is on screen (the screen itself shares the same stream).
    val downloads = context.app.downloads
    val scope = rememberCoroutineScope()
    val activeDownloads by downloads.activeCount.collectAsState()
    LifecycleStartEffect(Unit) {
        val release = downloads.use(scope)
        onStopOrDispose { release() }
    }
    fun open(route: Any) {
        if (nav.currentDestination?.hasRoute(route::class) == true) return
        nav.navigate(route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            // Home always returns to the catalog, even when its saved stack contains a title.
            restoreState = route != HomeRoute
        }
    }
    val toTitle: (String, String) -> Unit = { provider, url -> nav.navigate(TitleRoute(provider, url)) }
    val tv = LocalTv.current
    val initialFocus = remember { FocusRequester() }
    InitialTvFocus(initialFocus)
    val wide = tv || LocalWindowInfo.current.containerSize.width >= with(LocalDensity.current) { 600.dp.roundToPx() }
    val slideDistance = with(LocalDensity.current) { 32.dp.roundToPx() }
    val forwardOffset = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -slideDistance else slideDistance
    val edgeMargin = with(LocalDensity.current) { 8.dp.roundToPx() }
    val motion = remember(forwardOffset, edgeMargin) { NavigationMotion(forwardOffset, edgeMargin) }

    Scaffold(
        bottomBar = {
            if (!wide) Column {
                HorizontalDivider(color = Palette.line)
                Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup().padding(vertical = 6.dp)) {
                    tabs.forEach { tab ->
                        val selected = dest?.hasRoute(tab.route::class) == true
                        val description = tabDescription(tab, activeDownloads)
                        Column(
                            Modifier.weight(1f).clip(MaterialTheme.shapes.small)
                                .selectable(selected, role = Role.Tab, onClick = { open(tab.route) })
                                .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
                                .padding(vertical = 6.dp).heightIn(min = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Box(Modifier.size(40.dp, 28.dp).background(if (selected) Palette.accentSoft else ComposeColor.Transparent, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                                TabIcon(tab, activeDownloads, if (selected) Palette.accent else Palette.muted, 22.dp)
                            }
                            Text(
                                tab.label, style = MaterialTheme.typography.labelMedium, color = if (selected) Palette.accent else Palette.muted,
                                modifier = if (description != null) Modifier.clearAndSetSemantics { } else Modifier,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (wide) Column(
                Modifier.width(if (tv) 96.dp else 200.dp).fillMaxHeight()
                    .background(Palette.surface).verticalScroll(rememberScrollState())
                    .selectableGroup().padding(horizontal = if (tv) 8.dp else 12.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (tv) Arrangement.Center else Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Palette.accent, modifier = Modifier.size(24.dp))
                    if (!tv) Text("Cloudstream", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(12.dp))
                tabs.forEach { tab ->
                    val selected = dest?.hasRoute(tab.route::class) == true
                    val description = tabDescription(tab, activeDownloads)
                    val itemModifier =
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                            .background(if (selected) Palette.accentSoft else ComposeColor.Transparent)
                            .then(if (tab == tabs.first()) Modifier.focusRequester(initialFocus) else Modifier)
                            .tvFocusIndicator(shape = MaterialTheme.shapes.small)
                            .selectable(selected, role = Role.Tab, onClick = { open(tab.route) })
                            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
                            .heightIn(min = 52.dp).padding(horizontal = if (tv) 6.dp else 14.dp, vertical = 12.dp)
                    val itemContent: @Composable () -> Unit = {
                        TabIcon(tab, activeDownloads, if (selected) Palette.accent else Palette.muted, if (tv) 24.dp else 22.dp)
                        Text(tab.label, style = MaterialTheme.typography.labelLarge, color = if (selected) Palette.accent else Palette.muted,
                            textAlign = if (tv) TextAlign.Center else TextAlign.Start,
                            modifier = if (description != null) Modifier.clearAndSetSemantics { } else Modifier)
                    }
                    if (tv) {
                        Column(itemModifier, horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) { itemContent() }
                    } else {
                        Row(itemModifier, verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) { itemContent() }
                    }
                }
            }
            if (wide) VerticalDivider(color = Palette.line)
            // Peer tabs crossfade; details move along a shared axis, reversed for Back. A back gesture previews the
            // pop with Android's predictive-back motion (the detail shrinks away) and the same motion commits it.
            val pushes = { d: NavDestination? -> d?.hasRoute<TitleRoute>() == true || d?.hasRoute<SectionRoute>() == true }
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxHeight()
                    .then(if (tv) Modifier.padding(horizontal = 24.dp, vertical = 12.dp) else Modifier),
                contentAlignment = Alignment.TopCenter,
            ) {
                CompositionLocalProvider(LocalCatalogLayout provides CatalogLayout(expanded = maxWidth >= 720.dp, television = tv)) {
                    Column(Modifier.widthIn(max = 1400.dp).fillMaxSize().padding(horizontal = if (maxWidth >= 900.dp) 20.dp else 0.dp)) {
                        BrowserChecks()
                        NavHost(
                            nav, startDestination = HomeRoute, modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().focusGroup(),
                            enterTransition = { motion.enter(detail = pushes(targetState.destination)) },
                            exitTransition = { motion.exit(detail = pushes(targetState.destination)) },
                            popEnterTransition = { motion.enter(detail = pushes(initialState.destination), back = true) },
                            popExitTransition = { motion.exit(detail = pushes(initialState.destination), back = true) },
                            predictivePopEnterTransition = { motion.predictiveEnter(detail = pushes(initialState.destination)) },
                            predictivePopExitTransition = { edge -> motion.predictiveExit(detail = pushes(initialState.destination), swipeEdge = edge) },
                        ) {
                            composable<HomeRoute> {
                                HomeScreen(
                                    onTitle = toTitle,
                                    onSection = { p, s, row, name -> nav.navigate(SectionRoute(p, s, row, name)) },
                                    onManage = { open(SettingsRoute) },
                                    onSwitchServer = onSwitchServer,
                                    onSearch = { query ->
                                        nav.navigate(SearchRoute(query)) {
                                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                        }
                                    },
                                )
                            }
                            composable<SearchRoute> { SearchScreen(initial = it.toRoute<SearchRoute>().q, onTitle = toTitle) }
                            composable<LibraryRoute> { LibraryScreen(onTitle = toTitle, onBrowse = { open(HomeRoute) }) }
                            composable<DownloadsRoute> { DownloadsScreen(onTitle = toTitle, onBrowse = { open(HomeRoute) }) }
                            composable<SettingsRoute> { SettingsScreen(onUnpair = onUnpair, onPickServer = onPickServer, onAddServer = onAddServer) }
                            composable<SectionRoute> {
                                val r = it.toRoute<SectionRoute>()
                                SectionScreen(r.provider, r.section, r.row, r.name, onTitle = toTitle, onBack = { nav.popBackStack() })
                            }
                            composable<TitleRoute> {
                                val r = it.toRoute<TitleRoute>()
                                TitleScreen(r.provider, r.url, onTitle = toTitle, onBack = { nav.popBackStack() }, onDownloads = { nav.navigate(DownloadsRoute) { launchSingleTop = true } })
                            }
                        }
                        // The remote for the device this one plays on, like the web UI's now-playing bar.
                        NowPlayingBar(onTitle = toTitle)
                    }
                }
            }
        }
    }
}
