package com.monostr.nostr.model

import kotlinx.serialization.Serializable
import java.net.URI

/** Backlog 137: a NIP-84 highlight (kind 9802) as a [Note] carries it; an article or event source sits in [Note.addressRef] or [Note.quotedId]. */
@Serializable
data class Highlight(
    /** The event's content, trimmed; never parsed. */
    val passage: String,
    /** NIP-84 `comment` tag, trimmed; null when absent or blank. */
    val comment: String? = null,
    /** The `r` source (https), set only when neither an article `a` nor an `e` is usable. */
    val url: String? = null,
    /**
     * The `a` coordinate's pubkey, the author hint of the `e` tag that became the source and every lower-case hex `p` tag
     * without the `mention` marker (NIP-84: someone named in the comment), distinct: for hiding only, never shown.
     */
    val sourceAuthors: List<String> = emptyList(),
    /**
     * The id of the `e` source, set whatever the note was decoded for: a quote card's inner highlight has no [Note.quotedId],
     * yet its passage waits until this event is known not to be by a muted account.
     */
    val sourceEvent: String? = null,
)

object Highlights {
    /**
     * Host and path of [url]: no scheme, query, fragment or trailing slash ("https://ex.com/a/b/?q=1#x" → "ex.com/a/b"). Read
     * from the same parse as [sourceUrl] and drawn by the note's own rules ([LinkDisplay.shownUrl]: punycode host, no "www.",
     * a long path cut, the host never), with the host in lower case, a port kept and a user part never shown. "" for a url that
     * is no usable source: never the raw input, the card then draws no url row.
     */
    fun shownUrl(url: String): String {
        val uri = parsed(url) ?: return ""
        // the raw path: a decoded one could show characters the link does not visibly carry; a note keeps a trailing slash after a path, this row does not
        return LinkDisplay.shownUrl(uri.host + port(uri) + uri.rawPath.orEmpty().trimEnd('/'))
    }

    /**
     * The url a highlight's `r` source opens, or null when it may not be one: not `https://`, a control, format (bidi,
     * zero-width) or space character anywhere, no parse, or no ASCII host. The host is in punycode and lower case and a user
     * part is dropped, so what [shownUrl] shows is where it goes.
     */
    fun sourceUrl(raw: String): String? = parsed(raw)?.toString()

    private fun parsed(raw: String): URI? {
        if (!raw.startsWith(HTTPS) || raw.codePoints().anyMatch(::hidden)) return null
        // the note text's own punycode step, so a look-alike host reads as it does in a note
        val uri = runCatching { URI(HTTPS + LinkDisplay.asciiHost(raw.substring(HTTPS.length))) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotEmpty() && it.all { c -> c.code < 128 } }?.lowercase() ?: return null
        val rebuilt = HTTPS + host + port(uri) + uri.rawPath.orEmpty() +
            uri.rawQuery?.let { "?$it" }.orEmpty() + uri.rawFragment?.let { "#$it" }.orEmpty()
        return runCatching { URI(rebuilt) }.getOrNull()?.takeIf { it.host == host }
    }

    private fun port(uri: URI): String = if (uri.port >= 0) ":${uri.port}" else ""

    /**
     * Code points that make a url read other than it goes: java.net.URI lets format characters (U+202E, U+200B) pass in a path.
     * Judged per code point: a format character outside the BMP (U+E0001) would otherwise be two surrogate chars that pass.
     */
    private fun hidden(cp: Int): Boolean {
        val type = Character.getType(cp)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() || Character.isWhitespace(cp) || Character.isSpaceChar(cp)
    }

    private const val HTTPS = "https://"

    /** What the translator gets: comment with runs of blank lines folded to one "\n", then "\n\n", then the passage folded the same way; the passage alone without a comment. */
    fun translationInput(h: Highlight): String {
        val passage = folded(h.passage)
        return h.comment?.let { folded(it) + SEPARATOR + passage } ?: passage
    }

    /** (comment, passage) of a translated [translationInput]: split at the first "\n\n"; without a comment (null, whole text). Null when a comment exists and [translated] has no "\n\n". */
    fun splitTranslation(h: Highlight, translated: String): Pair<String?, String>? {
        if (h.comment == null) return null to translated
        val at = translated.indexOf(SEPARATOR).takeIf { it >= 0 } ?: return null
        return translated.substring(0, at) to translated.substring(at + SEPARATOR.length)
    }

    // folding leaves the one empty line between comment and passage as the only "\n\n", so the translation splits there
    private fun folded(text: String): String = text.lines().filter { it.isNotBlank() }.joinToString("\n")

    private const val SEPARATOR = "\n\n"

    /** A highlight as plain text: comment, empty line, passage; whichever exist, trimmed. */
    fun plainText(h: Highlight): String =
        listOfNotNull(h.comment, h.passage).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(SEPARATOR)

    /**
     * What a highlight gives where its source is not checked (a reply's preview, a muted conversation's line, «Copy text»):
     * a highlight of a note ([Highlight.sourceEvent]) gives its comment alone, "" without one, since its passage may be a
     * muted account's words; an article or web highlight gives [plainText], as its card shows it.
     */
    fun previewText(h: Highlight): String = if (h.sourceEvent != null) h.comment?.trim().orEmpty() else plainText(h)
}
