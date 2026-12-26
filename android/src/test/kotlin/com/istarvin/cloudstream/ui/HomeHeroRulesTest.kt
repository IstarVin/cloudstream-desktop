package com.istarvin.cloudstream.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import desktop.api.Details
import desktop.api.HomeRow
import desktop.api.SearchItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal fun shelfTitle(url: String) = SearchItem("Source", url, url, "Movie", null)

internal fun heroDetails(
    url: String, background: String? = "/$url.jpg", type: String = "Movie", kind: String = "movie", tags: List<String> = emptyList(),
    duration: Int? = null, year: Int? = null, poster: String? = null,
) = Details(
    "Source", url, url, type, kind, poster = poster, background = background, logo = null, plot = null, year = year, tags = tags,
    score = null, duration = duration, contentRating = null, showStatus = null, actors = emptyList(), trailers = emptyList(),
    recommendations = emptyList(), seasons = emptyList(), episodes = emptyList(), movieData = null, nsfw = false,
)

class HomeHeroRulesTest {
    @Test fun theFirstFiveOfTheFirstRowThatHasAny() {
        val rows = listOf(
            HomeRow("Empty", false, emptyList()),
            HomeRow("Popular", false, listOf("a", "b", "a", "c", "d", "e", "f").map(::shelfTitle)),
            HomeRow("New", false, listOf(shelfTitle("z"))),
        )
        assertEquals(listOf("a", "b", "c", "d", "e"), heroCandidates(rows).map { it.url })
        assertEquals(emptyList<SearchItem>(), heroCandidates(emptyList()))
    }

    @Test fun pagesStandInShelfOrder() {
        val urls = listOf("a", "b", "c")
        assertNull(heroOrder<String>(urls, mapOf("a" to null), emptyMap()))
        assertEquals(listOf("B"), heroOrder(urls, mapOf("b" to "B"), emptyMap()))
        assertEquals(listOf("A", "B"), heroOrder(urls, mapOf("b" to "B", "a" to "A"), emptyMap()))
        assertEquals(emptyList<String>(), heroOrder<String>(urls, urls.associateWith { null }, emptyMap()))
        // A refresh keeps what stood there until there is something new, and for what is still being asked about.
        val before = mapOf("a" to "old A", "c" to "old C")
        assertNull(heroOrder(urls, mapOf("a" to null), before))
        assertEquals(listOf("B", "old C"), heroOrder(urls, mapOf("a" to null, "b" to "B"), before))
    }

    @Test fun pagesGoRound() {
        val urls = listOf("a", "b", "c")
        assertEquals("b", heroStep(urls, "a", 1))
        assertEquals("a", heroStep(urls, "c", 1))
        assertEquals("c", heroStep(urls, "a", -1))
        assertNull(heroStep(emptyList(), "a", 1))
    }

    @Test fun aRemoteTurnsThePagesAndLeavesTheFirst() {
        assertEquals(1, heroTurn(Key.DirectionRight, first = true, rtl = false))
        assertEquals(-1, heroTurn(Key.DirectionLeft, first = false, rtl = false))
        // The rail is there.
        assertEquals(0, heroTurn(Key.DirectionLeft, first = true, rtl = false))
        assertEquals(1, heroTurn(Key.DirectionLeft, first = true, rtl = true))
        assertEquals(0, heroTurn(Key.DirectionRight, first = true, rtl = true))
        assertEquals(0, heroTurn(Key.DirectionDown, first = false, rtl = false))
    }

    @Test fun aTvShowsTheStartOfWhatFollows() {
        assertEquals(345.6f, tvHeroHeight(540.dp).value, 0.01f)
        assertEquals(320.dp, tvHeroHeight(400.dp))
    }

    @Test fun aSwipeTurnsAndMirrors() {
        assertEquals(0, heroSwipe(39f, 40f, rtl = false))
        assertEquals(1, heroSwipe(-41f, 40f, rtl = false))
        assertEquals(-1, heroSwipe(41f, 40f, rtl = false))
        assertEquals(-1, heroSwipe(-41f, 40f, rtl = true))
        assertEquals(1, heroSwipe(41f, 40f, rtl = true))
    }

    @Test fun theLineUnderTheLogo() {
        assertEquals(
            listOf("Movie", "Drama", "2h 5m", "2024"),
            heroMeta(heroDetails("a", tags = listOf("Drama", "Crime"), duration = 125, year = 2024)),
        )
        // A genre that only says the type again is left out, and a series has no length of its own.
        assertEquals(
            listOf("Series"),
            heroMeta(heroDetails("a", type = "TvSeries", kind = "series", tags = listOf("tvseries"), duration = 45)),
        )
    }

    @Test fun heightOnAPhoneLeavesTheShelfInSight() {
        // 0.82 of the window, within its limits.
        assertEquals(656f, heroHeight(360.dp, 800.dp, 0.dp, (-130).dp).value, 0.01f)
        // The navigation, the source row and 130 stay under it.
        assertEquals(915.dp - 100.dp - 66.dp - 130.dp, heroHeight(412.dp, 915.dp, 100.dp, 66.dp))
        assertEquals(280.dp, heroHeight(360.dp, 500.dp, 100.dp, 66.dp))
        assertEquals(760.dp, heroHeight(500.dp, 1400.dp, 100.dp, 66.dp))
    }

    @Test fun heightInAWiderPaneFollowsTheWidth() {
        assertEquals(348f, heroHeight(600.dp, 900.dp, 0.dp, 0.dp).value, 0.01f)
        assertEquals(380.dp, heroHeight(800.dp, 900.dp, 0.dp, 0.dp))
        assertEquals(386.4f, heroHeight(840.dp, 900.dp, 0.dp, 0.dp).value, 0.01f)
        // A phone on its side, whatever the width.
        assertEquals(240f, heroHeight(900.dp, 400.dp, 0.dp, 0.dp).value, 0.01f)
        assertEquals(220.dp, heroHeight(360.dp, 320.dp, 100.dp, 66.dp))
    }

    @Test fun aPosterStandsInForAMissingBackdrop() {
        assertEquals(listOf("b", "p"), heroPictures(heroDetails("a", background = "b", poster = "p")))
        assertEquals(listOf("p"), heroPictures(heroDetails("a", background = " ", poster = "p")))
        assertEquals(listOf("p"), heroPictures(heroDetails("a", background = "p", poster = "p")))
        assertEquals(emptyList<String>(), heroPictures(heroDetails("a", background = null, poster = "")))
    }

    @Test fun onlyALandscapePosterIsABackdrop() {
        assertEquals(listOf(true, true, false, false), listOf(16f / 9, 4f / 3, 1f, 2f / 3).map(::isLandscape))
    }

    @Test fun thePosterIsSmallerWhereTheSourcePillLeavesLittleRoom() {
        assertEquals(listOf(160.dp, 96.dp, 96.dp, 160.dp), listOf(899.dp, 900.dp, 1099.dp, 1100.dp).map(::heroPosterWidth))
    }

    @Test fun aWidePaneGivesTheHeroTheSourcePillsRoom() {
        assertEquals(413.54f, heroHeight(899.dp, 900.dp, 0.dp, 0.dp).value, 0.01f)
        assertEquals(494f, heroHeight(900.dp, 900.dp, 0.dp, 0.dp).value, 0.01f)
        assertEquals(500.dp, heroHeight(1199.dp, 900.dp, 0.dp, 0.dp))
        assertEquals(520.dp, heroHeight(1400.dp, 900.dp, 0.dp, 0.dp))
        // No more than 60% of the window, and never less than without it.
        assertEquals(480f, heroHeight(1400.dp, 800.dp, 0.dp, 0.dp).value, 0.01f)
        assertEquals(440.dp, heroHeight(1400.dp, 700.dp, 0.dp, 0.dp))
    }
}
