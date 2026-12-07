package com.monostr.app.ui.article

/** New text plus the new selection (UTF-16 indices, start <= end). */
data class Edit(val text: String, val start: Int, val end: Int)

/** Pure text edits behind the article editor's format bar. */
object MarkdownEdits {
    private const val URL_PLACEHOLDER = "https://"

    fun bold(text: String, start: Int, end: Int): Edit = wrap(text, start, end, "**")

    fun italic(text: String, start: Int, end: Int): Edit = wrap(text, start, end, "*")

    fun heading(text: String, start: Int, end: Int): Edit =
        linePrefix(text, start, end, "## ", firstLineOnly = true)

    fun quote(text: String, start: Int, end: Int): Edit =
        linePrefix(text, start, end, "> ", firstLineOnly = false)

    fun list(text: String, start: Int, end: Int): Edit =
        linePrefix(text, start, end, "- ", firstLineOnly = false)

    fun link(text: String, start: Int, end: Int): Edit {
        val (s, e) = range(text, start, end)
        val label = text.substring(s, e)
        val out = text.substring(0, s) + "[" + label + "](" + URL_PLACEHOLDER + ")" + text.substring(e)
        if (label.isEmpty()) return Edit(out, s + 1, s + 1)
        // Select the placeholder so typing replaces it.
        val urlStart = s + 1 + label.length + 2
        return Edit(out, urlStart, urlStart + URL_PLACEHOLDER.length)
    }

    fun picture(text: String, cursor: Int, url: String): Edit {
        val (c, _) = range(text, cursor, cursor)
        val before = if (c == 0 || text[c - 1] == '\n') "" else "\n"
        val insert = before + "![](" + url + ")\n"
        val after = c + insert.length
        return Edit(text.substring(0, c) + insert + text.substring(c), after, after)
    }

    // Clamp, order and move indices off the middle of a surrogate pair (start back, end forward).
    private fun range(text: String, a: Int, b: Int): Pair<Int, Int> {
        var s = minOf(a, b).coerceIn(0, text.length)
        var e = maxOf(a, b).coerceIn(0, text.length)
        if (s in 1 until text.length && text[s].isLowSurrogate() && text[s - 1].isHighSurrogate()) s--
        if (e in 1 until text.length && text[e].isLowSurrogate() && text[e - 1].isHighSurrogate()) e++
        return s to e
    }

    private fun wrap(text: String, start: Int, end: Int, marker: String): Edit {
        val (s, e) = range(text, start, end)
        val m = marker.length
        if (s == e) {
            return Edit(text.substring(0, s) + marker + marker + text.substring(s), s + m, s + m)
        }
        val sel = text.substring(s, e)
        // For italic, a leading or trailing ** is bold, which must stay.
        val selHasBold = m == 1 && (sel.startsWith("**") || sel.endsWith("**"))
        if (!selHasBold && sel.length >= 2 * m && sel.startsWith(marker) && sel.endsWith(marker)) {
            return Edit(text.substring(0, s) + sel.substring(m, sel.length - m) + text.substring(e), s, e - 2 * m)
        }
        val around = s >= m && text.startsWith(marker, s - m) && text.startsWith(marker, e)
        // A single * next to another * belongs to bold, not italic.
        val partOfBold = m == 1 && (text.getOrNull(s - 2) == '*' || text.getOrNull(e + 1) == '*')
        if (around && !partOfBold) {
            return Edit(text.substring(0, s - m) + sel + text.substring(e + m), s - m, e - m)
        }
        return Edit(text.substring(0, s) + marker + sel + marker + text.substring(e), s + m, e + m)
    }

    private fun linePrefix(text: String, start: Int, end: Int, prefix: String, firstLineOnly: Boolean): Edit {
        val (s, e) = range(text, start, end)
        val blockStart = if (s == 0) 0 else text.lastIndexOf('\n', s - 1) + 1
        // A selection ending right after a newline does not touch the next line.
        val last = if (e > s && text[e - 1] == '\n') e - 1 else e
        val nl = text.indexOf('\n', last)
        val blockEnd = if (nl < 0) text.length else nl
        val lines = text.substring(blockStart, blockEnd).split('\n')
        val touched = if (firstLineOnly) 1 else lines.size
        val remove = lines.take(touched).all { it.startsWith(prefix) }
        val p = prefix.length

        val newLines = lines.mapIndexed { i, l ->
            when {
                i >= touched -> l
                remove -> l.substring(p)
                else -> prefix + l
            }
        }
        val out = text.substring(0, blockStart) + newLines.joinToString("\n") + text.substring(blockEnd)

        // Map an old index into the new text; the last line starting at or before it wins.
        fun map(idx: Int, inclusive: Boolean): Int {
            var oldStart = blockStart
            var newStart = blockStart
            var result = idx + (out.length - text.length)
            for (i in lines.indices) {
                if (idx >= oldStart) {
                    val offset = idx - oldStart
                    val len = lines[i].length
                    result = newStart + when {
                        offset > len -> newLines[i].length + (offset - len)
                        i >= touched -> offset
                        remove -> maxOf(offset - p, 0)
                        offset == 0 && !inclusive -> 0
                        else -> offset + p
                    }
                }
                oldStart += lines[i].length + 1
                newStart += newLines[i].length + 1
            }
            return result
        }

        return Edit(out, map(s, true), map(e, s == e))
    }
}
