package com.monostr.app.ui

import com.monostr.app.ui.bookmarks.BookmarkSearch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BookmarkSearchTest {
    @Test fun everyWordMustOccur() {
        val h = BookmarkSearch.haystack("Monero is private money", "alice", "alice@example.com")
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("monero ALICE"), h))
        assertFalse(BookmarkSearch.matches(BookmarkSearch.words("monero bob"), h))
    }

    @Test fun aBlankQueryMatchesEverything() {
        assertTrue(BookmarkSearch.words(" \t\n ").isEmpty())
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("  "), ""))
    }

    @Test fun otherScriptsAndAccents() {
        val h = BookmarkSearch.haystack("Привет мир 🌍", "İstanbul GRÜSSE")
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("привет"), h))
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("🌍"), h))
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("grüsse"), h))
    }

    @Test fun theSameUnderATurkishLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertTrue(BookmarkSearch.matches(BookmarkSearch.words("TITLE"), BookmarkSearch.haystack("title")))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test fun aWordDoesNotMatchAcrossTwoParts() {
        assertFalse(BookmarkSearch.matches(BookmarkSearch.words("moneyalice"), BookmarkSearch.haystack("money", "alice")))
    }

    @Test fun nullAndBlankPartsAreLeftOut() {
        assertEquals("a\nb", BookmarkSearch.haystack("A", null, "  ", "b"))
    }

    @Test fun noBreakAndWideSpacesSeparateWords() {
        assertTrue(BookmarkSearch.words("  　 ").isEmpty())
        assertTrue(BookmarkSearch.words(" ").isEmpty())
        assertEquals(listOf("monero", "alice"), BookmarkSearch.words("monero alice"))
        assertEquals(listOf("monero", "alice"), BookmarkSearch.words("monero alice"))
    }

    @Test fun tabsAndNewlinesSeparateWords() {
        assertEquals(listOf("a", "b", "c"), BookmarkSearch.words("a\tb\nc"))
    }

    @Test fun aDottedCapitalIIsFoundByAPlainI() {
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("istanbul"), BookmarkSearch.haystack("İstanbul")))
        assertTrue(BookmarkSearch.matches(BookmarkSearch.words("İSTANBUL"), BookmarkSearch.haystack("istanbul")))
    }

    @Test fun aVeryLongQueryOnlyFindsNothing() {
        assertFalse(BookmarkSearch.matches(BookmarkSearch.words("x".repeat(10_000)), BookmarkSearch.haystack("short")))
    }
}
