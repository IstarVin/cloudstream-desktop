package com.istarvin.cloudstream.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A one-time sign-in link from the server's log: `<origin>/#claim=<64 hex>`. */
data class ClaimLink(val origin: String, val code: String)

object DeviceLinks {
    private val claimCode = Regex("[0-9a-fA-F]{64}")
    private val userCode = Regex("[A-Za-z0-9]{6}")

    /** Parses a pasted or scanned claim link; anything else (credentials, a path, extra fragment) is rejected. */
    fun parseClaimLink(text: String): ClaimLink? {
        val url = text.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedPath != "/" || url.query != null) return null
        val fragment = url.fragment ?: return null
        if (!fragment.startsWith("claim=")) return null
        val code = fragment.removePrefix("claim=").takeIf { claimCode.matches(it) } ?: return null
        val origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
        return ClaimLink(origin, code.lowercase())
    }

    /**
     * The user code from a scanned `/activate?code=ABC123` link. The host isn't compared with the paired server's: the
     * link carries whatever address the other device used (an IP where this phone uses a hostname, or the reverse), and
     * the code is only looked up on the paired server, whose Approve step shows who is asking.
     */
    fun activateCode(text: String): String? {
        val url = text.trim().toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (url.encodedPath != "/activate") return null
        return url.queryParameter("code")?.takeIf { userCode.matches(it) }?.uppercase()
    }
}
