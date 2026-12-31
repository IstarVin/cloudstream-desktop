package com.istarvin.cloudstream.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import desktop.api.Details
import desktop.api.SearchItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/*
 * The featured titles at the top of Home. Until it calls [HomeHero.open] nothing here asks for anything.
 */

/** A page of the hero: the shelf's title, what its source says about it, and which of its pictures loaded, of what [aspect]. */
internal data class HeroTitle(val item: SearchItem, val details: Details, val picture: String, val aspect: Float) {
    /** An upright poster stands in for a backdrop; a landscape one is as good as one. */
    val posterOnly get() = picture != details.background && !isLandscape(aspect)
}

/** What the device remembers about the hero. */
internal interface HeroMemory {
    /** The source Home opens with, if one was chosen. */
    suspend fun source(): String?
    /** The sources whose titles had no picture, which get no placeholder. */
    suspend fun bare(): Set<String>
    suspend fun setBare(source: String, bare: Boolean)
}

/**
 * The hero's pages, and whether it or its placeholder takes the top of the page. Nothing may be put in there once the
 * page stands without it, so what is ready too late waits until Home is opened again.
 */
@Stable
internal class HomeHero(
    private val scope: CoroutineScope,
    private val memory: HeroMemory,
    private val details: suspend (SearchItem) -> Details,
    /** Looks at one of a title's pictures and says its width by its height; null when it can't be shown. */
    private val look: suspend (Details, String) -> Float?,
    /** Loads a page's picture as the page draws it, and lets go of the other pages' but that of the one with this URL. */
    private val ready: suspend (HeroTitle, String?) -> Boolean,
    private val patience: Long = HeroPatience,
    private val lead: Long = HeroLead,
) {
    var titles by mutableStateOf(emptyList<HeroTitle>())
        private set
    /** The placeholder stands where the hero will. */
    var waiting by mutableStateOf(false)
        private set
    /** The open page's title. Pages join before it, so it isn't known by its place. */
    var url by mutableStateOf<String?>(null)
        private set
    /** The viewer has turned a page, so they no longer turn by themselves. */
    var byHand by mutableStateOf(false)
        private set
    /** The pages went around [HeroRounds] times with nobody doing anything, see [stir]. */
    var unattended by mutableStateOf(false)
        private set
    private var turned = 0

    /** The open page. */
    val page get() = titles.firstOrNull { it.item.url == url } ?: titles.firstOrNull()

    val shown get() = waiting || titles.isNotEmpty()
    /** What the device remembers is still being read, so it isn't known yet which way the page starts. */
    var deciding by mutableStateOf(true)
        private set

    private var on = false
    private var source: String? = null
    private var items: (suspend () -> List<SearchItem>?)? = null
    /** The first shelf didn't come, so a retry of it is the hero's too. */
    private var failed = false
    /** The screen is only being made again. */
    private var remade = false
    /** The source it has been settled for whether there is a placeholder. */
    private var settled: String? = null
    private var none = false
    private var held = emptyList<HeroTitle>()
    private var bare: Set<String>? = null
    private var job: Job? = null
    private var timer: Job? = null
    /** Loads the picture of the page the viewer is likely to see next. */
    private var ahead: Job? = null
    private var aheadOf: Pair<String?, String>? = null

    /** The screen is going only to be made again, as after turning the device: the next [open] is no new opening. */
    fun remake() {
        remade = true
    }

    /** Home has come on screen. */
    fun open() {
        if (remade) {
            remade = false
            return
        }
        byHand = false
        if (!shown && held.isNotEmpty()) {
            titles = held
            held = emptyList()
            url = titles.first().item.url
            loadAhead()
        }
        if (on) return
        on = true
        val chosen = source
        if (chosen != null) load(chosen) else if (!none) {
            // The sources aren't known yet: hold the place from the start, unless the one to come has nothing to show.
            job = scope.launch {
                val without = bare()
                val saved = memory.source()
                if (if (saved != null) saved !in without else without.isEmpty()) wait(true)
                deciding = false
            }
        }
    }

    /**
     * Home shows [source] now, [picked] by the viewer or not, or is fetching it again. [items] waits for its first shelf
     * and gives the titles to pick from, or null if it failed. [anew] is the viewer asking to refresh: what is shown
     * makes way for the placeholder, and a page without a hero gets another try at one.
     */
    fun choose(source: String, picked: Boolean = false, anew: Boolean = false, items: suspend () -> List<SearchItem>?) {
        // A placeholder goes only where the page has room for one, or is drawn anew by the viewer's own choice.
        val room = anew || shown || picked && source != this.source
        if (anew) settled = null
        if (anew || this.source != null && this.source != source) wait(false)
        this.source = source
        this.items = items
        none = false
        if (on) load(source, room)
    }

    /** The first shelf has been asked for again, and has come. */
    fun retry() {
        val chosen = source ?: return
        if (on && failed) load(chosen)
    }

    /** There is no source to show. */
    fun none() {
        job?.cancel()
        source = null
        items = null
        failed = false
        settled = null
        none = true
        clear()
        wait(false)
        deciding = false
    }

    /** To the next page (1) or the one before (-1), by the viewer. */
    fun turn(by: Int) {
        if (by != 0 && titles.size > 1) heroStep(titles.map { it.item.url }, url, by)?.let { pick(it, by) }
    }

    /** To the page of [url], by the viewer, who is going forward (1) or back (-1). */
    fun pick(url: String, by: Int = 1) {
        if (url == this.url) return
        this.url = url
        byHand = true
        // Before the first page there is only the last one, and a remote doesn't go there: it leaves the hero.
        loadAhead(if (url == titles.firstOrNull()?.item?.url) 1 else by)
    }

    /** Somebody is there: a key was pressed, or Home came back on screen. */
    fun stir() {
        turned = 0
        unattended = false
    }

    /** To the next page by itself, once its picture is there. */
    suspend fun advance() {
        val from = url
        val title = next(1) ?: return
        if (ready(title, from) && !byHand && url == from) {
            url = title.item.url
            if (++turned >= HeroRounds * titles.size) unattended = true
            loadAhead()
        }
    }

    private fun next(by: Int): HeroTitle? {
        val url = heroStep(titles.map { it.item.url }, url, by)
        return titles.firstOrNull { it.item.url == url }
    }

    /** Has the picture of the page [by] from the open one ready, for a turn by hand; the others wait until they are next. */
    private fun loadAhead(by: Int = 1) {
        val from = url
        val title = next(by)?.takeIf { it.item.url != from } ?: return
        if (aheadOf == from to title.item.url) return
        aheadOf = from to title.item.url
        ahead?.cancel()
        ahead = scope.launch { ready(title, from) }
    }

    private fun load(source: String, room: Boolean = false) {
        val items = items ?: return
        // Fetching it again unasked keeps what is shown until there is something new.
        val again = source == settled
        // Nothing has been drawn yet while deciding.
        val place = room || deciding
        failed = false
        job?.cancel()
        held = emptyList()
        if (!again) clear()
        job = scope.launch {
            val without = bare()
            if (!again) {
                settled = source
                if (source in without) wait(false) else if (place) wait(true)
            }
            deciding = false
            val candidates = items()
            if (candidates != null) fetch(source, candidates) else {
                // What is shown stays; only the placeholder goes.
                failed = true
                wait(false)
            }
        }
    }

    private suspend fun fetch(source: String, candidates: List<SearchItem>) {
        val urls = candidates.map { it.url }
        val before = titles.associateBy { it.item.url }
        val found = mutableMapOf<String, HeroTitle?>()
        var withoutPicture = 0
        val few = Semaphore(HeroFetches)
        coroutineScope {
            val all = this
            var ready = emptyList<HeroTitle>()
            var moment: Job? = null
            candidates.forEach { item ->
                launch {
                    few.withPermit {
                        // Stopping the lot frees a place before the one waiting for it has heard.
                        all.ensureActive()
                        // A title that fails is left out: nothing is said and nothing is asked again.
                        found[item.url] = try {
                            val d = details(item)
                            val pictures = heroPictures(d)
                            if (pictures.isEmpty()) withoutPicture++ else note(source, bare = false)
                            pictures.firstNotNullOfOrNull { path -> look(d, path)?.let { HeroTitle(item, d, path, it) } }
                                // The one that leads is drawn as soon as it is there.
                                ?.also { if (item == candidates.first()) ready(it, url) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        val pages = heroOrder(urls, found, before) ?: return@withPermit
                        ready = pages
                        // The row's first title leads: one ready before those ahead of it gives them a moment to load.
                        val early = waiting && titles.isEmpty() && pages.isNotEmpty() &&
                            urls.takeWhile { it != pages.first().item.url }.any { it !in found }
                        if (!early) {
                            moment?.cancel()
                            publish(pages)
                        } else if (moment == null) {
                            // Something came in time: the placeholder's patience starts over, so it can't end first.
                            wait(false)
                            wait(true)
                            moment = all.launch {
                                delay(lead)
                                publish(ready)
                            }
                        }
                    }
                }
            }
        }
        if (candidates.isEmpty()) publish(emptyList())
        else if (withoutPicture == candidates.size) note(source, bare = true)
    }

    private fun publish(list: List<HeroTitle>) {
        if (!shown) {
            held = list
            return
        }
        titles = list
        if (list.none { it.item.url == url }) url = list.firstOrNull()?.item?.url
        wait(false)
        loadAhead()
    }

    private fun clear() {
        titles = emptyList()
        held = emptyList()
        url = null
        byHand = false
        ahead?.cancel()
        aheadOf = null
    }

    private fun wait(on: Boolean) {
        if (on && waiting) return
        timer?.cancel()
        waiting = on
        if (on) timer = scope.launch {
            delay(patience)
            waiting = false
        }
    }

    private suspend fun bare(): Set<String> = bare ?: memory.bare().also { bare = it }

    private suspend fun note(source: String, bare: Boolean) {
        val without = bare()
        if ((source in without) == bare) return
        this.bare = if (bare) without + source else without - source
        memory.setBare(source, bare)
    }
}

/**
 * The pages' pictures. At the size of the screen each takes about 8 MB, a good part of what a TV keeps in memory for all
 * pictures, so only the open page's and the next one's are kept there; the others come from the disk when it is their turn.
 */
internal class HeroPictures(private val context: Context) {
    private val loader get() = SingletonImageLoader.get(context)
    /** What is in memory, by the page's title. */
    private val kept = mutableMapOf<String, MemoryCache.Key>()

    /** The width by the height of the title's picture at [path], or null; see [HomeHero]. */
    suspend fun look(d: Details, path: String): Float? = loadSmall(context, path, d.posterHeaders)?.aspect

    /** Loads the title's picture and lets go of all others but the one of the page [beside] it; false when it can't be shown. */
    suspend fun ready(title: HeroTitle, beside: String?): Boolean {
        val picture = pictureRequest(context, title.picture, title.details.posterHeaders) ?: return false
        val screen = context.resources.displayMetrics
        // Should the pane be narrower than the window after all, the page loads what it needs itself.
        val wide = context.resources.configuration.screenWidthDp >= 720
        val request = if (wide && title.posterOnly) picture.outOfFocus() else picture.newBuilder()
            .size(screen.widthPixels, (screen.heightPixels * 0.82f).toInt()).scale(Scale.FILL).precision(Precision.INEXACT).build()
        val loaded = loader.execute(request) as? SuccessResult ?: return false
        loaded.memoryCacheKey?.let { kept[title.item.url] = it }
        val gone = kept.keys - setOfNotNull(title.item.url, beside)
        gone.mapNotNull(kept::remove).filter { it !in kept.values }.forEach { loader.memoryCache?.remove(it) }
        return true
    }
}

private val PlaceholderShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
private val DotsHeight = 40.dp
/** Between the hero and the source row under it. */
internal val HeroRowGap = 12.dp
private const val PageFade = 600

/**
 * The hero or its placeholder, from the very top of the window, with the [actions] at its top end. [scrolled] is how far
 * the page has moved under the window; [inView] is false once less than half of the hero is left. In a wide pane the
 * [source] pill stands at the end of its foot, given how it looks there. A TV has it among the [actions]: they are level
 * with each other for the remote, which goes from there down to the hero as a whole ([heroFocus]).
 */
@Composable
internal fun HomeHeroBlock(
    hero: HomeHero,
    scrolled: () -> Int,
    inView: Boolean,
    onTitle: (String, String) -> Unit,
    source: @Composable (surface: Modifier) -> Unit,
    /** The page's glow, which goes on under the source pill's glass. */
    glow: Backdrop? = null,
    heroFocus: FocusRequester = remember { FocusRequester() },
    actions: @Composable RowScope.() -> Unit,
) {
    val tv = LocalTv.current
    val actionsFocus = remember { FocusRequester() }
    val window = windowHeight()
    val statusBar = LocalStatusBar.current
    val density = LocalDensity.current
    val type = MaterialTheme.typography
    // The bar as it stands with names: the hero doesn't change its height as the bar does.
    val navigation = with(density) { WindowInsets.systemBars.getBottom(this).toDp() } + BarGap + BarHeight
    // The source pill grows with the font: its line and the padding.
    val sourceRow = HeroRowGap + maxOf(PillHeight, with(density) { type.titleMedium.lineHeight.toDp() } + 16.dp)
    val pillOnIt = !tv && LocalCatalogLayout.current.width >= PillOnHeroWidth
    val behind = if (pillOnIt) rememberBackdrop(glow) else null
    BoxWithConstraints(Modifier.underRail().fillMaxWidth()) {
        val width = maxWidth
        val height = if (tv) tvHeroHeight(window) else heroHeight(width, window, navigation, sourceRow)
        // Square corners: rounded ones let the picture's edge show as a bright curve over the melt.
        // At least that tall: very large text makes it taller rather than running under the buttons.
        Box(Modifier.fillMaxWidth().heightIn(min = height).clipToBounds()) {
            Box(Modifier.backdropSource(behind)) {
                if (hero.titles.isEmpty()) BackdropPlaceholder(
                    width, height, Modifier.clip(PlaceholderShape).clearAndSetSemantics { contentDescription = "Loading featured titles" },
                )
                else HeroPages(hero, width, height, scrolled, inView, onTitle, heroFocus, actionsFocus)
            }
            // The page's heading, for a screen reader alone.
            Box(Modifier.size(1.dp).semantics { heading(); contentDescription = "Home" })
            if (tv) Row(
                Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = Gutter)
                    // The hero is around them, so the remote's own search wouldn't find it below.
                    .focusProperties { down = heroFocus }.focusRequester(actionsFocus),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions,
            )
            else Row(Modifier.align(Alignment.TopEnd).offset(y = statusBar - 4.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
            if (pillOnIt) Box(Modifier.align(Alignment.BottomEnd).padding(end = Gutter, bottom = 16.dp)) { source(Modifier.pillGlass(behind)) }
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun HeroPages(
    hero: HomeHero,
    width: Dp,
    height: Dp,
    scrolled: () -> Int,
    inView: Boolean,
    onTitle: (String, String) -> Unit,
    focus: FocusRequester,
    above: FocusRequester,
) {
    val tv = LocalTv.current
    val titles = hero.titles
    val page = hero.page ?: return
    // Where the rail leads back to, but only while it is on the page: a hero scrolled away can't take the focus, and the
    // remote would stay on the rail.
    val memory = LocalFocusMemory.current
    if (tv && memory != null) DisposableEffect(memory, focus) {
        memory.start = focus
        onDispose { if (memory.start === focus) memory.start = null }
    }
    val wide = LocalCatalogLayout.current.expanded
    val reduced = rememberReducedMotion()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val explored = rememberTouchExploration()
    // A sheet or a dialog over the page takes the window's focus.
    val focusedWindow = LocalWindowInfo.current.isWindowFocused
    val turning = titles.size > 1 && !hero.byHand && inView && !hovered && !focused && !reduced && !explored && focusedWindow && !(tv && hero.unattended)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(hero, hero.url, turning, lifecycle) {
        if (turning) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(HeroPause)
                hero.advance()
            }
        }
    }
    val transition = updateTransition(page, label = "hero page")
    Box(
        Modifier.fillMaxWidth().heightIn(min = height)
            .hoverable(hover)
            .onFocusChanged { focused = it.hasFocus }
            // Sideways only, so the page still scrolls and pulls to refresh; a drag taken here is no press.
            .pointerInput(hero, rtl) {
                var moved = 0f
                detectHorizontalDragGestures(
                    onDragStart = { moved = 0f },
                    onDragEnd = { hero.turn(heroSwipe(moved, 40.dp.toPx(), rtl)) },
                ) { _, by -> moved += by }
            }
            .semantics {
                isTraversalGroup = true
                contentDescription = "Featured"
            },
    ) {
        Box(Modifier.matchParentSize().meltAway(Melt, meltHeight(height))) {
            // Slower than the page.
            Box(Modifier.matchParentSize().background(Palette.surface2).graphicsLayer { if (!reduced) translationY = scrolled() * 0.3f }) {
                transition.Crossfade(Modifier.matchParentSize(), tween(PageFade), contentKey = { it.item.url }) {
                    // As on the title page: a pane too wide for a poster has it out of focus, and sharp beside the words.
                    val soft = wide && it.posterOnly
                    val picture = imageRequest(it.picture, it.details.posterHeaders)
                    AsyncImage(
                        // What stays in memory is for [HeroPictures] to say.
                        if (soft) picture?.outOfFocus() else picture?.newBuilder()?.memoryCachePolicy(CachePolicy.READ_ONLY)?.build(), null,
                        Modifier.fillMaxSize().then(if (soft) Modifier.background(Palette.bg) else Modifier),
                        contentScale = ContentScale.Crop, alpha = if (soft) SoftAlpha else 1f,
                        // A wide one shows about half of the picture's height, and the faces are in the upper one.
                        alignment = BiasAlignment(0f, if (width >= PillOnHeroWidth) -1f else -0.6f),
                    )
                }
            }
            // The poster out of focus is dim enough.
            val shade by animateFloatAsState(if (page.posterOnly) 0f else 1f, tween(PageFade), label = "hero shade")
            if (wide) Box(Modifier.matchParentSize().graphicsLayer { alpha = shade }.sideShade())
            Box(Modifier.matchParentSize().topShade())
        }
        val dots = titles.size > 1
        // Every page's words lie on each other: the hero is as tall as the most needs, and logos load ahead.
        titles.forEach { title ->
            key(title.item.url) {
                val alpha by animateFloatAsState(if (title.item.url == page.item.url) 1f else 0f, tween(PageFade), label = "hero words")
                HeroWords(
                    title, width, bottom = (if (dots) DotsHeight else 16.dp) + if (tv) OpenHeight + 8.dp else 0.dp,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(min = height).alpha(alpha)
                        .semantics { hideFromAccessibility() },
                )
            }
        }
        val start = LocalRailSpace.current + Gutter
        // Where the remote is shown to be: a ring around the whole picture would be cut off by the screen's edges.
        if (tv) OpenPill(focused, Modifier.align(Alignment.BottomStart).padding(start = start, bottom = if (dots) DotsHeight else 16.dp))
        // The link is the whole hero, over the words, which are only its looks: a screen reader drops what is covered. A
        // TV's is as tall, which keeps the page at its top, but only as wide as the words, so that down leads to the first card.
        Box(
            (if (tv) Modifier.align(Alignment.BottomStart).padding(start = LocalRailSpace.current).size(320.dp, height) else Modifier.matchParentSize())
                .then(if (!tv) Modifier else Modifier.focusProperties { up = above }.tvRemembersFocus("hero").focusRequester(focus)
                    .onPreviewKeyEvent { heroKey(it, hero, rtl) })
                .clickable(remember { MutableInteractionSource() }, if (tv) null else LocalIndication.current, role = Role.Button) {
                    onTitle(page.item.provider, page.item.url)
                }
                .semantics { contentDescription = page.details.name },
        )
        if (dots) Row(
            // Each dot's target keeps 4 to either side, which makes the 8 between them.
            Modifier.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter).padding(start = (if (wide) start else Gutter) - 4.dp, end = Gutter - 4.dp),
        ) {
            titles.forEach { title ->
                key(title.item.url) {
                    val open = title.item.url == page.item.url
                    val dot by animateDpAsState(if (open) 32.dp else 8.dp, tween(250), label = "hero dot")
                    Box(
                        // A remote turns the pages with left and right, so there the dots only tell.
                        Modifier.size(dot + 8.dp, DotsHeight).then(
                            if (tv) Modifier.clearAndSetSemantics { } else Modifier.clickable(role = Role.Button) { hero.pick(title.item.url) }
                                .semantics {
                                    contentDescription = "Show ${title.details.name}"
                                    selected = open
                                },
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(dot, 8.dp).background(if (open) Color.White else Color.White.copy(alpha = 0.35f), CircleShape))
                    }
                }
            }
        }
    }
}

/** How tall the button on a TV's hero is. */
private val OpenHeight = 48.dp

/** What OK does on a TV's hero. It is only drawn: the hero itself is what the remote is on. */
@Composable
private fun OpenPill(focused: Boolean, modifier: Modifier) {
    val ring = if (focused) Modifier.border(3.dp, Palette.accent, CircleShape).border(6.dp, Palette.bg, CircleShape) else Modifier
    Box(
        modifier.height(OpenHeight).clip(CircleShape).background(if (focused) Palette.accent else PillFill).then(ring).padding(horizontal = 24.dp)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) { Text("View title", style = MaterialTheme.typography.titleSmall, color = if (focused) Palette.accentInk else Palette.text) }
}

/** Left and right turn a TV's pages; left of the first one is the rail, as from anywhere else. */
private fun heroKey(event: KeyEvent, hero: HomeHero, rtl: Boolean): Boolean {
    val by = heroTurn(event.key, first = hero.titles.firstOrNull()?.item?.url == hero.url, rtl)
    if (by == 0 || hero.titles.size < 2) return false
    if (event.type == KeyEventType.KeyDown) hero.turn(by)
    return true
}

/** The logo or the name, and a line about the title, at the foot of a page. */
@Composable
private fun HeroWords(title: HeroTitle, width: Dp, bottom: Dp, modifier: Modifier) {
    val d = title.details
    val layout = LocalCatalogLayout.current
    val wide = layout.expanded
    val art = remember(d.url, d.logo) { TitleArt() }
    val align = if (wide) Alignment.BottomStart else Alignment.BottomCenter
    Box(modifier, contentAlignment = Alignment.BottomCenter) {
        val sharp = wide && title.posterOnly && !layout.short
        val tv = LocalTv.current
        val poster = if (tv) 120.dp else heroPosterWidth(width)
        val narrow = poster < 160.dp
        Row(
            // Clear of the buttons, and of the source pill.
            Modifier.fillMaxWidth()
                .padding(start = LocalRailSpace.current + Gutter, end = Gutter + if (!tv && width >= PillOnHeroWidth) pillRoom(width) else 0.dp)
                .padding(top = LocalStatusBar.current + if (tv) 80.dp else 56.dp, bottom = bottom),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(if (narrow) 16.dp else 24.dp),
        ) {
            // A low window has no room for it.
            if (sharp) AsyncImage(
                imageRequest(title.picture, d.posterHeaders), null,
                Modifier.width(poster).aspectRatio(0.675f).clip(MaterialTheme.shapes.medium).background(Palette.surface2),
                contentScale = ContentScale.Crop,
            )
            Column(
                Modifier.weight(1f),
                horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The size is the logo's alone, which keeps its room while loading; the name takes what it needs.
                Box(contentAlignment = align) {
                    LogoOrName(d, art, Modifier.size(if (tv) TvLogo else logoSize(width, wide, layout.short)), align) {
                        TitleName(d.name, maxLines = if (layout.short) 2 else 3, small = sharp && narrow)
                    }
                }
                Text(
                    heroMeta(d).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Palette.onImage.copy(alpha = 0.8f),
                    textAlign = if (wide) TextAlign.Start else TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** True while TalkBack or the like reads what is touched. */
@Composable
private fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        on = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
