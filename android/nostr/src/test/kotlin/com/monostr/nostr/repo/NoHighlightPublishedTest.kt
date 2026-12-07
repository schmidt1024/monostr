package com.monostr.nostr.repo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Backlog 137: the app shows highlights but never writes one (the reader's «Quote» is a kind 1). A structural guard over the
 * code lines (comments and KDoc skipped) of both modules: no event kind is ever built from 9802, and the publish repository
 * does not name the kind (`PostKinds.HIGHLIGHT` or 9802) at all. It reads the source text, so it fails the moment someone
 * adds such a builder, before any test of its behaviour exists.
 */
class NoHighlightPublishedTest {
    // the unit tests run in the module's directory (android/nostr)
    private val roots = listOf(File("src/main/kotlin"), File("../app/src/main/kotlin"))

    /** A kind made from 9802: `Kind(9802u)`, `Kind(PostKinds.HIGHLIGHT.toUShort())`, `Kind(HIGHLIGHT…)` or rust-nostr's `KindStandard.HIGHLIGHT`. */
    private val builtKind = Regex("""Kind\(\s*(9802|(PostKinds\.)?HIGHLIGHT\b)|KindStandard\.HIGHLIGHT""")

    /** The highlight kind named as a kind, not any word that holds «HIGHLIGHT». */
    private val namedKind = Regex("""\bPostKinds\.HIGHLIGHT\b|\b9802\b""")

    private fun sources(): List<File> = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    /** Line comments, KDoc and block comment lines are no code; a trailing `//` comment is cut off. */
    private fun codeLines(f: File): List<Pair<Int, String>> = f.readLines().mapIndexedNotNull { i, raw ->
        val line = raw.trim()
        if (line.startsWith("//") || line.startsWith("/*") || line.startsWith("*")) null
        else i + 1 to line.substringBefore(" // ")
    }

    @Test
    fun `the guard reads both modules and knows the forms it looks for`() {
        val files = sources()
        assertTrue(files.any { it.name == "PublishRepository.kt" }, "publish repository not found from ${File(".").absolutePath}")
        assertTrue(files.any { it.path.contains("app/src/main/kotlin") }, "app sources not found")
        listOf("Kind(9802u)", "Kind(PostKinds.HIGHLIGHT.toUShort())", "Kind(HIGHLIGHT.toUShort())", "Kind.fromStd(KindStandard.HIGHLIGHT)")
            .forEach { assertTrue(builtKind.containsMatchIn(it), it) }
        // the kind sets that read highlights are no builders
        listOf("setOf(1, Kinds.POLL, HIGHLIGHT)", "PostKinds.HIGHLIGHT -> highlight(event)", "Kind(1u)").forEach { assertTrue(!builtKind.containsMatchIn(it), it) }
        listOf("kind = PostKinds.HIGHLIGHT", "k = 9802").forEach { assertTrue(namedKind.containsMatchIn(it), it) }
        listOf("val NO_HIGHLIGHTS = 1", "highlightColor", "id98020", "PostKinds.HIGHLIGHTS").forEach { assertTrue(!namedKind.containsMatchIn(it), it) }
        // comments are skipped, code is read
        val tmp = File.createTempFile("guard", ".kt").apply { writeText("// Kind(9802u)\n * Kind(9802u)\nval k = Kind(9802u) // x\n") }
        try { assertEquals(listOf(3), codeLines(tmp).filter { builtKind.containsMatchIn(it.second) }.map { it.first }) } finally { tmp.delete() }
    }

    @Test
    fun `no event kind is built from 9802 anywhere in the app`() {
        val hits = sources().flatMap { f -> codeLines(f).filter { builtKind.containsMatchIn(it.second) }.map { (n, line) -> "${f.path}:$n: $line" } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `the publish repository never names the highlight kind`() {
        val publish = sources().single { it.name == "PublishRepository.kt" }
        val hits = codeLines(publish).filter { namedKind.containsMatchIn(it.second) }.map { (n, line) -> "$n: $line" }
        assertEquals(emptyList<String>(), hits, "PublishRepository names the highlight kind")
    }
}
