package com.istarvin.cloudstream.ui

import com.istarvin.cloudstream.data.ServerSettings
import desktop.api.LinkDto
import desktop.player.SourceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSourcesTest {
    private fun link(id: String, source: String, quality: Int = 1080, type: String = "VIDEO", drm: Boolean = false, playable: Boolean = true) =
        LinkDto(id, source, source, quality, "${quality}p", type, drm, playable, proxied = false, host = "")

    private val hiding = SourceProfile(2, sourcePriorities = mapOf("Bravo" to 50, "Hidden" to -100), hideNegativeSources = true)

    @Test fun onlyFilesAndHlsWithoutDrmCanBePicked() {
        val links = listOf(
            link("file", "Alpha"), link("hls", "Alpha", type = "M3U8"), link("dash", "Alpha", type = "DASH"), link("drm", "Alpha", type = "M3U8", drm = true),
            link("torrent", "Alpha", type = "TORRENT", playable = false), link("have", SourceProfile.DOWNLOADED_SOURCE),
        )
        assertEquals(setOf("file", "hls"), links.toDownload(SourceProfile()).map { it.id }.toSet())
    }

    @Test fun aHiddenLinkCanBePickedButIsNeverTheBest() {
        val hidden = link("hidden", "Hidden")
        val all = listOf(hidden, link("a", "Alpha"), link("b", "Bravo", 720)).toDownload(hiding)
        assertEquals(listOf("b", "a", "hidden"), all.map { it.id })
        assertEquals("b", hiding.bestDownload(all)?.id)
        assertNull(hiding.bestDownload(listOf(hidden)))
    }

    @Test fun downloadsAreRankedByTheirOwnProfile() {
        val settings = ServerSettings(sourceProfile = 1, downloadSourceProfile = 2, sourceProfiles = listOf(SourceProfile(1), hiding))
        assertEquals(1 to 2, settings.activeProfile.id to settings.downloadProfile.id)
        assertEquals(9, settings.copy(downloadSourceProfile = 9).downloadProfile.id)
    }
}
