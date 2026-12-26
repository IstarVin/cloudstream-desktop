package com.istarvin.cloudstream.ui

import android.graphics.Bitmap
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The glass of a sheet: the page behind it, blurred. A sheet is in a window of its own and slides over the page, so instead
 * of blurring what is behind it in every frame, a very small copy of the page is worked out once, as the glow is, when the
 * sheet opens.
 */

/** The page a sheet can show through its glass. Null where a sheet is solid: on TV, in the player and before Android 12. */
internal val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** One pixel of the copy. The blur is about three and a half of them. */
private val FrostGrain = 6.dp

/** What stands on a sheet, such as a card of rows or a field: clear, so that the glass shows through it too. */
internal val SheetFill = Color.White.copy(alpha = 0.05f)

/** [page] as it is now, blurred and dark; null until it is worked out. */
@Composable
internal fun rememberFrost(page: Backdrop?): ImageBitmap? {
    if (page == null) return null
    val copy = rememberGraphicsLayer()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalWindowInfo.current.containerSize
    var frost by remember(page) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(page, window, density) {
        val full = page.layer.size
        if (full.width <= 0 || full.height <= 0) return@LaunchedEffect
        val grain = with(density) { FrostGrain.toPx() }
        copy.record(density, direction, IntSize(ceil(full.width / grain).toInt(), ceil(full.height / grain).toInt())) {
            drawRect(Palette.bg)
            scale(1 / grain, Offset.Zero) { drawLayer(page.layer) }
        }
        val small = copy.toImageBitmap().asAndroidBitmap()
        frost = withContext(Dispatchers.Default) {
            // Its pixels are the graphics card's until they are copied.
            val readable = small.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
            val pixels = IntArray(readable.width * readable.height)
            readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
            Bitmap.createBitmap(frostPixels(pixels, readable.width, readable.height), readable.width, readable.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    return frost
}

/** A sheet's ground: the part of the [frost] it is over, wherever it slides. [page] is the view the frost was taken of. */
@Composable
internal fun Modifier.sheetGlass(frost: ImageBitmap?, page: View): Modifier {
    val clear by animateFloatAsState(if (frost != null) 1f else 0f, tween(150), label = "sheet glass")
    if (frost == null) return background(Palette.surface)
    var at by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned {
        val corner = IntArray(2).also(page::getLocationOnScreen)
        at = it.positionOnScreen() - Offset(corner[0].toFloat(), corner[1].toFloat())
    }.drawBehind {
        val grain = FrostGrain.toPx()
        if (clear < 1f) drawRect(Palette.surface)
        drawImage(
            frost, dstOffset = IntOffset.Zero - at.round(),
            dstSize = IntSize((frost.width * grain).roundToInt(), (frost.height * grain).roundToInt()), alpha = clear,
        )
    }
}
