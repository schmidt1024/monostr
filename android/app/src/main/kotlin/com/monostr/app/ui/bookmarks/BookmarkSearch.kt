package com.monostr.app.ui.bookmarks

/**
 * Pure matcher for the search field in Bookmarks. A row matches when every
 * word of the query occurs, case-insensitively, in the row's text.
 */
object BookmarkSearch {
    /** Whitespace of every kind, including no-break and ideographic spaces. */
    private val spaces = Regex("[\\s\\p{Z}]+")

    /** U+0307, left behind by lower-casing a dotted capital I (U+0130). */
    private const val COMBINING_DOT_ABOVE = "̇"

    /** Locale-independent lower-casing that folds the dotted capital I to a plain i. */
    private fun fold(text: String): String =
        text.lowercase().replace(COMBINING_DOT_ABOVE, "")

    /** The query's words, folded, split at any kind of space; empty parts dropped. */
    fun words(query: String): List<String> =
        fold(query).split(spaces).filter { it.isNotEmpty() }

    /**
     * The non-blank parts joined with a newline, so a word never matches
     * across two parts.
     */
    fun haystack(vararg parts: String?): String =
        fold(parts.filter { !it.isNullOrBlank() }.joinToString("\n"))

    /** True when [words] is empty or every word is contained in [haystack]. */
    fun matches(words: List<String>, haystack: String): Boolean =
        words.all { haystack.contains(it) }
}
