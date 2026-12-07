package com.istarvin.cloudstream.data

import desktop.api.ProviderDto
import org.junit.Assert.*
import org.junit.Test

class SharedLinksTest {
    private fun provider(name: String, mainUrl: String, installedAt: Long? = null) =
        ProviderDto(name, name, mainUrl, "en", listOf("Movie"), false, true, null, installedAt)

    @Test fun extractsTheLinkFromSharedText() {
        assertEquals("https://site.example/watch/1", SharedLinks.extractUrl("https://site.example/watch/1"))
        assertEquals("https://site.example/a?b=1", SharedLinks.extractUrl("Check out Dune - https://site.example/a?b=1, it's great"))
        assertEquals("https://site.example/a", SharedLinks.extractUrl("(see https://site.example/a)."))
        assertNull(SharedLinks.extractUrl("no link here"))
        assertNull(SharedLinks.extractUrl(null))
        assertNull(SharedLinks.extractUrl("ftp://site.example/a"))
    }

    @Test fun hostIsNormalized() {
        assertEquals("site.example", SharedLinks.hostOf("https://WWW.Site.Example./x"))
        assertNull(SharedLinks.hostOf("ftp://site.example"))
        assertNull(SharedLinks.hostOf("not a url"))
    }

    @Test fun matchesHostWwwAndSubdomains() {
        val a = provider("A", "https://www.site.example")
        val list = listOf(a, provider("B", "https://other.example"))
        assertEquals("A", SharedLinks.findProvider(list, "https://site.example/title/1")?.name)
        assertEquals("A", SharedLinks.findProvider(list, "https://m.site.example/title/1")?.name)
        assertEquals("B", SharedLinks.findProvider(list, "https://other.example/")?.name)
        assertNull(SharedLinks.findProvider(list, "https://unrelated.example/"))
    }

    @Test fun neverMatchesABareTld() {
        assertNull(SharedLinks.findProvider(listOf(provider("A", "https://example")), "https://site.example/x"))
    }

    @Test fun newestInstallWinsOnASharedHost() {
        val older = provider("Old", "https://site.example", 1)
        val newer = provider("New", "https://site.example", 2)
        val dev = provider("Dev", "https://site.example", null)
        assertEquals("New", SharedLinks.findProvider(listOf(older, newer, dev), "https://site.example/x")?.name)
        assertEquals("New", SharedLinks.findProvider(listOf(dev, newer, older), "https://site.example/x")?.name)
        assertEquals("Old", SharedLinks.findProvider(listOf(dev, older), "https://site.example/x")?.name)
    }

    @Test fun providersWithoutAUsableSiteAreSkipped() {
        assertNull(SharedLinks.findProvider(listOf(provider("A", ""), provider("B", "not a url")), "https://site.example/"))
    }
}
