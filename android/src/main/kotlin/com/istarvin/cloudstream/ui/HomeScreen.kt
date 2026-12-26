package com.istarvin.cloudstream.ui

import android.app.Application
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.LocalActivity
import desktop.api.SearchItem
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.rounded.Search
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import desktop.api.ContinueEntry
import desktop.api.HomeSection
import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.ProviderDto
import desktop.api.StatusDto
import com.istarvin.cloudstream.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val api = application.app.api
    private val prefs = application.app.prefs
    private val server = api.server?.baseUrl.orEmpty()
    /** The featured titles of a touch screen; it asks for nothing until such a screen opens it. */
    internal val hero = HomeHero(
        viewModelScope,
        object : HeroMemory {
            override suspend fun source() = prefs.homeProvider(server)
            override suspend fun bare() = prefs.homeWithoutHero(server)
            override suspend fun setBare(source: String, bare: Boolean) { prefs.setHomeWithoutHero(server, source, bare) }
        },
        details = { api.details(it.provider, it.url) },
        picture = { loadBackdrop(getApplication(), it) },
    )
    /** A shelf the hero asked for before it was on screen. */
    private var askedAhead: Int? = null

    val providers = MutableStateFlow<Load<List<ProviderDto>>>(Load.Loading)
    val provider = MutableStateFlow<String?>(null)
    val categories = MutableStateFlow<Set<String>>(emptySet())
    private var sectionJob: Job? = null
    private val pageJobs = mutableListOf<Job>()
    val sections = MutableStateFlow<Load<List<HomeSection>>>(Load.Loading)
    internal val pages = mutableStateMapOf<Int, HomeSectionPager>()
    val continueWatching = MutableStateFlow<List<ContinueEntry>>(emptyList())
    val status = MutableStateFlow<StatusDto?>(null)
    val refreshing = MutableStateFlow(false)
    /** Only fetched while there is nothing to browse, to say why. */
    val plugins = MutableStateFlow<List<PluginDto>?>(null)
    val pluginSource = MutableStateFlow<PluginSourceDto?>(null)
    val checkError = MutableStateFlow<String?>(null)
    /** The collections failed and are being asked for again; they stay as they are meanwhile. */
    var retrying by mutableStateOf(false)
        private set

    private val nothingToBrowse get() = providers.value is Load.Ok && provider.value == null

    init {
        viewModelScope.launch { categories.value = ContentTypes.normalize(prefs.homeCategories.first()) }
        load()
        // A change to this device's NSFW choice changes which providers and titles show.
        viewModelScope.launch { api.showNsfwChoice.drop(1).collect { load() } }
        // Plugins build in the background after the server starts; show the progress and reload when they're in.
        viewModelScope.launch {
            while (true) {
                val s = runCatching { api.status() }.getOrNull()
                val wasBuilding = status.value?.building == true
                status.value = s
                if (s != null && wasBuilding && !s.building) load()
                // Keeps looking while there is nothing to show, so plugins appear as they load.
                else if (nothingToBrowse) {
                    if (runCatching { api.providers() }.getOrNull()?.any { it.hasMainPage } == true) load() else checkPlugins()
                }
                delay(if (s?.building == true || providers.value !is Load.Ok || provider.value == null) 4000 else 30_000)
            }
        }
    }

    fun load() = viewModelScope.launch {
        refreshing.value = true
        try {
            val list = api.providers()
            providers.value = Load.Ok(list)
            val saved = prefs.homeProvider(server)
            val withHome = list.filter { it.hasMainPage }
            val chosen = withHome.firstOrNull { it.name == saved } ?: withHome.firstOrNull()
            choose(chosen?.name, remember = false)
            if (chosen == null) checkPlugins()
        } catch (e: Exception) {
            providers.value = Load.Failed(e.userMessage())
            if (provider.value == null) hero.none()
        }
        refreshContinue().join()
        refreshing.value = false
    }

    /** What was watched moves on while Home is left open behind the player. */
    fun refreshContinue() = viewModelScope.launch {
        runCatching { continueWatching.value = api.continueWatching() }
    }

    private suspend fun checkPlugins() {
        runCatching {
            plugins.value = api.plugins()
            pluginSource.value = api.pluginSource()
        }.fold({ checkError.value = null }, { checkError.value = it.userMessage() })
    }

    fun retrySections() {
        val p = provider.value ?: return
        if (retrying) return
        retrying = true
        sectionJob = viewModelScope.launch {
            try {
                sections.value = fetchSections(p)
                if (sections.value is Load.Ok) hero.retry()
            } finally {
                retrying = false
            }
        }
    }

    private suspend fun fetchSections(name: String): Load<List<HomeSection>> = try {
        Load.Ok(api.homeSections(name))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Load.Failed(e.userMessage())
    }

    fun choose(name: String?, remember: Boolean = true) {
        sectionJob?.cancel()
        pageJobs.forEach { it.cancel() }
        pageJobs.clear()
        provider.value = name
        pages.clear()
        askedAhead = null
        if (name == null) {
            sections.value = Load.Ok(emptyList())
            hero.none()
            return
        }
        if (remember) viewModelScope.launch { prefs.setHomeProvider(server, name) }
        sections.value = Load.Loading
        sectionJob = viewModelScope.launch { sections.value = fetchSections(name) }
        // Only the viewer's own pick is remembered.
        hero.choose(name, picked = remember, items = ::heroItems)
    }

    /** What the hero picks from, once the first shelf is in: it asks for that shelf as the shelf itself would. */
    private suspend fun heroItems(): List<SearchItem>? {
        val shelves = (sections.first { it !is Load.Loading } as? Load.Ok)?.value ?: return null
        val first = shelves.firstOrNull() ?: return emptyList()
        if (first.index !in pages) askedAhead = first.index
        loadSection(first.index)
        val pager = pages[first.index] ?: return null
        // An error stays while it is being tried again.
        snapshotFlow { pager.pages.isNotEmpty() || !pager.loading && pager.error != null }.first { it }
        return pager.pages.firstOrNull()?.let { heroCandidates(it.rows) }
    }

    /** A shelf coming on screen. If it failed while only the hero had asked, it shows that rather than asking again. */
    fun showSection(index: Int) {
        if (index == askedAhead) {
            askedAhead = null
            if (pages[index]?.error != null) return
        }
        loadSection(index)
    }

    fun setCategories(ids: Set<String>) {
        categories.value = ContentTypes.normalize(ids)
        viewModelScope.launch { prefs.setHomeCategories(categories.value) }
    }

    fun loadSection(index: Int, more: Boolean = false) {
        val p = provider.value ?: return
        val pager = pages.getOrPut(index) { HomeSectionPager() }
        if (!more && pager.pages.isNotEmpty()) return
        pageJobs += viewModelScope.launch {
            pager.more { page -> api.home(p, index, page) }
            // The hero's own shelf may have failed before.
            if (!more && pager.pages.isNotEmpty() && index == (sections.value as? Load.Ok)?.value?.firstOrNull()?.index) hero.retry()
        }
    }
}

@Composable
fun HomeScreen(onTitle: (String, String) -> Unit, onSection: (String, Int, String, String) -> Unit, onManage: () -> Unit, onSwitchServer: () -> Unit, onSearch: (query: String, source: String?) -> Unit = { _, _ -> }) {
    val vm: HomeViewModel = viewModel()
    val providers by vm.providers.collectAsState()
    val provider by vm.provider.collectAsState()
    val sections by vm.sections.collectAsState()
    val cont by vm.continueWatching.collectAsState()
    val status by vm.status.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val categories by vm.categories.collectAsState()
    val tv = LocalTv.current
    val expanded = LocalCatalogLayout.current.expanded
    // A phone: the titles should start near the top, so searching the source is a button beside its name.
    val compact = !expanded && !tv
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var resuming by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshContinue() }

    /** Plays where the episode was left, without going through the title's page. */
    fun resume(entry: ContinueEntry) {
        if (resuming != null) return
        resuming = entry.provider + entry.url
        scope.launch {
            try {
                val details = context.app.api.details(entry.provider, entry.url)
                playEpisode(context, scope, details, entry.episodeData) { snackbar.showSnackbar(it) }
                resuming = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                resuming = null
                snackbar.showSnackbar("Couldn't play ${entry.title}: ${e.userMessage()}")
            }
        }
    }

    val feed = (sections as? Load.Ok)?.value.orEmpty()
    // A dead source fails row by row. Once one has failed and none has worked, the rest are asked too, to tell the two apart.
    val probe by remember(feed) {
        derivedStateOf {
            val pagers = feed.map { vm.pages[it.index] }
            pagers.any { it?.error != null } && pagers.none { it != null && it.pages.isNotEmpty() }
        }
    }
    val allFailed by remember(feed) {
        derivedStateOf { feed.isNotEmpty() && feed.all { s -> vm.pages[s.index].let { it != null && it.pages.isEmpty() && it.error != null } } }
    }
    LaunchedEffect(probe, feed) { if (probe) feed.forEach { if (vm.pages[it.index] == null) vm.loadSection(it.index) } }
    // Nothing from any plugin has a home page: there is no source to choose, only the reason to give.
    val nothing = providers is Load.Ok && provider == null

    val bar = LocalBarSpace.current
    val statusBar = LocalStatusBar.current
    if (!tv) {
        val activity = LocalActivity.current
        DisposableEffect(vm) {
            vm.hero.open()
            // Turning the device or changing the language makes the screen again, which doesn't open Home again.
            onDispose { if (activity?.isChangingConfigurations == true) vm.hero.remake() }
        }
    }
    // With a hero the page starts at the top of the window; without one it keeps below the status bar.
    val featured = !tv && !nothing && vm.hero.shown
    val list = rememberLazyListState()
    val inView by remember(list) {
        derivedStateOf {
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
            list.firstVisibleItemIndex == 0 && first != null && list.firstVisibleItemScrollOffset <= first.size / 2
        }
    }
    val statusPx = with(LocalDensity.current) { statusBar.roundToPx() }
    // The hero has scrolled out from behind the status bar.
    val covered by remember(list, statusPx) {
        derivedStateOf {
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
            list.firstVisibleItemIndex > 0 || first != null && list.firstVisibleItemScrollOffset >= first.size - statusPx
        }
    }
    // Where there is a hero, the field stands at the end of the source row if it fits there.
    val fieldInRow = featured && expanded && LocalCatalogLayout.current.width >= 840.dp
    @Composable
    fun SearchHere(modifier: Modifier) {
        RemoteTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(provider?.let { "Search $it" } ?: "Search titles…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Palette.muted) },
            trailingIcon = {
                Button(shape = MaterialTheme.shapes.control, onClick = { onSearch(query.trim(), provider) }, modifier = Modifier.padding(end = 6.dp), contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Go") }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch(query.trim(), provider) }),
            modifier = modifier,
        )
    }
    Box(Modifier.fillMaxSize().padding(top = if (featured) 0.dp else statusBar)) {
        HomeRefreshContainer(isRefreshing = refreshing, onRefresh = { vm.load() }, indicatorTop = bar.top + if (featured) statusBar else 0.dp) {
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = if (featured) 0.dp else bar.top, bottom = 24.dp + bar.bottom)) {
                // Either way the page could start would be a flash of the wrong one.
                if (!tv && vm.hero.deciding) return@LazyColumn
                if (featured) item(key = "hero") {
                    HomeHeroBlock(
                        vm.hero,
                        scrolled = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset else 0 },
                        inView = inView,
                        onTitle = onTitle,
                    ) {
                        // The server button has no look of its own for a picture: the cast button's, behind it.
                        CompositionLocalProvider(LocalContentColor provides Palette.onImage) {
                            Box(Modifier.padding(8.dp).drawBehind { if (size.minDimension > 0f) drawCircle(Palette.scrim, 20.dp.toPx()) }) {
                                ServerButton(onSwitchServer)
                            }
                        }
                        CastButton(overImage = true)
                    }
                }
                else item(key = "heading") {
                    ScreenHeading("Home", subtitle = "Your next watch starts here.".takeUnless { compact }, bottom = 12.dp.takeIf { compact }) {
                        if (tv) {
                            IconButton(onClick = { vm.load() }, modifier = Modifier.tvFocusIndicator()) {
                                Icon(Icons.Rounded.Refresh, "Refresh home")
                            }
                        }
                        ServerButton(onSwitchServer)
                        if (expanded && !tv) SearchHere(Modifier.width(320.dp))
                        CastButton()
                    }
                }
                if (!nothing) item(key = "source") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(top = if (featured) HeroRowGap else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SourceSelector(
                            current = (providers as? Load.Ok)?.value?.firstOrNull { it.name == provider },
                            onClick = { picking = true },
                            modifier = (if (compact) Modifier.weight(1f) else Modifier.width(360.dp)).tvRemembersFocus("source"),
                        )
                        if (!expanded || tv || featured && !fieldInRow) provider?.let { source ->
                            SearchSourceButton(source, Modifier.tvRemembersFocus("search-source")) { onSearch("", source) }
                        }
                        // A phone finds it inside the picker.
                        if (!compact) TextButton(onClick = onManage, modifier = Modifier.tvFocusIndicator(), colors = ButtonDefaults.textButtonColors(contentColor = Palette.muted)) { Text("Manage plugins") }
                        if (fieldInRow) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { SearchHere(Modifier.widthIn(max = 320.dp).fillMaxWidth()) }
                    }
                }
                if (tv && refreshing) {
                    item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Gutter)) }
                }
                status?.takeIf { it.building && !nothing }?.let { s ->
                    item(key = "building") {
                        Column(Modifier.padding(horizontal = Gutter, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Loading plugins… ${s.loaded} of ${s.plugins} ready", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                            LinearProgressIndicator(progress = { if (s.plugins > 0) s.loaded / s.plugins.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                if (cont.isNotEmpty() && !nothing) {
                    item(key = "continue-title") {
                        if (tv) SectionTitle("Continue watching", Modifier.padding(start = Gutter, end = Gutter, top = 16.dp, bottom = 4.dp))
                        else ShelfHeading { SectionTitle("Continue watching") }
                    }
                    item(key = "continue") {
                        Shelf {
                            items(cont, key = { it.provider + it.url }) { c ->
                                ContinueWatchingCard(
                                    c, Modifier.tvRemembersFocus("continue:${c.provider}:${c.url}"),
                                    onPlay = if (tv) null else ({ resume(c) }),
                                    playBusy = resuming == c.provider + c.url,
                                    onClick = { onTitle(c.provider, c.url) },
                                )
                            }
                        }
                    }
                }
                when (val p = providers) {
                    is Load.Failed -> item(key = "failed") { LoadError("Couldn't load sources", p.message, { vm.load() }, busy = refreshing) }
                    Load.Loading -> item(key = "loading") { CatalogLoading() }
                    is Load.Ok -> if (nothing) {
                        item(key = "nothing") { NothingToBrowse(vm, onManage) }
                    } else when (val s = sections) {
                        Load.Loading -> item(key = "loading") { CatalogLoading() }
                        is Load.Failed -> item(key = "failed") {
                            LoadError(FEED_FAILED, s.message, { vm.retrySections() }, busy = vm.retrying, onChange = { picking = true })
                        }
                        is Load.Ok -> if (s.value.isEmpty()) {
                            item(key = "empty") {
                                EmptyState(
                                    Icons.Rounded.VideoLibrary, "No collections available", "Try another source to find something to watch.",
                                    actionLabel = "Change source", onAction = { picking = true },
                                )
                            }
                        } else if (allFailed) {
                            item(key = "failed") {
                                LoadError(
                                    FEED_FAILED, vm.pages[s.value.first().index]?.error, { s.value.forEach { vm.loadSection(it.index) } },
                                    busy = s.value.any { vm.pages[it.index]?.loading == true }, onChange = { picking = true },
                                )
                            }
                        } else {
                            items(s.value, key = { "section-${it.index}" }) { section ->
                                HomeSectionRows(vm, section, onTitle = onTitle, onMore = { row -> onSection(provider!!, section.index, row, section.name) })
                            }
                        }
                    }
                }
            }
        }
        if (featured) TopCover(covered, Modifier.align(Alignment.TopCenter))
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bar.bottom))
    }

    if (picking) {
        ProviderPicker(
            providers = (providers as? Load.Ok)?.value?.filter { it.hasMainPage }.orEmpty(),
            selected = provider,
            categories = categories,
            onCategories = vm::setCategories,
            onManage = { picking = false; onManage() },
            onDismiss = { picking = false },
            onPick = {
                picking = false
                vm.choose(it)
            },
        )
    }
}

/** Searches only the source being browsed; the Search tab asks all of them. As tall as the source selector. */
@Composable
private fun SearchSourceButton(source: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = Palette.surface2,
        contentColor = Palette.muted,
        modifier = modifier.size(if (LocalTv.current) 58.dp else 54.dp).tvFocusIndicator(MaterialTheme.shapes.medium),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Search, "Search $source") }
    }
}

private const val FEED_FAILED = "Couldn't load this source's home page"

@Composable
private fun NothingToBrowse(vm: HomeViewModel, onManage: () -> Unit) {
    val status by vm.status.collectAsState()
    val plugins by vm.plugins.collectAsState()
    val source by vm.pluginSource.collectAsState()
    val error by vm.checkError.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val why = homeEmptyState(status, plugins, source)
    val failed = error
    if (failed != null) {
        LoadError("Couldn't check your plugins", failed, { vm.load() }, busy = refreshing)
    } else if (why == HomeEmpty.Loading) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 40.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Text(why.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            val progress = status?.takeIf { it.building }?.let { "${it.loaded} of ${it.plugins} ready. " }.orEmpty()
            Text(progress + why.text, style = MaterialTheme.typography.bodyMedium, color = Palette.muted, textAlign = TextAlign.Center)
        }
    } else EmptyState(Icons.Rounded.Extension, why.title, why.text, actionLabel = "Open plugins", onAction = onManage)
}

/** Focus-driven scrolling on TV must never enter the touch refresh gesture handler. */
@Composable
internal fun HomeRefreshContainer(
    isRefreshing: Boolean, onRefresh: () -> Unit, indicatorTop: Dp = LocalBarSpace.current.top, content: @Composable () -> Unit,
) {
    if (LocalTv.current) {
        Box(Modifier.fillMaxSize()) { content() }
    } else {
        val state = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isRefreshing, onRefresh = onRefresh, state = state, modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(state, isRefreshing, Modifier.align(Alignment.TopCenter).padding(top = indicatorTop))
            },
        ) {
            content()
        }
    }
}

/** Where a "Try again" that has worked was, so the remote stays there once what it asked for appears. */
internal fun Modifier.arrivingFocus(active: Boolean, onArrived: () -> Unit): Modifier = composed {
    if (!active || !LocalTv.current) return@composed this
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) {
        withFrameNanos { }
        requester.requestFocus()
        onArrived()
    }
    focusRequester(requester)
}

/** How many titles a shelf on TV loads before it leaves the rest to its "See all" card. */
private const val TvShelfTitles = 30

@Composable
private fun HomeSectionRows(vm: HomeViewModel, section: HomeSection, onTitle: (String, String) -> Unit, onMore: (String) -> Unit) {
    val provider by vm.provider.collectAsState()
    LaunchedEffect(section.index, provider) { vm.showSection(section.index) }
    val pager = vm.pages[section.index]
    var retried by remember(provider) { mutableStateOf(false) }
    when {
        pager == null || (pager.pages.isEmpty() && pager.error == null) -> ShelfPlaceholder(section.name, section.horizontal)
        pager.pages.isEmpty() -> Column(Modifier.padding(start = Gutter, end = Gutter, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(section.name)
            LoadError("Couldn't load this row", pager.error, { retried = true; vm.loadSection(section.index) }, block = false, busy = pager.loading)
        }
        else -> pager.rows.filter { it.items.isNotEmpty() }.forEachIndexed { at, row ->
            key(provider, section.index, row.name) {
                val tv = LocalTv.current
                val list = rememberLazyListState()
                val nearEnd by remember { derivedStateOf {
                    val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                    last != null && last >= list.layoutInfo.totalItemsCount - 4
                } }
                // With a remote the way to the rest is the card at the end, which an endless shelf would never reach.
                val full = tv && row.items.size >= TvShelfTitles
                LaunchedEffect(nearEnd, pager.pages.size, full) {
                    if (nearEnd && !full && pager.error == null) vm.loadSection(section.index, more = true)
                }
                // The first title a retry at the end of the shelf brings, if it has been asked for.
                var arriveAt by remember { mutableStateOf<Int?>(null) }
                val width = if (row.horizontal) LocalCatalogLayout.current.landscapeWidth else LocalCatalogLayout.current.posterWidth
                val aspect = if (row.horizontal) 16f / 9f else LocalCatalogLayout.current.posterAspect
                Column {
                    ShelfHeading {
                        Text(row.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                        // A remote passes over it here; on TV it is the last card of the shelf instead.
                        if (!tv) {
                            Spacer(Modifier.width(8.dp))
                            // Drawn 32 across; Compose takes presses up to 48 around it.
                            Box(
                                Modifier.size(32.dp).clip(CircleShape).background(Palette.surface2)
                                    .clickable(role = Role.Button) { onMore(row.name) }
                                    .semantics { contentDescription = "See all ${row.name}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Palette.muted, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    Shelf(state = list) {
                        itemsIndexed(row.items, key = { _, it -> it.provider + it.url }) { index, item ->
                            Poster(
                                item.name, item.poster,
                                modifier = Modifier.arrivingFocus(index == arriveAt || (retried && at == 0 && index == 0)) { arriveAt = null; retried = false }
                                    .tvRemembersFocus("${section.index}:${row.name}:${item.provider}:${item.url}"),
                                headers = item.posterHeaders,
                                width = width,
                                aspect = aspect,
                                subtitle = item.year?.toString(),
                                reserveTextSpace = true,
                                badge = item.quality,
                                savedIn = savedList(item.provider, item.url),
                                onClick = { onTitle(item.provider, item.url) },
                            )
                        }
                        if (pager.loading && pager.error == null) item(key = "loading") { Loading(Modifier.width(96.dp)) }
                        pager.error?.let { message ->
                            item(key = "retry") {
                                LoadError(
                                    "Couldn't load more", message,
                                    { arriveAt = row.items.size; vm.loadSection(section.index, more = true) },
                                    Modifier.width(240.dp).padding(CardInset), block = false, busy = pager.loading,
                                )
                            }
                        }
                        if (tv) item(key = "see-all") {
                            SeeAllCard(row.name, width, aspect, Modifier.tvRemembersFocus("all:${section.index}:${row.name}")) { onMore(row.name) }
                        }
                    }
                }
            }
        }
    }
}

/** The end of a shelf on TV: the same size as the titles before it. */
@Composable
private fun SeeAllCard(row: String, width: Dp, aspect: Float, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.width(width).clip(MaterialTheme.shapes.medium).tvFocusIndicator(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "See all $row" }
            .padding(CardInset),
    ) {
        Column(
            Modifier.fillMaxWidth().aspectRatio(aspect).clip(MaterialTheme.shapes.medium).background(Palette.surface2),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Palette.muted)
            Text("See all", style = MaterialTheme.typography.titleSmall)
        }
        // The two title lines the posters reserve, so the focus ring is the same height.
        Text("", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, minLines = 2)
    }
}
