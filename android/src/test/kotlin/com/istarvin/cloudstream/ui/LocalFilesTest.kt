package com.istarvin.cloudstream.ui

import com.istarvin.cloudstream.data.json
import desktop.api.LocalFolderDto
import desktop.api.LocalLibraryDto
import desktop.api.LocalMatchDto
import desktop.api.LocalPlaceDto
import desktop.api.LocalTitleDto
import desktop.api.LocalTmdbDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFilesTest {
    private fun folder(id: Long = 1, error: String? = null) = LocalFolderDto(id, "/media/a", "A", "auto", onHome = true, sort = "added", wide = false, titles = 3, scannedAt = 1, error = error)
    private fun library(vararg folders: LocalFolderDto, scanning: Boolean = false, unsure: Int = 0) = LocalLibraryDto(folders.toList(), scanning, LocalTmdbDto("builtin", unsure = unsure))

    @Test
    fun theListSaysHowTheLibraryIs() {
        assertEquals("Not available on this server", localSummary(null).text)
        assertEquals("No folders yet", localSummary(library()).text)
        assertEquals("1 folder", localSummary(library(folder())).text)
        assertEquals("2 folders · 4 to check", localSummary(library(folder(), folder(2), unsure = 4)).text)
        assertEquals("1 folder · Reading", localSummary(library(folder(), scanning = true, unsure = 4)).text)
        assertEquals(Summary("1 folder can't be read", Tone.Warning), localSummary(library(folder(), folder(2, error = "Away"))))
    }

    @Test
    fun homeIsLoadedAgainForWhatIsNewAndNotForEachTitleLookedUp() {
        val seen = LocalChanges()
        val first = library(folder()).copy(version = 1)
        assertFalse(seen.isNew(first))
        assertFalse(seen.isNew(first))
        // One film came and another one went, so there are as many as before.
        assertFalse(seen.isNew(first.copy(version = 2, scanning = true)))
        assertTrue(seen.isNew(first.copy(version = 2)))
        assertFalse(seen.isNew(first.copy(version = 2)))

        val more = library(folder().copy(titles = 9)).copy(version = 3)
        val looking = more.copy(tmdb = more.tmdb.copy(left = 5))
        assertTrue(seen.isNew(looking))
        assertFalse(seen.isNew(looking.copy(version = 4)))
        assertTrue(seen.isNew(more.copy(version = 5)))
    }

    @Test
    fun aPartOfThePageLeadsBackToIt() {
        val page = SettingsPlace(SettingsPage.Local)
        assertEquals(page, page.copy(part = LocalPart.folder(7)).parent)
        assertEquals(page.copy(part = "check"), SettingsPlace.of(SettingsRoute("local", part = "check")))
        assertEquals(7L, LocalPart.folderIn(LocalPart.folder(7)))
        assertNull(LocalPart.folderIn(LocalPart.CHECK))
        assertNull(LocalPart.folderIn(LocalPart.find("folder:7")))
        assertEquals("Tom & Jerry: 100%", LocalPart.nameIn(LocalPart.find("Tom & Jerry: 100%")))
        assertEquals("", LocalPart.nameIn(LocalPart.ALL))
    }

    @Test
    fun foldersMoveWithinTheirList() {
        val ids = listOf(1L, 2L, 3L)
        assertEquals(listOf(2L, 1L, 3L), ids.moved(0, 1))
        assertEquals(listOf(1L, 3L, 2L), ids.moved(2, -1))
        assertEquals(ids, ids.moved(0, -1))
        assertEquals(ids, ids.moved(2, 1))
        assertEquals(ids, ids.moved(-1, 1))
    }

    @Test
    fun titlesAreFoundByEveryNameTheyHave() {
        val film = LocalTitleDto(1, "Amelie", 2001, show = false, "French/Amelie.mkv", "auto", LocalMatchDto(194, "Le Fabuleux Destin d'Amélie Poulain", 2001))
        val show = LocalTitleDto(2, "Dark", null, show = true, "Dark/S01E01.mkv", "unsure")
        val all = listOf(film, show)
        assertEquals(all, findTitles(all, " "))
        assertEquals(listOf(film), findTitles(all, "amélie p"))
        assertEquals(listOf(film), findTitles(all, "french/"))
        assertEquals(listOf(show), findTitles(all, "DARK"))
        assertEquals(emptyList<LocalTitleDto>(), findTitles(all, "zzz"))
        assertEquals("Le Fabuleux Destin d'Amélie Poulain (2001)", takenFor(film))
        assertEquals("No match", takenFor(show))
        assertEquals("Not on TMDB", takenFor(show.copy(match = "none")))
    }

    @Test
    fun aLanguageThatIsNotAmongTheUsualOnesCanStillBeSet() {
        assertTrue("is-IS" in languageOptions("is-IS"))
        assertEquals(1, languageOptions("en-US").count { it == "en-US" })
        assertEquals("German (Germany)", languageName("de-DE"))
    }

    /** The server leaves out what is null. */
    @Test
    fun whereToStartLookingHasNoLocation() {
        val place = json.decodeFromString<LocalPlaceDto>("""{"folders":[{"name":"media","location":"/media"}]}""")
        assertNull(place.location)
        assertNull(place.parent)
        assertEquals("films", folderName("/media/films/"))
        assertEquals("Films", folderName("D:\\Films"))
    }
}
