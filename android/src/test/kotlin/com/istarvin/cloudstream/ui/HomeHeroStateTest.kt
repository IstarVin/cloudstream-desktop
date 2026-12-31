package com.istarvin.cloudstream.ui

import desktop.api.Details
import desktop.api.SearchItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages the hero has, and whether it takes the top of the page. */
class HomeHeroStateTest {
    private class Memory : HeroMemory {
        val without = mutableSetOf<String>()
        var saved: String? = null
        override suspend fun source() = saved
        override suspend fun bare(): Set<String> = without.toSet()
        override suspend fun setBare(source: String, bare: Boolean) { if (bare) without += source else without -= source }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val memory = Memory()
    private val answers = mutableMapOf<String, CompletableDeferred<Details>>()
    private val asked = mutableListOf<String>()
    private val stopped = mutableListOf<String>()
    /** Pictures that don't load. */
    private val broken = mutableSetOf<String>()
    /** Pictures that are wide; the others are upright. */
    private val landscape = mutableSetOf<String>()
    /** Titles whose picture can be looked at, but then doesn't load as the page draws it. */
    private val late = mutableSetOf<String>()
    /** The titles whose pictures are kept. */
    private var inMemory = emptySet<String>()

    @After fun stop() = scope.cancel()

    private fun hero(patience: Long = 3_600_000, lead: Long = 3_600_000) = HomeHero(
        scope, memory,
        details = { item ->
            asked += item.url
            var answered = false
            try {
                answers.getOrPut(item.url) { CompletableDeferred() }.await().also { answered = true }
            } finally {
                if (!answered) stopped += item.url
            }
        },
        look = { _, path -> if (path in broken) null else if (path in landscape) 16f / 9 else 2f / 3 },
        ready = { title, beside ->
            (title.item.url !in late).also { if (it) inMemory = setOfNotNull(title.item.url, beside) }
        },
        patience = patience,
        lead = lead,
    )

    private fun HomeHero.show(source: String, vararg urls: String) = choose(source) { urls.map(::shelfTitle) }

    private fun answer(url: String, background: String? = "/$url.jpg", poster: String? = null) {
        answers.getOrPut(url) { CompletableDeferred() }.complete(heroDetails(url, background, poster = poster))
    }

    private val HomeHero.pages get() = titles.map { it.item.url }

    @Test fun nothingIsAskedUntilATouchScreenOpensIt() {
        val hero = hero()
        hero.show("A", "a")
        assertEquals(emptyList<String>(), asked)
        assertFalse(hero.shown)
        hero.open()
        assertEquals(listOf("a"), asked)
        assertTrue(hero.waiting)
    }

    @Test fun theFirstTitleLeadsIfItComesInTime() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("b")
        assertTrue(hero.waiting)
        assertEquals(emptyList<String>(), hero.pages)
        answer("a")
        assertEquals(listOf("a", "b"), hero.pages)
        assertEquals("a", hero.url)
        assertFalse(hero.waiting)
    }

    @Test fun nothingToWaitForOnceTheOnesBeforeCannotBeShown() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a", background = null)
        answer("b")
        assertEquals(listOf("b"), hero.pages)
    }

    @Test fun laterPagesJoinAroundTheOneShown() = runBlocking {
        val hero = hero(lead = 1)
        hero.open()
        hero.show("A", "a", "b", "c")
        assertEquals(listOf("a", "b"), asked)
        answer("b")
        while (hero.waiting) delay(5)
        assertEquals(listOf("b"), hero.pages)
        assertFalse(hero.waiting)
        assertEquals(listOf("a", "b", "c"), asked)
        answer("a")
        answer("c")
        assertEquals(listOf("a", "b", "c"), hero.pages)
        assertEquals("b", hero.url)
        hero.turn(1)
        assertEquals("c", hero.url)
        assertTrue(hero.byHand)
        // Opened again, it turns by itself once more.
        hero.open()
        assertFalse(hero.byHand)
    }

    @Test fun whatIsReadyTooLateWaitsForTheNextOpening() = runBlocking {
        val hero = hero(patience = 1)
        hero.open()
        hero.show("A", "a")
        while (hero.waiting) delay(5)
        answer("a")
        assertEquals(emptyList<String>(), hero.pages)
        hero.open()
        assertEquals(listOf("a"), hero.pages)
        assertEquals("a", hero.url)
    }

    @Test fun aPosterStandsInForABackdropThatIsMissingOrBroken() {
        broken += "/b.jpg"
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b", "c")
        answer("a", background = null, poster = "/a-poster.jpg")
        answer("b", poster = "/b-poster.jpg")
        answer("c", poster = "/c-poster.jpg")
        assertEquals(listOf("/a-poster.jpg", "/b-poster.jpg", "/c.jpg"), hero.titles.map { it.picture })
        assertEquals(listOf(true, true, false), hero.titles.map { it.posterOnly })
        assertEquals(emptySet<String>(), memory.without)
    }

    @Test fun aLandscapePosterIsAsGoodAsABackdrop() {
        landscape += "/a-poster.jpg"
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a", background = null, poster = "/a-poster.jpg")
        answer("b", background = null, poster = "/b-poster.jpg")
        assertEquals(listOf(false, true), hero.titles.map { it.posterOnly })
    }

    @Test fun aTitleWhosePicturesAllFailIsLeftOut() {
        broken += listOf("/a.jpg", "/a-poster.jpg")
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a", poster = "/a-poster.jpg")
        answer("b")
        assertEquals(listOf("b"), hero.pages)
    }

    @Test fun aSourceWithoutPicturesGetsNoPlaceholderTheNextTime() {
        val first = hero()
        first.open()
        first.show("A", "a", "b")
        answer("a", background = null)
        answer("b", background = null)
        assertFalse(first.shown)
        assertEquals(setOf("A"), memory.without)

        answers.clear()
        val next = hero()
        next.open()
        next.show("A", "c")
        assertFalse(next.waiting)
        answer("c")
        assertFalse(next.shown)
        assertEquals(emptySet<String>(), memory.without)
        next.open()
        assertEquals(listOf("c"), next.pages)
    }

    @Test fun aFailureSaysNothingAboutPictures() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a", background = null)
        answers.getValue("b").completeExceptionally(RuntimeException("No answer"))
        assertFalse(hero.shown)
        assertEquals(emptySet<String>(), memory.without)
    }

    @Test fun anotherSourceStartsOverAndLeavesNothingRunning() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b", "c")
        hero.show("B", "d")
        assertEquals(listOf("a", "b"), stopped)
        assertEquals(listOf("a", "b", "d"), asked)
        answer("a")
        assertTrue(hero.waiting)
        answer("d")
        assertEquals(listOf("d"), hero.pages)
    }

    @Test fun aRefreshKeepsTheHeroUntilTheNewOneIsReady() {
        val hero = hero()
        hero.open()
        hero.show("A", "a")
        answer("a")
        answers.clear()
        hero.show("A", "b")
        assertEquals(listOf("a"), hero.pages)
        answer("b")
        assertEquals(listOf("b"), hero.pages)
        assertEquals("b", hero.url)
        hero.show("A")
        assertFalse(hero.shown)
    }

    @Test fun theViewersRefreshStartsTheHeroOver() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a")
        answer("b")
        hero.turn(1)
        answers.clear()
        hero.choose("A", anew = true) { listOf("a", "b").map(::shelfTitle) }
        assertTrue(hero.waiting)
        assertEquals(emptyList<String>(), hero.pages)
        answer("a")
        answer("b")
        assertEquals(listOf("a", "b"), hero.pages)
        assertEquals("a", hero.url)
        assertFalse(hero.byHand)
    }

    @Test fun theViewersRefreshBringsAHeroThatCameTooLate() = runBlocking {
        // Long enough that a busy machine gets to the answer before the second wait is over.
        val hero = hero(patience = 500)
        hero.open()
        hero.show("A", "a")
        while (hero.waiting) delay(5)
        hero.choose("A", anew = true) { listOf(shelfTitle("a")) }
        assertTrue(hero.waiting)
        answer("a")
        assertEquals(listOf("a"), hero.pages)
    }

    @Test fun aRefreshWhoseShelfFailsLeavesTheHero() {
        val hero = hero()
        hero.open()
        hero.show("A", "a")
        answer("a")
        hero.choose("A") { null }
        assertEquals(listOf("a"), hero.pages)
    }

    @Test fun aFailedShelfIsTriedAgainAndWaitsForTheNextOpening() {
        val hero = hero()
        var shelf: List<SearchItem>? = null
        hero.open()
        hero.choose("A") { shelf }
        assertFalse(hero.shown)
        shelf = listOf(shelfTitle("a"))
        hero.retry()
        assertFalse(hero.waiting)
        answer("a")
        assertFalse(hero.shown)
        // Once it has come there is nothing to try again.
        hero.retry()
        assertEquals(listOf("a"), asked)
        hero.open()
        assertEquals(listOf("a"), hero.pages)
    }

    @Test fun aSourceThatComesAfterThePatienceGetsNoPlaceholder() = runBlocking {
        val hero = hero(patience = 1)
        hero.open()
        while (hero.waiting) delay(5)
        hero.show("A", "a")
        assertFalse(hero.waiting)
        answer("a")
        assertFalse(hero.shown)
    }

    @Test fun onlyTheViewersChoicePutsAPlaceholderIntoAPageWithoutOne() {
        memory.saved = "Gone"
        memory.without += "Gone"
        val hero = hero()
        hero.open()
        hero.show("A", "a")
        assertFalse(hero.waiting)
        hero.choose("B", picked = true) { listOf(shelfTitle("b")) }
        assertTrue(hero.waiting)
    }

    @Test fun aScreenMadeAgainIsNotOpenedAgain() {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        answer("a")
        answer("b")
        hero.turn(1)
        hero.remake()
        hero.open()
        assertTrue(hero.byHand)
        hero.open()
        assertFalse(hero.byHand)
    }

    @Test fun afterTwoRoundsWithNobodyThereThePagesWaitForSomebody() = runBlocking {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b", "c")
        listOf("a", "b", "c").forEach(::answer)
        repeat(5) { hero.advance() }
        assertFalse(hero.unattended)
        hero.stir()
        repeat(5) { hero.advance() }
        assertFalse("a key press starts the count over", hero.unattended)
        hero.advance()
        assertTrue(hero.unattended)
        hero.stir()
        assertFalse(hero.unattended)
    }

    @Test fun onlyTheOpenPageAndTheOneToComeKeepTheirPicture() = runBlocking {
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b", "c", "d")
        listOf("a", "b", "c", "d").forEach(::answer)
        assertEquals(setOf("a", "b"), inMemory)
        hero.advance()
        assertEquals(setOf("b", "c"), inMemory)
        hero.turn(1)
        assertEquals(setOf("c", "d"), inMemory)
        // The way back.
        hero.turn(-1)
        assertEquals("b", hero.url)
        assertEquals(setOf("b", "a"), inMemory)
        // From the first page it goes on forward: a remote leaves the hero there.
        hero.turn(-1)
        assertEquals(setOf("a", "b"), inMemory)
    }

    @Test fun aPageWhosePictureDoesNotComeIsNotTurnedTo() = runBlocking {
        late += "b"
        val hero = hero()
        hero.open()
        hero.show("A", "a", "b")
        listOf("a", "b").forEach(::answer)
        hero.advance()
        assertEquals("a", hero.url)
        late.clear()
        hero.advance()
        assertEquals("b", hero.url)
    }
}
