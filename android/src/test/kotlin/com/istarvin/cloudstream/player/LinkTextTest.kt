package com.istarvin.cloudstream.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** All but the last are the cases of web/src/lib/link-text.test.ts. */
class LinkTextTest {
    @Test fun namesStreamTypesInPlainWords() {
        assertEquals(
            listOf("HLS", "Direct file", "DASH", "Torrent", "Torrent", "OTHER"),
            listOf("M3U8", "VIDEO", "DASH", "TORRENT", "MAGNET", "OTHER").map(::streamType),
        )
    }

    @Test fun wordsASourcesRecordSoItStandsOnItsOwn() {
        assertEquals("Not tried yet", recordText(0, 0))
        assertEquals("Worked 1 of 1 times", recordText(1, 0))
        assertEquals("Worked 2 of 5 times", recordText(2, 3))
    }

    @Test fun labelsALinkByWhatItsNameAddsToTheSource() {
        assertEquals(
            listOf("", "Sub", "H.265 · 8.4 GB", "Dub", "VidCloud", "Server 1"),
            listOf("Vid", "Vid Sub", "Vid · H.265 · 8.4 GB", "Vid - Dub", "VidCloud", "Server 1").map { linkLabel("Vid", it) },
        )
    }

    @Test fun usesTheSingularForOne() {
        assertEquals(listOf("1 link", "0 sources", "4 sources"), listOf(count(1, "link"), count(0, "source"), count(4, "source")))
    }

    @Test fun tracksAreNeverBlank() {
        assertEquals("Audio 1", trackName(null, null, 1))
        assertEquals("Audio 2", trackName("  ", "und", 2))
        assertEquals("Subtitle 1", trackName("", "", 1, "Subtitle"))
        assertEquals("Director", trackName("Director", null, 1))
        assertEquals("not a tag", trackName(null, "not a tag", 1))
    }

    @Test fun tracksNameTheirLanguageOnce() {
        assertEquals("English", trackName(null, "en", 1))
        assertEquals("English", trackName("en", "en", 1))
        assertEquals("Japanese · Commentary", trackName("Commentary", "ja", 1))
        assertEquals("English 5.1", trackName("English 5.1", "en", 1))
    }

    @Test fun tracksTellALanguagesVariantsApart() {
        assertEquals("Spanish (Latin America)", trackName(null, "es-419", 1))
        assertEquals("Spanish (Spain)", trackName("Spanish", "es-ES", 1))
        assertEquals("English [SDH]", trackName("English [SDH]", "en-US", 1))
    }

    @Test fun audioDetailSkipsCodecIds() {
        assertEquals("Stereo", audioDetail("audio/mp4a-latm", 2))
        assertEquals("5.1 · Dolby Digital", audioDetail("audio/eac3", 6))
        assertEquals("Stereo · Dolby Atmos", audioDetail("audio/eac3-joc", 2))
        assertEquals("Stereo · Dolby AC-4", audioDetail("audio/ac4", 2))
        assertEquals("Mono", audioDetail(null, 1))
        assertNull(audioDetail("audio/opus", -1))
    }
}
