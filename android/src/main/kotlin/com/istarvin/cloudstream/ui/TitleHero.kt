package com.istarvin.cloudstream.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import coil3.Image
import coil3.compose.AsyncImage
import desktop.api.Details
import desktop.api.ProviderDto
import kotlinx.coroutines.delay
import kotlin.coroutines.coroutineContext

/*
 * The top of a title's page: the backdrop with the name on it, the facts under the actions, the header that takes over on
 * a phone once the name has scrolled away, and what stands there while the page loads.
 */

/** What of a title's pictures has loaded or failed, kept while its page is open: the backdrop is taken down when scrolled away. */
@Stable
internal class TitleArt {
    /** How many of the backdrop's pictures didn't load. */
    var failed by mutableIntStateOf(0)
    /** One of them did. */
    var loaded by mutableStateOf(false)
    /** It is a landscape one, so that a poster can be the backdrop. */
    var landscape by mutableStateOf(false)
    var logoLoaded by mutableStateOf(false)
    var logoFailed by mutableStateOf(false)
    /** The logo has taken too long, so the name stands in. */
    var logoLate by mutableStateOf(false)
    /** Where the logo or the name stands on the backdrop, in pixels from the top of the page at rest. */
    var title by mutableStateOf<Rect?>(null)
    /** The name as it is laid out there, for the header to draw it the same. */
    var nameLayout by mutableStateOf<TextLayoutResult?>(null)
    var logoAspect by mutableFloatStateOf(0f)
    /** How far the copy of the logo or name is on its way into the header, from 0 to 1. */
    val jump = Animatable(0f)

    /** The logo stands there, not the name. */
    fun showsLogo(d: Details) = !d.logo.isNullOrBlank() && logoLoaded && !logoFailed

    /** Enough is known of what stands there for a copy of it to leave for the header. */
    fun canFly(d: Details) = title != null && if (showsLogo(d)) logoAspect > 0f else nameLayout != null
}

/** A picture's width by its height. */
internal val Image.aspect get() = width.toFloat() / height

/** How much of the backdrop is taken away towards its foot, where the page begins: in small steps, so that neither its start nor its end shows. */
internal val Melt = listOf(0f to 0f, 0.16f to 0.04f, 0.32f to 0.14f, 0.5f to 0.34f, 0.68f to 0.62f, 0.84f to 0.84f, 1f to 1f)

internal fun meltHeight(backdrop: Dp) = min(320.dp, backdrop * 0.75f)

/** True while the system's animations are off. */
@Composable
internal fun rememberReducedMotion(): Boolean {
    var reduced by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val motion = coroutineContext[MotionDurationScale]
        snapshotFlow { motion?.scaleFactor == 0f }.collect { reduced = it }
    }
    return reduced
}

@Composable
internal fun windowHeight(): Dp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }

/** How long a logo may take before the name stands in for it. */
private const val LogoPatience = 500L

/**
 * The title's logo, or its [name] if there is none, it failed, or it is slow to come; never both. A logo mostly follows
 * at once, and the name would only flash before it.
 */
@Composable
internal fun LogoOrName(d: Details, art: TitleArt, modifier: Modifier, alignment: Alignment, name: @Composable () -> Unit) {
    val request = imageRequest(d.logo)
    LaunchedEffect(art) {
        delay(LogoPatience)
        art.logoLate = true
    }
    if (request != null && !art.logoFailed) AsyncImage(
        request, null, modifier.alpha(if (art.logoLoaded) 1f else 0f), contentScale = ContentScale.Fit, alignment = alignment,
        onSuccess = {
            art.logoAspect = it.result.image.aspect
            art.logoLoaded = true
        },
        onError = { art.logoFailed = true },
    )
    if (request == null || art.logoFailed || (!art.logoLoaded && art.logoLate)) name()
}

/** The room a logo, or the name in its place, gets on a backdrop so [width]. */
internal fun logoSize(width: Dp, wide: Boolean, short: Boolean) =
    DpSize(if (wide) min(width * 0.6f, 400.dp) else width * 0.6f, if (short) 56.dp else if (wide) 120.dp else 80.dp)

/** The same on a TV, whose hero is low for its width. */
internal val TvLogo = DpSize(320.dp, 96.dp)

/** A title's name on a backdrop, where there is no logo; [small] where it has little room. One that is cut short opens on a tap if [expandable]. */
@Composable
internal fun TitleName(name: String, maxLines: Int = 3, small: Boolean = false, expandable: Boolean = false, onLayout: (TextLayoutResult) -> Unit = {}) {
    var cut by remember(name) { mutableStateOf(false) }
    var open by remember(name) { mutableStateOf(false) }
    val layout = LocalCatalogLayout.current
    val large = MaterialTheme.typography.headlineLarge
    Text(
        name,
        // No ripple, as on the plot.
        if (expandable && (cut || open)) Modifier.clickable(interactionSource = null, indication = null) { open = !open } else Modifier,
        style = (if (small || layout.short || name.length > 30) large.copy(fontSize = 28.sp, lineHeight = 32.sp) else large)
            // Not tightened: Android then misplaces a centred last line that is cut short, and its "…" is lost.
            .copy(lineBreak = LineBreak.Heading, letterSpacing = 0.sp),
        color = Palette.onImage, textAlign = if (layout.expanded) TextAlign.Start else TextAlign.Center,
        maxLines = if (open) Int.MAX_VALUE else maxLines, overflow = TextOverflow.Ellipsis,
        onTextLayout = {
            if (!open) cut = it.hasVisualOverflow
            onLayout(it)
        },
    )
}

/** Under the words of a wide backdrop, from the side they start at. */
internal fun Modifier.sideShade(): Modifier = drawBehind {
    val rtl = layoutDirection == LayoutDirection.Rtl
    val from = if (rtl) size.width else 0f
    val to = if (rtl) size.width * 0.4f else size.width * 0.6f
    drawRect(Brush.horizontalGradient(listOf(Palette.bg.copy(alpha = 0.75f), Palette.bg.copy(alpha = 0f)), startX = from, endX = to))
}

/** For the status bar and the buttons over a backdrop. */
internal fun Modifier.topShade(): Modifier = drawBehind {
    val depth = 96.dp.toPx()
    drawRect(
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0f)), endY = depth),
        size = Size(size.width, depth),
    )
}

/**
 * The backdrop with the title and its genres at its foot. [scrolled] is how far the page has moved under the window. While
 * [away], the logo or name has jumped from here to the header, which draws it.
 */
@Composable
internal fun TitleHero(d: Details, art: TitleArt, away: () -> Boolean, scrolled: () -> Int) {
    val layout = LocalCatalogLayout.current
    val wide = layout.expanded
    val window = windowHeight()
    val reduced = rememberReducedMotion()
    val statusBar = LocalStatusBar.current
    val tv = LocalTv.current
    val background = imageRequest(d.background, d.posterHeaders)
    val poster = imageRequest(d.poster, d.posterHeaders)
    val at = art.failed
    val picture = listOfNotNull(background, poster).getOrNull(at)
    // A wide window is too wide for an upright poster: it fills the box out of focus, and stands beside the name in full.
    // A landscape one is as good as a backdrop, but its shape is only known once it has loaded.
    val posterStandsIn = wide && picture != null && (background == null || at > 0) && !art.landscape
    val placed = remember { object { var hero: LayoutCoordinates? = null } }
    BoxWithConstraints(Modifier.underRail().fillMaxWidth()) {
        val width = maxWidth
        val height = if (picture == null) BareBackdrop else backdropHeight(width, window, wide)
        // At least that tall: very large text makes it taller rather than being cut off.
        Box(Modifier.fillMaxWidth().heightIn(min = height).clipToBounds().onPlaced { placed.hero = it }) {
            if (picture == null) {
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Palette.surface2, Palette.bg))))
            } else {
                Box(Modifier.matchParentSize().meltAway(Melt, meltHeight(height))) {
                    // Half as fast as the page.
                    Box(Modifier.matchParentSize().graphicsLayer { if (!reduced) translationY = scrolled() * 0.5f }) {
                        key(at) {
                            AsyncImage(
                                if (posterStandsIn) picture.outOfFocus() else picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                                alpha = if (posterStandsIn) SoftAlpha else 1f,
                                alignment = BiasAlignment(0f, -0.6f),
                                onSuccess = {
                                    art.landscape = isLandscape(it.result.image.aspect)
                                    art.loaded = true
                                },
                                onError = { art.failed = at + 1 },
                            )
                        }
                    }
                    // Under the words on a real backdrop; the poster out of focus is dim enough.
                    if (wide && !posterStandsIn) Box(Modifier.matchParentSize().sideShade())
                    Box(Modifier.matchParentSize().topShade())
                }
            }
            Row(
                // Clear of the Back button.
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = LocalRailSpace.current + Gutter, end = Gutter)
                    .padding(top = statusBar + if (tv) 24.dp else 56.dp, bottom = 16.dp),
                verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // Not in a short window, where it would push Play off the screen.
                // Its place is held, but it isn't shown before its shape is known.
                if (posterStandsIn && !layout.short) AsyncImage(
                    poster, null,
                    Modifier.alpha(if (art.loaded) 1f else 0f).width(160.dp).aspectRatio(0.675f).clip(MaterialTheme.shapes.medium).background(Palette.surface2),
                    contentScale = ContentScale.Crop,
                )
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val logoShown = art.showsLogo(d)
                    val align = if (wide) Alignment.BottomStart else Alignment.BottomCenter
                    Box(
                        Modifier
                            .onGloballyPositioned { title ->
                                placed.hero?.let { art.title = Rect(it.localPositionOf(title, Offset.Zero), title.size.toSize()) }
                            }
                            // Only not drawn: it is still the heading, and still opens on a tap.
                            .drawWithContent { if (!away()) drawContent() }
                            // The page's one heading has the title's name, whether the logo or the words show it.
                            .clearAndSetSemantics {
                                heading()
                                if (logoShown) contentDescription = d.name else text = AnnotatedString(d.name)
                            },
                        contentAlignment = align,
                    ) {
                        LogoOrName(d, art, Modifier.size(if (tv) TvLogo else logoSize(width, wide, layout.short)), align) {
                            // A remote has nothing to press there, and screen readers get the whole name already.
                            TitleName(d.name, expandable = !tv) { art.nameLayout = it }
                        }
                    }
                    val genres = d.tags.filter { it.isNotBlank() }.take(3).joinToString(" · ") { typeLabel(it) }
                    if (genres.isNotEmpty()) Text(
                        genres, style = MaterialTheme.typography.bodyMedium, color = Palette.onImage.copy(alpha = 0.8f),
                        textAlign = if (wide) TextAlign.Start else TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** The page's ground, with its [glow], over its top once what stood there has scrolled away: behind the status bar, and a [bar] below it. */
@Composable
internal fun TopCover(shown: Boolean, glow: Backdrop?, modifier: Modifier = Modifier, bar: Dp = 0.dp, content: @Composable BoxScope.() -> Unit = {}) {
    val statusBar = LocalStatusBar.current
    AnimatedVisibility(
        shown, modifier,
        enter = slideInVertically(tween(150)) { -it } + fadeIn(tween(150)),
        exit = slideOutVertically(tween(100)) { -it } + fadeOut(tween(100)),
    ) {
        Box(
            Modifier.fillMaxWidth().pageGround(glow)
                // Nothing under it can be pressed through it.
                .pointerInput(Unit) { detectTapGestures { } }
                // It only repeats the page's heading.
                .clearAndSetSemantics { }
                .padding(top = statusBar).height(bar),
            contentAlignment = Alignment.Center, content = content,
        )
    }
}

/**
 * What covers the top of the page once the name has scrolled under it. With the navigation at the bottom that is a [bar]
 * with the name in it; in a wider window only the system's status bar needs covering. Where the logo or name [flies], it
 * jumps into the bar just before that would cover it, as far as the page is [scrolled], instead of the bar coming in
 * [shown] once it has gone.
 */
@Composable
internal fun TitleHeader(
    d: Details, art: TitleArt, shown: Boolean, bar: Boolean, flies: Boolean, scrolled: () -> Int, glow: Backdrop?, modifier: Modifier = Modifier,
) {
    val title = art.title
    if (flies && title != null) {
        TitleFlight(d, art, title, scrolled, glow, modifier)
        return
    }
    TopCover(shown, glow, modifier, bar = if (bar) HeaderBar else 0.dp) {
        if (bar) LogoOrName(d, art, Modifier.fillMaxWidth(0.5f).height(HeaderLogo), Alignment.Center) { HeaderName(d.name) }
    }
}

/** The header's height below the status bar, and the most of it that a logo or a name takes. */
private val HeaderBar = 56.dp
private val HeaderLogo = 28.dp
private val HeaderNameRoom = 40.dp

/** How long the logo or name takes to jump into the header, or back. */
private const val HeaderJump = 250

@Composable
private fun HeaderName(name: String) = Text(
    name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(horizontal = 64.dp),
)

/**
 * The logo or name scrolls with the backdrop, and just before the header would cover it, it jumps, shrinking, into the
 * middle of the header, whose ground comes in behind it; scrolled back, it jumps down again. Until then the backdrop's own
 * is drawn; this copy takes over in the same place.
 */
@Composable
private fun TitleFlight(d: Details, art: TitleArt, title: Rect, scrolled: () -> Int, glow: Backdrop?, modifier: Modifier) {
    val density = LocalDensity.current
    val statusBar = LocalStatusBar.current
    val logo = if (art.showsLogo(d)) imageRequest(d.logo) else null
    val name = if (logo == null) art.nameLayout ?: return else null
    val titleSize = MaterialTheme.typography.titleMedium.fontSize
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth.toFloat()
        // What is laid out, and the part of it that shows. Both stand on the foot of the title's room, in its middle.
        val box: Rect
        val ink: Rect
        if (name == null) {
            box = title
            val w = minOf(title.width, title.height * art.logoAspect)
            ink = Rect(Offset(title.center.x - w / 2, title.bottom - w / art.logoAspect), Size(w, w / art.logoAspect))
        } else {
            box = Rect(Offset(title.center.x - name.size.width / 2f, title.bottom - name.size.height), name.size.toSize())
            val lines = 0 until name.lineCount
            ink = Rect(box.left + lines.minOf { name.getLineLeft(it) }, box.top, box.left + lines.maxOf { name.getLineRight(it) }, box.bottom)
        }
        val distance: Float
        // How far the page scrolls before it jumps: its top is then at the header's foot.
        val hold: Float
        val scale: Float
        with(density) {
            distance = (ink.center.y - (statusBar + HeaderBar / 2).toPx()).coerceAtLeast(1f)
            hold = (ink.top - (statusBar + HeaderBar).toPx()).coerceAtLeast(0f)
            scale = if (name == null) {
                minOf(1f, HeaderLogo.toPx() / ink.height, width / 2 / ink.width)
            } else {
                minOf(1f, titleSize.toPx() / name.layoutInput.style.fontSize.toPx(), HeaderNameRoom.toPx() / ink.height, (width - 128.dp.toPx()) / ink.width)
            }
        }
        // A name on more than one line gives way to the header's single one: gone before that comes, or both show at once.
        val wrapped = name != null && name.lineCount > 1

        val docked by remember(hold) { derivedStateOf { scrolled() > hold } }
        // A page that opens already scrolled has it there, without a jump.
        var placed by remember { mutableStateOf(false) }
        LaunchedEffect(docked) {
            val to = if (docked) 1f else 0f
            if (placed) {
                art.jump.animateTo(to, tween(HeaderJump))
            } else {
                placed = true
                art.jump.snapTo(to)
            }
        }

        // Not there before the jump, so that nothing under it is kept from being pressed.
        val covering by remember(art) { derivedStateOf { art.jump.value > 0f } }
        if (covering) Box(
            Modifier.graphicsLayer { alpha = art.jump.value }.fillMaxWidth().pageGround(glow)
                .pointerInput(Unit) { detectTapGestures { } }
                .clearAndSetSemantics { }
                .padding(top = statusBar).height(HeaderBar),
        )
        if (wrapped && covering) Box(
            Modifier.graphicsLayer { alpha = (art.jump.value * 2 - 1).coerceIn(0f, 1f) }.fillMaxWidth()
                .clearAndSetSemantics { }
                .padding(top = statusBar).height(HeaderBar),
            contentAlignment = Alignment.Center,
        ) { HeaderName(d.name) }

        val move = Modifier.graphicsLayer {
            val way = art.jump.value
            // From the one on the backdrop, followed no further than to the header's foot.
            val from = box.top - scrolled().toFloat().coerceAtMost(hold)
            alpha = if (way <= 0f) 0f else if (wrapped) (1f - way * 2).coerceAtLeast(0f) else 1f
            transformOrigin = TransformOrigin((ink.center.x - box.left) / box.width, (ink.center.y - box.top) / box.height)
            scaleX = 1f + (scale - 1f) * way
            scaleY = scaleX
            translationX = box.left + (width / 2 - ink.center.x) * way
            translationY = from + (box.top - distance - from) * way
        }
        val size = with(density) { Modifier.size(box.width.toDp(), box.height.toDp()) }
        if (logo != null) {
            AsyncImage(logo, null, size.then(move), contentScale = ContentScale.Fit, alignment = Alignment.BottomCenter)
        } else if (name != null) {
            Canvas(size.then(move)) { drawText(name, color = Palette.onImage) }
        }
    }
}

/** Year, length, rating, score, state and source, on one wrapping line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleFacts(d: Details, source: ProviderDto?) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(top = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        listOfNotNull(d.year?.toString(), d.duration?.takeIf { it > 0 }?.let(::runtimeText)).forEach {
            Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        d.contentRating?.takeIf { it.isNotBlank() }?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        d.score?.let { score ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Lucide.StarFilled, "Rating", tint = Palette.warning, modifier = Modifier.size(16.dp))
                Text("%.1f".format(score), style = MaterialTheme.typography.labelLarge)
            }
        }
        d.showStatus?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
        }
        // The source, with its logo, as Home's pill shows it.
        Row(
            Modifier.pillPlain().padding(start = 4.dp, top = 4.dp, end = 12.dp, bottom = 4.dp)
                .semantics(mergeDescendants = true) { contentDescription = "Source: ${d.provider}" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceIcon(source, size = 20.dp, round = true)
            Text(d.provider, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** A title's page while it loads, in the shape and measures of the loaded one. */
@Composable
internal fun TitlePlaceholder() {
    val layout = LocalCatalogLayout.current
    val wide = layout.expanded
    val window = windowHeight()
    val type = MaterialTheme.typography
    // Scrolls only so that what doesn't fit is measured in full.
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = false)
            .clearAndSetSemantics { contentDescription = "Loading title" },
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxWidth
            BackdropPlaceholder(width, backdropHeight(width, window, wide))
        }
        val start = LocalRailSpace.current + Gutter
        Column(Modifier.fillMaxWidth().padding(start = start, end = Gutter)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box((if (wide) Modifier.width(200.dp) else Modifier.weight(1f)).height(52.dp).loadingFill(CircleShape))
                Box(Modifier.size(52.dp).loadingFill(CircleShape))
            }
            Box(Modifier.padding(top = 20.dp)) { LinePlaceholder(type.titleMedium.lineHeight, Modifier.width(220.dp)) }
            Column(Modifier.padding(top = 12.dp).widthIn(max = 640.dp)) {
                repeat(3) { LinePlaceholder(22.sp, Modifier.fillMaxWidth(if (it == 2) 0.6f else 1f)) }
            }
            Box(Modifier.padding(top = 24.dp, bottom = 12.dp)) { LinePlaceholder(type.titleLarge.lineHeight, Modifier.width(140.dp)) }
        }
        val card = episodeCardSize()
        LazyRow(
            contentPadding = PaddingValues(start = start, end = Gutter), horizontalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = false,
        ) {
            items(4) { Box(Modifier.size(card).loadingFill(MaterialTheme.shapes.medium)) }
        }
    }
}

/** A backdrop still loading, with shapes where the logo and the line under it will be. */
@Composable
internal fun BackdropPlaceholder(width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val layout = LocalCatalogLayout.current
    Box(modifier.fillMaxWidth().height(height)) {
        Box(Modifier.matchParentSize().loadingFill(RectangleShape))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(meltHeight(height)).drawBehind { drawScrim(Palette.bg, Melt) })
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = LocalRailSpace.current + Gutter, end = Gutter, bottom = 16.dp),
            horizontalAlignment = if (layout.expanded) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(if (LocalTv.current) TvLogo else logoSize(width, layout.expanded, layout.short)).loadingFill(MaterialTheme.shapes.medium))
            LinePlaceholder(MaterialTheme.typography.bodyMedium.lineHeight, Modifier.width(180.dp))
        }
    }
}
