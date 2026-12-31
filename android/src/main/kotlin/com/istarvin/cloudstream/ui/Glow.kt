package com.istarvin.cloudstream.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import coil3.Image as Picture
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size as PictureSize
import coil3.toBitmap
import coil3.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The page's colour, taken from a title's picture: blurred, dark, behind everything and still while the page scrolls. It
 * goes on where the hero's picture ends. The web draws the same with a filter (`Glow.svelte`); here it is worked out once
 * from a very small copy of the picture, so that it costs a TV nothing to draw and looks the same before Android 12.
 */

/** The copy's longer side. */
private const val GlowSize = 48
private const val GlowFade = 600

/** The lightness of the glow, whatever the picture's: text is as readable over a white one as over a dark one. */
internal const val GlowGrey = 0x1F
/** How much of the picture's colour it has; all of it looks painted. */
private const val GlowStrength = 0.5f

/** The colours of the glow for a picture so [width] and [height], from its opaque [pixels]. */
internal fun glowPixels(pixels: IntArray, width: Int, height: Int): IntArray =
    blurred(pixels, width, height) { red, green, blue -> tinted(red, green, blue, GlowGrey.toFloat(), GlowStrength) }

/**
 * How dark and how light glass gets, over a black page and a white one, and how much of the page's colour it has: more
 * than the glow, for here the colour is what makes it glass.
 */
internal class FrostTone(val dark: Int, val light: Int, val strength: Float)

/** Muted text is readable on a sheet over either. */
internal val SheetTone = FrostTone(0x16, 0x2A, 0.7f)

/** A menu is small and has no scrim of its own around it: in a sheet's tone it looks solid. It has no muted text. */
internal val MenuTone = FrostTone(0x1E, 0x40, 0.85f)

/** The colours of the glass over a page so [width] and [height], from its opaque [pixels]. */
internal fun frostPixels(pixels: IntArray, width: Int, height: Int, tone: FrostTone = SheetTone): IntArray =
    blurred(pixels, width, height) { red, green, blue ->
        tinted(red, green, blue, tone.dark + (tone.light - tone.dark) * lightness(red, green, blue) / 255f, tone.strength)
    }

private fun blurred(pixels: IntArray, width: Int, height: Int, color: (Float, Float, Float) -> Int): IntArray {
    val channels = listOf(16, 8, 0).map { shift ->
        var values = FloatArray(pixels.size) { (pixels[it] shr shift and 0xFF).toFloat() }
        // Three plain averages in a row come close to a Gaussian blur.
        repeat(3) {
            values = averaged(values, width, height, 1, 0)
            values = averaged(values, width, height, 0, 1)
        }
        values
    }
    return IntArray(pixels.size) { color(channels[0][it], channels[1][it], channels[2][it]) }
}

private const val GlowReach = 3

/** Each value averaged with those up to [GlowReach] away in one direction; past an edge its own value goes on. */
private fun averaged(values: FloatArray, width: Int, height: Int, dx: Int, dy: Int) = FloatArray(values.size) { at ->
    val x = at % width
    val y = at / width
    var sum = 0f
    for (by in -GlowReach..GlowReach) sum += values[(y + by * dy).coerceIn(0, height - 1) * width + (x + by * dx).coerceIn(0, width - 1)]
    sum / (GlowReach * 2 + 1)
}

private fun lightness(red: Float, green: Float, blue: Float) = 0.3f * red + 0.59f * green + 0.11f * blue

/** The hue of a colour (0 to 255 each) at the lightness of [grey]: the browsers' `mix-blend-mode: color`, at [strength]. */
private fun tinted(red: Float, green: Float, blue: Float, grey: Float, strength: Float): Int {
    val by = grey - lightness(red, green, blue)
    val colour = floatArrayOf(red + by, green + by, blue + by)
    // Back into range towards the grey, which keeps the lightness.
    val low = colour.min()
    if (low < 0f) for (i in colour.indices) colour[i] = grey + (colour[i] - grey) * grey / (grey - low)
    val high = colour.max()
    if (high > 255f) for (i in colour.indices) colour[i] = grey + (colour[i] - grey) * (255f - grey) / (high - grey)
    return colour.fold(0xFF) { all, value -> all shl 8 or (grey + (value - grey) * strength + 0.5f).toInt().coerceIn(0, 255) }
}

/** How much of Home's glow is left after [scrolled] pixels in a window so tall: the shelves further down aren't about its title. */
internal fun glowLeft(scrolled: Int, window: Int): Float =
    if (window <= 0) 1f else 1f - ((scrolled.toFloat() / window - 0.4f) / 1.4f).coerceIn(0f, 1f)

/** How far a list has scrolled, which it doesn't say itself: from the heights of the items it has shown. */
internal class ScrollDepth {
    private val heights = mutableMapOf<Int, Int>()

    fun of(list: LazyListState): Int {
        list.layoutInfo.visibleItemsInfo.forEach { heights[it.index] = it.size }
        return before(list.firstVisibleItemIndex) + list.firstVisibleItemScrollOffset
    }

    fun note(index: Int, height: Int) {
        heights[index] = height
    }

    /** Those not seen, as after coming back to a page far down, count as tall as the others are on average. */
    fun before(index: Int): Int {
        if (index == 0 || heights.isEmpty()) return 0
        val average = heights.values.average().toInt()
        return (0 until index).sumOf { heights[it] ?: average }
    }
}

/** The glow of the first of [pictures] that loads; the one before stays until then. */
@Composable
internal fun rememberGlow(pictures: List<String>, headers: Map<String, String>?): ImageBitmap? {
    val context = LocalContext.current
    var glow by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(pictures, headers) { glow = pictures.firstNotNullOfOrNull { loadGlow(context, it, headers) } }
    return glow
}

private suspend fun loadGlow(context: Context, path: String, headers: Map<String, String>?): ImageBitmap? {
    val picture = loadSmall(context, path, headers)?.toBitmap() ?: return null
    return withContext(Dispatchers.Default) { picture.recoloured(::glowPixels).asImageBitmap() }
}

/** The very small copy of a picture that the glow is made from. The picture itself is on the disk afterwards. */
internal suspend fun loadSmall(context: Context, path: String, headers: Map<String, String>?): Picture? {
    val request = (pictureRequest(context, path, headers) ?: return null).newBuilder()
        .size(GlowSize).scale(Scale.FIT).precision(Precision.EXACT)
        // Beside the picture itself in memory; it would take its place otherwise.
        .memoryCacheKeyExtra("small", "$GlowSize")
        // Its pixels are read.
        .allowHardware(false).build()
    return (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
}

/** The picture with what [colours] makes of its pixels, given its width and height. */
private fun Bitmap.recoloured(colours: (IntArray, Int, Int) -> IntArray): Bitmap {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return Bitmap.createBitmap(colours(pixels, width, height), width, height, Bitmap.Config.ARGB_8888)
}

/**
 * A copy so wide, blurred, looks like the picture blurred by about 20 where it fills a TV's width: [blurred] reaches
 * three and a half of its pixels.
 */
private const val SoftWidth = 160

/** How much of a poster out of focus shows over the page's own colour: dim enough for the words on it. */
internal const val SoftAlpha = 0.5f

/** The picture blurred, from its opaque [pixels]. */
internal fun softPixels(pixels: IntArray, width: Int, height: Int): IntArray = blurred(pixels, width, height) { red, green, blue ->
    listOf(red, green, blue).fold(0xFF) { all, value -> all shl 8 or (value + 0.5f).toInt().coerceIn(0, 255) }
}

private object OutOfFocus : Transformation() {
    override val cacheKey = "out of focus"
    override suspend fun transform(input: Bitmap, size: PictureSize): Bitmap = withContext(Dispatchers.Default) { input.recoloured(::softPixels) }
}

/**
 * The picture out of focus, for a poster that fills a pane too wide for it; drawn at [SoftAlpha]. It is worked out once
 * from a small copy, so a TV has no blur to draw in every frame, and Android before 12, which can't, has it too.
 */
internal fun ImageRequest.outOfFocus(): ImageRequest = newBuilder()
    .size(PictureSize(SoftWidth, Dimension.Undefined)).scale(Scale.FILL).precision(Precision.EXACT)
    // Its pixels are read.
    .allowHardware(false).transformations(OutOfFocus).build()

/** What the glow is kept in as it is drawn, so that what covers a part of the page can show it too. */
@Composable
internal fun rememberGlowBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

/** Fills the page behind its content. Another [glow] crossfades with the one before; [left] is how much of it shows. */
@Composable
internal fun Glow(glow: ImageBitmap?, backdrop: Backdrop, left: () -> Float = { 1f }) {
    val lit by animateFloatAsState(if (glow != null) 1f else 0f, tween(GlowFade), label = "glow")
    Box(
        Modifier.fillMaxSize().clipToBounds().backdropSource(backdrop).drawWithContent {
            val shown = lit * left()
            if (shown <= 0f) return@drawWithContent
            // The grey stays under two that crossfade, so that the page doesn't get darker in between.
            drawRect(Color(GlowGrey, GlowGrey, GlowGrey))
            drawContent()
            // The page's colour over it, instead of fading a layer as large as the screen: that would be work for a TV.
            drawRect(Palette.bg.copy(alpha = 1f - shown))
            val from = size.height * 0.4f
            drawRect(
                Brush.verticalGradient(listOf(Palette.bg.copy(alpha = 0f), Palette.bg.copy(alpha = 0.45f)), startY = from, endY = size.height),
                topLeft = Offset(0f, from), size = Size(size.width, size.height - from),
            )
        },
    ) {
        Crossfade(glow, animationSpec = tween(GlowFade), label = "glow picture") {
            if (it != null) Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** The page's own ground, with its [glow] where it is on the page: over what must not show, without a seam. */
@Composable
internal fun Modifier.pageGround(glow: Backdrop?): Modifier {
    if (glow == null) return drawBehind { drawRect(Palette.bg) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    return clipToBounds().onPlaced { origin = it.positionInRoot() }.drawBehind {
        drawRect(Palette.bg)
        val by = glow.origin - origin
        translate(by.x, by.y) { drawLayer(glow.layer) }
    }
}

/**
 * Takes the picture away towards the foot as [steps] say, over its last [depth] or all of it: what is behind it shows
 * there, the glow too, which a layer of the page's colour over the picture would cover.
 */
internal fun Modifier.meltAway(steps: List<Pair<Float, Float>>, depth: Dp = Dp.Unspecified): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val top = if (depth == Dp.Unspecified) 0f else (size.height - depth.toPx()).coerceAtLeast(0f)
        inset(0f, top, 0f, 0f) { drawScrim(Color.Black, steps, BlendMode.DstOut) }
    }
