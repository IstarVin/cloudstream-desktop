package com.istarvin.cloudstream.ui

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import desktop.api.Episode

/**
 * Cards or the list, as the web decides it: a short season with a picture of its own to show. [season] is all of the
 * open one, whatever a search leaves of it.
 */
internal fun showsCards(season: List<Episode>): Boolean = season.size in 1..20 && season.any { !it.poster.isNullOrBlank() }

/** A length as the title page's facts have it: "2h 5m", "45m". */
internal fun runtimeText(minutes: Int): String = listOfNotNull(
    (minutes / 60).takeIf { it > 0 }?.let { "${it}h" },
    (minutes % 60).takeIf { it > 0 || minutes < 60 }?.let { "${it}m" },
).joinToString(" ")

/** A backdrop with no picture that loads. */
internal val BareBackdrop = 240.dp

/** How tall a title's backdrop is: by its [width], within limits, and never most of a [window] so tall. */
internal fun backdropHeight(width: Dp, window: Dp, wide: Boolean): Dp {
    val natural = if (wide) (width * 0.45f).coerceIn(420.dp, 720.dp) else (width * 1.33f).coerceIn(420.dp, 760.dp)
    return minOf(natural, window * if (wide) 0.6f else 0.72f).coerceAtLeast(240.dp)
}

/** As [base], with the list's top [top] pixels, which the header or the navigation covers, not counting as in view. */
internal fun belowTop(base: BringIntoViewSpec, top: Float): BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
        base.calculateScrollDistance(offset - top, size, containerSize - top)
}
