package com.monostr.nostr.model

import java.text.Normalizer
import java.util.Locale

/** Matching of muted words and phrases against note text. */
object MutedWords {
    const val MAX_LENGTH = 50
    const val MAX_ENTRIES = 100

    // \s alone is ASCII only: a phrase written with a no-break or an ideographic space must hit too
    private val whitespace = Regex("[\\s\\p{Z}]+")

    // Scripts written without spaces: a word boundary means nothing there, so any substring hit counts.
    private val unspacedScripts = setOf(
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI,
    )

    private fun fold(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFC)
            .trim()
            .replace(whitespace, " ")
            .lowercase(Locale.ROOT)

    /** Canonical spelling of a new entry, or null when it is empty or longer than [MAX_LENGTH] characters. */
    fun normalize(raw: String): String? {
        val folded = fold(raw)
        if (folded.isEmpty() || folded.codePointCount(0, folded.length) > MAX_LENGTH) return null
        return folded
    }

    /** Builds a matcher for [words]; entries are folded once here, not per note. */
    fun matcher(words: List<String>): Matcher = Matcher(words)

    /** Checks note text against a fixed list of entries. */
    class Matcher internal constructor(words: List<String>) {
        /** An entry as stored, its folded form and whether it is written in a script without spaces (checked once here, not per note). */
        private class Entry(val stored: String, val needle: String, val unspaced: Boolean)

        // Foreign lists (other clients) may hold over-long entries; they are matched, not refused.
        private val entries: List<Entry> = words.mapNotNull { stored ->
            fold(stored).takeIf { it.isNotEmpty() }?.let { f ->
                Entry(stored, f, f.codePoints().anyMatch { Character.UnicodeScript.of(it) in unspacedScripts })
            }
        }

        /** True when there is nothing to match, so callers can skip the text work. */
        val empty: Boolean get() = entries.isEmpty()

        /** The first entry of the list (as stored) that occurs in [text], or null. */
        fun hit(text: String): String? {
            if (entries.isEmpty()) return null
            val haystack = fold(text)
            return entries.firstOrNull { occurs(haystack, it.needle, it.unspaced) }?.stored
        }

        private fun occurs(haystack: String, needle: String, unspaced: Boolean): Boolean {
            var from = 0
            while (true) {
                val at = haystack.indexOf(needle, from)
                if (at < 0) return false
                if (unspaced) return true
                val end = at + needle.length
                val before = at == 0 || !Character.isLetterOrDigit(haystack.codePointBefore(at))
                val after = end >= haystack.length || !Character.isLetterOrDigit(haystack.codePointAt(end))
                if (before && after) return true
                from = at + 1
            }
        }
    }
}
