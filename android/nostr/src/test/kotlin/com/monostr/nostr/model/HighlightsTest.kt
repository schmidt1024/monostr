package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Backlog 137: the shown url of a highlight's source and the one text a highlight hands the translator. */
class HighlightsTest {
    @Test
    fun `shownUrl keeps host and path only`() {
        assertEquals("ex.com/a/b", Highlights.shownUrl("https://ex.com/a/b/?q=1#x"))
        assertEquals("ex.com", Highlights.shownUrl("https://ex.com"))
    }

    @Test
    fun `shownUrl never falls back to the raw input`() {
        assertEquals("", Highlights.shownUrl("garbage"))
        assertEquals("", Highlights.shownUrl("https://"))
        assertEquals("", Highlights.shownUrl("https://ex.com/‮gnp.exe"))
        assertEquals("", Highlights.shownUrl("http://ex.com/a"))
    }

    @Test
    fun `a format character outside the BMP is no source, in the host or the path`() {
        for (cp in listOf(0xE0001, 0x1D173)) {
            val c = String(Character.toChars(cp))
            assertNull(Highlights.sourceUrl("https://ex.com/a${c}b"), "path U+%X".format(cp))
            assertNull(Highlights.sourceUrl("https://ex${c}.com/a"), "host U+%X".format(cp))
            assertEquals("", Highlights.shownUrl("https://ex.com/a${c}b"))
        }
        // a letter outside the BMP is no format character: the path keeps it
        assertEquals("https://ex.com/a𝐀", Highlights.sourceUrl("https://ex.com/a𝐀"))
    }

    @Test
    fun `a host that is only www or ends in a dot shows the host and path uncut, never an empty row`() {
        assertEquals("www./a", Highlights.shownUrl("https://www./a"))
        val long = "https://ex.com./" + "p".repeat(60)
        assertEquals("ex.com./" + "p".repeat(60), Highlights.shownUrl(long))
        assertEquals(long, Highlights.sourceUrl(long))
    }

    @Test
    fun `shownUrl hides a user part and shows the host in lower case`() {
        assertEquals("evil.example", Highlights.shownUrl("https://good.example@evil.example/"))
        assertEquals("ex.com/A", Highlights.shownUrl("https://EX.com/A"))
    }

    @Test
    fun `a long path is cut as in a note, the host never`() {
        assertEquals("a.example/" + "b".repeat(21) + "…", Highlights.shownUrl("https://a.example/" + "b".repeat(23)))
    }

    @Test
    fun `the translation input is comment, empty line, passage`() {
        assertEquals("a\nb\n\nc\nd", Highlights.translationInput(Highlight("c\n\nd", comment = "a\n\n\nb")))
        assertEquals("c\nd", Highlights.translationInput(Highlight("c\n\nd")))
    }

    @Test
    fun `a translation splits at the first empty line`() {
        assertEquals("A\nB" to "C\nD", Highlights.splitTranslation(Highlight("c\n\nd", comment = "a\nb"), "A\nB\n\nC\nD"))
    }

    @Test
    fun `a translation without the separator gives no split`() {
        assertNull(Highlights.splitTranslation(Highlight("c", comment = "a"), "A B C"))
        assertEquals(null to "A B C", Highlights.splitTranslation(Highlight("c"), "A B C"))
    }

    private fun note(content: String, display: String = content, highlight: Highlight? = null) = Note(
        id = "1".repeat(64), author = "a".repeat(64), content = content, createdAt = 1, kind = if (highlight != null) 9802 else 1,
        rootId = null, replyToId = null, repostOf = null, mentionedPubkeys = emptyList(), displayContent = display, highlight = highlight,
    )

    // a reply's preview, a muted conversation's line and «Copy text» are drawn without the source check: a highlight of a note
    // never gives its passage there (it may be a muted account's words), an article or web source does as the card does
    @Test
    fun `previewText of an article or web highlight is comment, empty line, passage`() {
        assertEquals("mine\n\ntheir words", note("their words", "mine", Highlight("their words", comment = "mine")).previewText)
        assertEquals("mine\n\ntheir words", note("their words", "mine", Highlight("their words", comment = "mine", url = "https://ex.com/a")).previewText)
    }

    @Test
    fun `previewText of an article or web highlight without a comment is the passage alone`() {
        assertEquals("their words", note("their words", "", Highlight("  their words \n")).previewText)
        // a blank comment adds no empty line
        assertEquals("their words", note("their words", "", Highlight("their words", comment = "  ")).previewText)
    }

    @Test
    fun `previewText of a highlight of a note is its comment alone, never the passage`() {
        val src = "c".repeat(64)
        assertEquals("mine", note("their words", "mine", Highlight("their words", comment = " mine ", sourceEvent = src)).previewText)
        assertEquals("", note("their words", "", Highlight("their words", sourceEvent = src)).previewText)
    }

    @Test
    fun `previewText of any other note is its display text`() {
        assertEquals("hello", note("hello https://x.org/a.jpg", display = "hello").previewText)
    }
}
