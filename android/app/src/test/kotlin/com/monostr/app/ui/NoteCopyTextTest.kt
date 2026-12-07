package com.monostr.app.ui

import com.monostr.app.ui.common.SourceCheck
import com.monostr.app.ui.common.noteCopyText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Owner decision (backlog 137): «Copy text» copies what the card shows. */
class NoteCopyTextTest {
    private val source = "5".repeat(64)
    private fun ofNote(comment: String?) = mappedHighlight(
        "their words", listOfNotNull(listOf("e", source), comment?.let { listOf("comment", it) }),
    )
    private fun ofArticle(comment: String?) = mappedHighlight(
        "their words", listOfNotNull(listOf("a", "30023:${"b".repeat(64)}:slug"), comment?.let { listOf("comment", it) }),
    )

    @Test
    fun `a note is copied as written`() {
        assertEquals("note 1", noteCopyText(note('1'), null))
    }

    @Test
    fun `a highlight of a note whose passage shows copies comment, empty line, passage`() {
        assertEquals("mine\n\ntheir words", noteCopyText(ofNote("mine"), SourceCheck.CLEAR))
    }

    @Test
    fun `a held back or muted passage leaves the comment alone`() {
        assertEquals("mine", noteCopyText(ofNote("mine"), SourceCheck.UNKNOWN))
        assertEquals("mine", noteCopyText(ofNote("mine"), SourceCheck.MUTED))
        // and nothing at all without a comment: the menu hides the item
        assertEquals("", noteCopyText(ofNote(null), SourceCheck.UNKNOWN))
        assertEquals("", noteCopyText(ofNote(null), SourceCheck.MUTED))
    }

    @Test
    fun `a highlight of a note without the card's check copies the comment alone`() {
        val h = ofNote("mine")
        assertEquals(source, h.quotedId)
        assertEquals("mine", noteCopyText(h, null))
    }

    @Test
    fun `an article highlight always copies comment and passage`() {
        assertEquals("mine\n\ntheir words", noteCopyText(ofArticle("mine"), null))
        assertEquals("their words", noteCopyText(ofArticle(null), null))
    }
}
