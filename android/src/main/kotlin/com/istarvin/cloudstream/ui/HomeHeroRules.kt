package com.istarvin.cloudstream.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import desktop.api.Details
import desktop.api.HomeRow
import desktop.api.SearchItem
import kotlin.math.abs

/* What Home's hero shows and how big it is, as web/src/lib/home-hero.ts decides it. */

/** How much taller a wide hero may be for the source pill it carries. */
private val PillRoom = 80.dp

/** How many of a shelf's titles the hero tries. */
internal const val HeroTitles = 5
/** How many of them it asks about at once. */
internal const val HeroFetches = 2
/** How long the placeholder waits for the first one. */
internal const val HeroPatience = 12_000L
/** How long a later title that is ready first waits for the ones before it. */
internal const val HeroLead = 600L
/** How long a page stays before the next one. */
internal const val HeroPause = 8000L
/** How many times all pages turn by themselves on a TV nobody touches. Its screen may stay on for hours. */
internal const val HeroRounds = 2

/** The titles the hero picks from: the first of the first row that has any. */
internal fun heroCandidates(rows: List<HomeRow>): List<SearchItem> =
    rows.firstOrNull { it.items.isNotEmpty() }?.items.orEmpty().distinctBy { it.url }.take(HeroTitles)

/** What can stand on a title's page, the best first: its backdrop, then its poster. */
internal fun heroPictures(d: Details): List<String> = listOfNotNull(d.background, d.poster).filter { it.isNotBlank() }.distinct()

/**
 * Whether a poster of this [aspect] (its width by its height) is wide enough to be a backdrop itself, as many sources'
 * are. One nearer to a square would lose too much of its height to a wide pane.
 */
internal fun isLandscape(aspect: Float): Boolean = aspect >= 1.3f

/** How wide the sharp poster beside the words is in a pane so [width]. From [PillOnHeroWidth] the source pill leaves them little room. */
internal fun heroPosterWidth(width: Dp): Dp = if (width >= PillOnHeroWidth && width < 1100.dp) 96.dp else 160.dp

/**
 * The pages there are, in the order of [urls]: what has been [found] (null is a title that can't be shown), and for those
 * still being asked about, what stood there [before]. Null while nothing new is ready and more is to come.
 */
internal fun <T : Any> heroOrder(urls: List<String>, found: Map<String, T?>, before: Map<String, T>): List<T>? {
    if (found.size < urls.size && found.values.all { it == null }) return null
    return urls.mapNotNull { if (it in found) found[it] else before[it] }
}

/** The page [by] steps from [current], around both ends. */
internal fun heroStep(urls: List<String>, current: String?, by: Int): String? =
    if (urls.isEmpty()) null else urls[Math.floorMod(urls.indexOf(current).coerceAtLeast(0) + by, urls.size)]

/** Which way a remote's [key] turns the pages: 0 for a key that leaves the hero, such as the one back from its [first] page. */
internal fun heroTurn(key: Key, first: Boolean, rtl: Boolean): Int = when (key) {
    if (rtl) Key.DirectionLeft else Key.DirectionRight -> 1
    if (rtl) Key.DirectionRight else Key.DirectionLeft -> if (first) 0 else -1
    else -> 0
}

/** Which way a sideways drag of [moved] pixels turns the pages; 0 when it is shorter than [least]. */
internal fun heroSwipe(moved: Float, least: Float, rtl: Boolean): Int = when {
    abs(moved) < least -> 0
    (moved < 0) != rtl -> 1
    else -> -1
}

/** The line under the logo: type, first genre, a film's length, year. */
internal fun heroMeta(d: Details): List<String> {
    val type = typeLabel(d.type)
    val genre = d.tags.firstOrNull { it.isNotBlank() }?.let(::typeLabel)?.takeUnless { it.equals(type, ignoreCase = true) }
    val length = d.duration?.takeIf { d.kind == "movie" && it > 0 }?.let(::runtimeText)
    return listOfNotNull(type.takeIf { it.isNotBlank() }, genre, length, d.year?.toString())
}

/** How tall a TV's hero is: with the start of what follows still on the screen, and room for the button on it. */
internal fun tvHeroHeight(window: Dp): Dp = (window * 0.64f).coerceAtLeast(320.dp)

/**
 * How tall the hero is in a pane so [width] of a [window] so tall. On a phone it leaves room under it for the
 * [sourceRow], the start of Continue watching and the [navigation]. From [PillOnHeroWidth] it takes the room the source
 * pill leaves by standing on it, up to 60% of the window.
 */
internal fun heroHeight(width: Dp, window: Dp, navigation: Dp, sourceRow: Dp): Dp = when {
    window < 480.dp -> (window * 0.6f).coerceAtLeast(220.dp)
    width < 600.dp -> minOf((window * 0.82f).coerceIn(360.dp, 760.dp), window - navigation - sourceRow - 130.dp).coerceAtLeast(280.dp)
    width < 840.dp -> (width * 0.58f).coerceIn(320.dp, 380.dp)
    else -> {
        val base = if (width < 1200.dp) (width * 0.46f).coerceIn(340.dp, 420.dp) else (width * 0.42f).coerceIn(360.dp, 440.dp)
        if (width < PillOnHeroWidth) base else base + (window * 0.6f - base).coerceIn(0.dp, PillRoom)
    }
}
