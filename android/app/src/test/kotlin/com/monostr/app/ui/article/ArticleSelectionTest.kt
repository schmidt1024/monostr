package com.monostr.app.ui.article

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.monostr.app.translate.ArticleTranslationUi
import com.monostr.app.translate.TranslationState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArticleSelectionTest {
    @Test fun piecesAreTrimmedBlankOnesDroppedAndJoinedWithOneLineBreak() {
        val texts = listOf(AnnotatedString("  first part "), AnnotatedString("   "), AnnotatedString(""), AnnotatedString("\nsecond\n"))
        assertEquals("first part\nsecond", selectionPassage(texts))
    }

    @Test fun styledTextGivesPlainText() {
        val styled = buildAnnotatedString {
            append("some ")
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("bold") }
            pushStringAnnotation("url", "https://example.com")
            append(" link")
            pop()
        }
        assertEquals("some bold link", selectionPassage(listOf(styled)))
    }

    @Test fun nothingSelectedIsEmpty() {
        assertEquals("", selectionPassage(emptyList()))
    }

    @Test fun selectionPassageJoinsPiecesWithOneLineBreakAndDropsBlanks() {
        assertEquals("a\nb", selectionPassage(listOf(AnnotatedString("a"), AnnotatedString(" "), AnnotatedString("b"))))
    }

    @Test fun quoteIsOfferedOnTheOriginalAndNotWhileATranslationShows() {
        val three = List(3) { MdBlock.Paragraph(MdText("x", emptyList())) }
        val shown = TranslationState.Shown("de", "host")
        val original = TranslationState.Original("de", "host")
        assertFalse(quoteOffered(ArticleTranslationUi(row = shown, blocks = three), 3))
        assertTrue(quoteOffered(ArticleTranslationUi(row = original, blocks = three), 3))
        assertTrue(quoteOffered(ArticleTranslationUi(row = shown, blocks = three.take(2)), 3))
        assertTrue(quoteOffered(ArticleTranslationUi(), 3))
    }
}
