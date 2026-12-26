package com.istarvin.cloudstream.ui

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
import androidx.compose.ui.draw.drawBehind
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
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.istarvin.cloudstream.app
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
 * The featured titles at the top of a phone's or tablet's Home. A TV has none: it never calls [HomeHero.open], and
 * without that nothing here asks for anything.
 */

/** A page of the hero: the shelf's title, what its source says about it, and which of its pictures loaded. */
internal data class HeroTitle(val item: SearchItem, val details: Details, val picture: String) {
    /** The poster stands in for a backdrop. */
    val posterOnly get() = picture != details.background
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
    /** Loads one of a title's pictures; false when it can't be shown. */
    private val picture: suspend (Details, String) -> Boolean,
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
     * and gives the titles to pick from, or null if it failed.
     */
    fun choose(source: String, picked: Boolean = false, items: suspend () -> List<SearchItem>?) {
        // A placeholder goes only where the page has room for one, or is drawn anew by the viewer's own choice.
        val room = shown || picked && source != this.source
        if (this.source != null && this.source != source) wait(false)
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
        if (by != 0 && titles.size > 1) heroStep(titles.map { it.item.url }, url, by)?.let(::pick)
    }

    fun pick(url: String) {
        if (url == this.url) return
        this.url = url
        byHand = true
    }

    /** To the next page by itself, once its picture is there. */
    suspend fun advance() {
        val from = url
        val next = heroStep(titles.map { it.item.url }, from, 1) ?: return
        val title = titles.firstOrNull { it.item.url == next } ?: return
        if (picture(title.details, title.picture) && !byHand && url == from) url = next
    }

    private fun load(source: String, room: Boolean = false) {
        val items = items ?: return
        // A refresh keeps what is shown until there is something new.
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
                            pictures.firstOrNull { picture(d, it) }?.let { HeroTitle(item, d, it) }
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
    }

    private fun clear() {
        titles = emptyList()
        held = emptyList()
        url = null
        byHand = false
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

/** Loads a title's picture ahead of its page, at about the size the hero draws it. */
internal suspend fun loadHeroPicture(context: Context, d: Details, path: String): Boolean {
    val url = runCatching { context.app.api.resolve(path) }.getOrNull() ?: return false
    val screen = context.resources.displayMetrics
    val request = ImageRequest.Builder(context).data(url)
        .size(screen.widthPixels, (screen.heightPixels * 0.82f).toInt()).scale(Scale.FILL).precision(Precision.INEXACT)
        .apply {
            val headers = d.posterHeaders
            if (!headers.isNullOrEmpty()) httpHeaders(NetworkHeaders.Builder().apply { headers.forEach { (k, v) -> set(k, v) } }.build())
        }.build()
    return SingletonImageLoader.get(context).execute(request) is SuccessResult
}

private val PlaceholderShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
private val DotsHeight = 40.dp
/** Between the hero and the source row under it. */
internal val HeroRowGap = 12.dp
private const val PageFade = 600
/** How long a logo may take before the name stands in for it. */
private const val LogoPatience = 500L

/**
 * The hero or its placeholder, from the very top of the window, with the [actions] at its top end. [scrolled] is how far
 * the page has moved under the window; [inView] is false once less than half of the hero is left. In a wide pane the
 * [source] pill stands at the end of its foot, given how it looks there.
 */
@Composable
internal fun HomeHeroBlock(
    hero: HomeHero,
    scrolled: () -> Int,
    inView: Boolean,
    onTitle: (String, String) -> Unit,
    source: @Composable (surface: Modifier) -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val window = windowHeight()
    val statusBar = LocalStatusBar.current
    val density = LocalDensity.current
    val type = MaterialTheme.typography
    // The bar as it stands with names: the hero doesn't change its height as the bar does.
    val navigation = with(density) { WindowInsets.systemBars.getBottom(this).toDp() } + BarGap + BarHeight
    // The source pill grows with the font: its line and the padding.
    val sourceRow = HeroRowGap + maxOf(PillHeight, with(density) { type.titleMedium.lineHeight.toDp() } + 16.dp)
    val pillOnIt = LocalCatalogLayout.current.width >= PillOnHeroWidth
    val behind = if (pillOnIt) rememberBackdrop() else null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth
        val height = heroHeight(width, window, navigation, sourceRow)
        // Square corners: rounded ones let the picture's edge show as a bright curve over the melt.
        // At least that tall: very large text makes it taller rather than running under the buttons.
        Box(Modifier.fillMaxWidth().heightIn(min = height).clipToBounds()) {
            Box(Modifier.backdropSource(behind)) {
                if (hero.titles.isEmpty()) BackdropPlaceholder(
                    width, height, Modifier.clip(PlaceholderShape).clearAndSetSemantics { contentDescription = "Loading featured titles" },
                )
                else HeroPages(hero, width, height, scrolled, inView, onTitle)
            }
            // The page's heading, for a screen reader alone.
            Box(Modifier.size(1.dp).semantics { heading(); contentDescription = "Home" })
            Row(Modifier.align(Alignment.TopEnd).offset(y = statusBar - 4.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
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
) {
    val titles = hero.titles
    val page = titles.firstOrNull { it.item.url == hero.url } ?: titles.first()
    val wide = LocalCatalogLayout.current.expanded
    val reduced = rememberReducedMotion()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val explored = rememberTouchExploration()
    // A sheet or a dialog over the page takes the window's focus.
    val focusedWindow = LocalWindowInfo.current.isWindowFocused
    val turning = titles.size > 1 && !hero.byHand && inView && !hovered && !focused && !reduced && !explored && focusedWindow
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
        // Slower than the page.
        Box(Modifier.matchParentSize().background(Palette.surface2).graphicsLayer { if (!reduced) translationY = scrolled() * 0.3f }) {
            transition.Crossfade(Modifier.matchParentSize(), tween(PageFade), contentKey = { it.item.url }) {
                AsyncImage(
                    imageRequest(it.picture, it.details.posterHeaders), null,
                    // As on the title page: a pane too wide for a poster has it out of focus, and sharp beside the words.
                    Modifier.fillMaxSize().then(if (wide && it.posterOnly) Modifier.background(Palette.bg).outOfFocus() else Modifier),
                    contentScale = ContentScale.Crop,
                    // A wide one shows about half of the picture's height, and the faces are in the upper one.
                    alignment = BiasAlignment(0f, if (width >= PillOnHeroWidth) -1f else -0.6f),
                )
            }
        }
        // The poster out of focus is dim enough.
        val shade by animateFloatAsState(if (page.posterOnly) 0f else 1f, tween(PageFade), label = "hero shade")
        if (wide) Box(Modifier.matchParentSize().graphicsLayer { alpha = shade }.sideShade())
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(meltHeight(height)).drawBehind { drawScrim(Palette.bg, Melt) })
        Box(Modifier.matchParentSize().topShade())
        val dots = titles.size > 1
        // Every page's words lie on each other: the hero is as tall as the most needs, and logos load ahead.
        titles.forEach { title ->
            key(title.item.url) {
                val alpha by animateFloatAsState(if (title.item.url == page.item.url) 1f else 0f, tween(PageFade), label = "hero words")
                HeroWords(
                    title, width, bottom = if (dots) DotsHeight else 16.dp,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(min = height).alpha(alpha)
                        .semantics { hideFromAccessibility() },
                )
            }
        }
        // The link is the whole hero, over the words, which are only its looks: a screen reader drops what is covered.
        Box(
            Modifier.matchParentSize()
                .clickable(role = Role.Button) { onTitle(page.item.provider, page.item.url) }
                .semantics { contentDescription = page.details.name },
        )
        if (dots) Row(
            // Each dot's target keeps 4 to either side, which makes the 8 between them.
            Modifier.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter).padding(horizontal = Gutter - 4.dp),
        ) {
            titles.forEach { title ->
                key(title.item.url) {
                    val open = title.item.url == page.item.url
                    val dot by animateDpAsState(if (open) 32.dp else 8.dp, tween(250), label = "hero dot")
                    Box(
                        Modifier.size(dot + 8.dp, DotsHeight).clickable(role = Role.Button) { hero.pick(title.item.url) }
                            .semantics {
                                contentDescription = "Show ${title.details.name}"
                                selected = open
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(dot, 8.dp).background(if (open) Color.White else Color.White.copy(alpha = 0.35f), CircleShape))
                    }
                }
            }
        }
    }
}

/** The logo or the name, and a line about the title, at the foot of a page. */
@Composable
private fun HeroWords(title: HeroTitle, width: Dp, bottom: Dp, modifier: Modifier) {
    val d = title.details
    val layout = LocalCatalogLayout.current
    val wide = layout.expanded
    val art = remember(d.url, d.logo) { TitleArt() }
    val align = if (wide) Alignment.BottomStart else Alignment.BottomCenter
    // A logo mostly follows at once: the name would only flash before it.
    var late by remember(art) { mutableStateOf(d.logo.isNullOrBlank()) }
    LaunchedEffect(art) {
        delay(LogoPatience)
        late = true
    }
    Box(modifier, contentAlignment = Alignment.BottomCenter) {
        val sharp = wide && title.posterOnly && !layout.short
        val poster = heroPosterWidth(width)
        val narrow = poster < 160.dp
        Row(
            // Clear of the buttons, and of the source pill.
            Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter + if (width >= PillOnHeroWidth) pillRoom(width) else 0.dp).padding(top = LocalStatusBar.current + 56.dp, bottom = bottom),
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
                    LogoOrName(d, art, Modifier.size(logoSize(width, wide, layout.short)), align) {
                        if (late || art.logoFailed) TitleName(d.name, maxLines = if (layout.short) 2 else 3, small = sharp && narrow)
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
