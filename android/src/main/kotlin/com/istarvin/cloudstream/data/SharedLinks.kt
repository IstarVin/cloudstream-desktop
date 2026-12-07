package com.istarvin.cloudstream.data

import desktop.api.ProviderDto
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Turns a link shared to the app into the provider that handles its site. Mirrors the browser extension's matching
 * (`extension/src/lib/match.ts`): the page's host, or its nearest parent domain, against the providers' `mainUrl` hosts.
 */
object SharedLinks {
    private val url = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** The first http(s) link in shared text (a share often carries a title around the URL), without trailing punctuation. */
    fun extractUrl(text: String?): String? {
        val raw = url.find(text.orEmpty())?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}') ?: return null
        return raw.takeIf { it.toHttpUrlOrNull() != null }
    }

    /** A site's host for matching: lowercased, without a trailing dot or a leading `www.`; null for anything but http(s). */
    fun hostOf(link: String): String? {
        val host = link.trim().toHttpUrlOrNull()?.host?.removeSuffix(".")?.removePrefix("www.") ?: return null
        return host.takeIf { it.isNotEmpty() }
    }

    /** Each provider site's host mapped to its provider. On a shared host the most recently installed wins; dev mode (no install time) ranks last. */
    fun hostMap(providers: List<ProviderDto>): Map<String, ProviderDto> {
        val map = HashMap<String, ProviderDto>()
        for (p in providers) {
            val host = hostOf(p.mainUrl) ?: continue
            val current = map[host]
            if (current == null || (p.installedAt ?: Long.MIN_VALUE) > (current.installedAt ?: Long.MIN_VALUE)) map[host] = p
        }
        return map
    }

    /** The provider for a page URL: its host, or the nearest parent domain that is a provider host (never a bare TLD). */
    fun findProvider(providers: List<ProviderDto>, link: String): ProviderDto? {
        val map = hostMap(providers)
        var host = hostOf(link)
        while (host != null) {
            map[host]?.let { return it }
            val dot = host.indexOf('.')
            host = if (dot < 0) null else host.substring(dot + 1)
            if (host != null && !host.contains('.')) break
        }
        return null
    }
}
