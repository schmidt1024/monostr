package com.monostr.app.ui.article

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MarkdownEditsTest {
    private fun assertEdit(text: String, start: Int, end: Int, e: Edit) =
        assertEquals(Edit(text, start, end), e)

    @Test fun boldWrapsSelection() =
        assertEdit("a **bc** d", 4, 6, MarkdownEdits.bold("a bc d", 2, 4))

    @Test fun boldUnwrapsWhenMarkersSurroundSelection() =
        assertEdit("a bc d", 2, 4, MarkdownEdits.bold("a **bc** d", 4, 6))

    @Test fun boldUnwrapsWhenSelectionIncludesMarkers() =
        assertEdit("a bc d", 2, 4, MarkdownEdits.bold("a **bc** d", 2, 8))

    @Test fun boldEmptySelectionInsertsMarkers() =
        assertEdit("ab****cd", 4, 4, MarkdownEdits.bold("abcd", 2, 2))

    @Test fun italicWraps() =
        assertEdit("a *bc* d", 3, 5, MarkdownEdits.italic("a bc d", 2, 4))

    @Test fun italicUnwraps() =
        assertEdit("a bc d", 2, 4, MarkdownEdits.italic("a *bc* d", 3, 5))

    @Test fun italicEmptySelection() =
        assertEdit("**", 1, 1, MarkdownEdits.italic("", 0, 0))

    @Test fun italicInsideBoldIsNotUnwrapped() =
        assertEdit("***bc***", 3, 5, MarkdownEdits.italic("**bc**", 2, 4))

    @Test fun italicOnSelectionIncludingBoldKeepsBold() =
        assertEdit("***bc***", 1, 7, MarkdownEdits.italic("**bc**", 0, 6))

    @Test fun italicOnTwoStarsLosesNothing() =
        assertEdit("****", 1, 3, MarkdownEdits.italic("**", 0, 2))

    @Test fun boldOnTwoStarsLosesNothing() =
        assertEdit("******", 2, 4, MarkdownEdits.bold("**", 0, 2))

    @Test fun boldAfterEmojiKeepsIndicesValid() =
        assertEdit("😀 **hi**", 5, 7, MarkdownEdits.bold("😀 hi", 3, 5))

    @Test fun indexInsidePairIsSnappedNotCut() =
        // end 1 sits inside the pair: snapped outward so the whole emoji is wrapped
        assertEdit("**😀**x", 2, 4, MarkdownEdits.bold("😀x", 0, 1))

    @Test fun outOfRangeAndReversedIndicesDoNotThrow() =
        assertEdit("**ab**", 2, 4, MarkdownEdits.bold("ab", 99, -5))

    @Test fun headingAddsPrefixToCursorLine() =
        assertEdit("a\n## b\nc", 5, 5, MarkdownEdits.heading("a\nb\nc", 2, 2))

    @Test fun headingTogglesOff() =
        assertEdit("a\nb\nc", 2, 3, MarkdownEdits.heading("a\n## b\nc", 5, 6))

    @Test fun headingOnlyFirstTouchedLine() =
        assertEdit("## a\nb", 3, 6, MarkdownEdits.heading("a\nb", 0, 3))

    @Test fun quoteMultiLineAdds() =
        assertEdit("> a\n> b\nc", 2, 7, MarkdownEdits.quote("a\nb\nc", 0, 3))

    @Test fun quoteRemovesWhenAllHavePrefix() =
        assertEdit("a\nb\nc", 0, 3, MarkdownEdits.quote("> a\n> b\nc", 0, 7))

    @Test fun quoteAddsToAllWhenOnlySomeHavePrefix() =
        assertEdit("> > a\n> b", 2, 9, MarkdownEdits.quote("> a\nb", 0, 5))

    @Test fun listMultiLineAdds() =
        assertEdit("- a\n- b", 2, 7, MarkdownEdits.list("a\nb", 0, 3))

    @Test fun listRemoves() =
        assertEdit("a\nb", 0, 3, MarkdownEdits.list("- a\n- b", 0, 7))

    @Test fun listCursorAtLineStartMovesAfterPrefix() =
        assertEdit("a\n- b", 4, 4, MarkdownEdits.list("a\nb", 2, 2))

    @Test fun selectionEndingAfterNewlineDoesNotTouchNextLine() =
        assertEdit("- a\nb", 2, 4, MarkdownEdits.list("a\nb", 0, 2))

    @Test fun removingPrefixFromCursorInsidePrefixClampsToLineStart() =
        assertEdit("a", 0, 0, MarkdownEdits.list("- a", 1, 1))

    @Test fun listAfterEmojiLine() =
        assertEdit("😀\n- ab", 5, 6, MarkdownEdits.list("😀\nab", 3, 4))

    @Test fun linkWrapsSelectionAndSelectsUrl() =
        assertEdit("x [ab](https://) y", 7, 15, MarkdownEdits.link("x ab y", 2, 4))

    @Test fun linkEmptySelection() =
        assertEdit("[](https://)", 1, 1, MarkdownEdits.link("", 0, 0))

    @Test fun pictureAtLineStart() =
        assertEdit("![](u)\nabc", 7, 7, MarkdownEdits.picture("abc", 0, "u"))

    @Test fun pictureMidLine() =
        assertEdit("ab\n![](u)\ncd", 10, 10, MarkdownEdits.picture("abcd", 2, "u"))

    @Test fun pictureAtEndOfText() =
        assertEdit("ab\n![](u)\n", 10, 10, MarkdownEdits.picture("ab", 2, "u"))

    @Test fun pictureAfterNewlineNeedsNoExtraNewline() =
        assertEdit("ab\n![](u)\n", 10, 10, MarkdownEdits.picture("ab\n", 3, "u"))
}
