package com.monostr.app.ui.article

import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.NostrRefs
import com.monostr.nostr.repo.sourceHints

/** The reader's «Quote» of a selected passage: the note's start text and the link's relay hints (spec 2026-12-06 highlights, part 2). */
internal object ArticleQuote {
    const val MAX_PASSAGE = 1000

    // the references the app acts on in note text (NoteLinks, NoteQuote, NoteAddress, MentionTags), matched the way they match them
    private val REFERENCE = Regex(NostrRefs.pattern("npub1|nprofile1|note1|nevent1|naddr1")) // regex
    private val NOSTR_PREFIX = Regex("^nostr:", RegexOption.IGNORE_CASE) // regex

    /** "\n\n" + "> " before each non-blank line of [passage] (trimmed, cut to MAX_PASSAGE code points plus "…" when longer) + "\n\n" + "nostr:" + [naddr]. */
    fun prefill(passage: String, naddr: String): String {
        val text = passage.trim()
        val link = "nostr:$naddr"
        if (text.isEmpty()) return "\n\n$link"
        val cut = text.codePointCount(0, text.length) > MAX_PASSAGE
        // offsetByCodePoints lands on a code point boundary, so a surrogate pair is never split
        val kept = if (cut) text.substring(0, text.offsetByCodePoints(0, MAX_PASSAGE)) else text
        // cut first, so the limit is the passage as selected; the references are changed after
        val lines = kept.lines().filter { it.isNotBlank() }.map { defuse(it) }
        val quoted = lines.mapIndexed { i, line -> "> " + line + if (cut && i == lines.lastIndex) "…" else "" }
        return "\n\n" + quoted.joinToString("\n") + "\n\n" + link
    }

    /**
     * A quote is someone else's words: no `p` tag, mention, quote or card may come from it. `nostr:` goes and a `~` stands before the bare
     * bech32, which a bare reference needs not to follow (see NostrRefs); the text stays readable.
     */
    private fun defuse(line: String): String = REFERENCE.replace(line) { "~" + it.value.replace(NOSTR_PREFIX, "") }

    /**
     * [article] with the relays of the link the reader was opened with ([opened]) through [sourceHints]; none when ![allowForeign] (a relay
     * named only in a message must not leak into a public note) or when [opened] names another event (its hints belong to that one).
     */
    fun ref(article: AddressRef, opened: AddressRef, allowForeign: Boolean): AddressRef {
        val same = opened.kind == article.kind && opened.pubkey == article.pubkey && opened.identifier == article.identifier
        return article.copy(relays = if (allowForeign && same) sourceHints(opened.relays) else emptyList())
    }
}
