package com.monostr.nostr.model

/**
 * How a link reads in a note (moved here from the app's `NoteLinks` for backlog 137, unchanged), so a highlight's source url
 * reads by the very same rules.
 */
object LinkDisplay {
    /**
     * How a link reads (user 2026-10-11, like X): no scheme, no "www.", no slash that only ends the
     * host; longer than [MAX_SHOWN] the path is cut with "…" (user 2026-10-19: no links over several
     * lines). The host is never cut, it decides where the link goes; a link with a user part
     * ("paypal.com@evil.example") is never cut at all. A tap still opens the full URL. A host that is empty or ends in "."
     * once "www." is gone ("https://www./x", "https://ex.com./x") reads as the full [url], uncut: shortened it would show
     * nothing or a host other than the one the link names.
     */
    fun shownUrl(url: String): String {
        val bare = asciiHost(url.replaceFirst(SCHEME, "")).removePrefix("www.")
        if (!readableHost(bare)) return url
        val shown = if (bare.indexOf('/') == bare.length - 1) bare.dropLast(1) else bare
        if (shown.length <= MAX_SHOWN) return shown
        val hostEnd = shown.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) shown.length else it }
        if ('@' in shown.substring(0, hostEnd)) return shown
        if (hostEnd == shown.length) return shown
        val budget = MAX_SHOWN - 1 - hostEnd
        return if (budget <= 1) shown.substring(0, hostEnd + 1) + "…" else shown.take(hostEnd + budget) + "…"
    }

    const val MAX_SHOWN = 32

    /** Whether the host of [bare] (no scheme, no "www.") is not empty and does not end in "."; a user part and a port are not the host. */
    private fun readableHost(bare: String): Boolean {
        val end = bare.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) bare.length else it }
        val hostPort = bare.substring(0, end).substringAfterLast('@')
        // an IPv6 literal carries colons of its own
        val host = if (hostPort.startsWith("[")) hostPort.substringBefore(']') else hostPort.substringBefore(':')
        return host.isNotEmpty() && !host.endsWith('.')
    }

    /**
     * A host with non-ASCII letters in its punycode form, as browsers show it: "pаypal.com" with a Cyrillic "а" must not
     * read as paypal.com. Left as it is when it cannot be converted.
     */
    internal fun asciiHost(bare: String): String {
        val end = bare.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) bare.length else it }
        val authority = bare.substring(0, end)
        if (authority.all { it.code < 128 }) return bare
        val at = authority.lastIndexOf('@')
        val hostPort = authority.substring(at + 1)
        val colon = hostPort.lastIndexOf(':').takeIf { it > 0 && hostPort.substring(it + 1).all(Char::isDigit) } ?: hostPort.length
        val ascii = runCatching { java.net.IDN.toASCII(hostPort.substring(0, colon), java.net.IDN.ALLOW_UNASSIGNED) }.getOrNull() ?: return bare
        return authority.substring(0, at + 1) + ascii + hostPort.substring(colon) + bare.substring(end)
    }

    private val SCHEME = Regex("^https?://", RegexOption.IGNORE_CASE) // regex
}
