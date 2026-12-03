package com.monostr.app.share

import com.monostr.app.share.SharedIntake.Kind.PICTURE
import com.monostr.app.share.SharedIntake.Kind.VIDEO
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SharedIntakeTest {
    private val own = "com.monostr.app"

    @BeforeEach
    fun reset() {
        SharedIntake.pending.value = null
        SharedIntake.loginHint.value = false
    }

    @Test
    fun `kind takes pictures and videos of another app's content`() {
        assertEquals(PICTURE, SharedIntake.kind("content", "com.other.files", "image/png", own))
        assertEquals(VIDEO, SharedIntake.kind("content", "com.other.files", "video/mp4", own))
    }

    @Test
    fun `kind refuses everything else`() {
        assertNull(SharedIntake.kind("content", "com.other.files", "application/pdf", own))
        assertNull(SharedIntake.kind("content", "com.other.files", null, own))
        assertNull(SharedIntake.kind("file", "com.other.files", "image/png", own))
        assertNull(SharedIntake.kind("content", null, "image/png", own))
        assertNull(SharedIntake.kind("content", own, "image/png", own))
        assertNull(SharedIntake.kind("content", "$own.files", "image/png", own))
        assertNull(SharedIntake.kind("content", "0@$own.files", "image/png", own))
        assertNull(SharedIntake.kind("content", "${own.uppercase()}.FILES", "image/png", own))
    }

    @Test
    fun `text is trimmed and empty text is none`() {
        assertNull(SharedIntake.text(null))
        assertNull(SharedIntake.text("  \n"))
        assertEquals("hi", SharedIntake.text(" hi "))
    }

    @Test
    fun `text is cut at the limit`() {
        assertEquals(SharedIntake.MAX_TEXT, SharedIntake.text("a".repeat(SharedIntake.MAX_TEXT + 5))!!.length)
    }

    @Test
    fun `text keeps only the characters of a styled sequence`() {
        assertEquals("hi", SharedIntake.text(StringBuilder(" hi ")))
    }

    @Test
    fun `select takes the pictures and no video`() {
        assertEquals(listOf(0, 1) to true, SharedIntake.select(listOf(PICTURE, PICTURE, VIDEO), 20))
    }

    @Test
    fun `select takes the first of videos only`() {
        assertEquals(listOf(0) to true, SharedIntake.select(listOf(VIDEO, VIDEO), 20))
        assertEquals(listOf(0) to false, SharedIntake.select(listOf(VIDEO), 20))
    }

    @Test
    fun `select stops at max`() {
        assertEquals((0 until 20).toList() to true, SharedIntake.select(List(25) { PICTURE }, 20))
    }

    @Test
    fun `select of nothing is nothing`() {
        assertEquals(emptyList<Int>() to false, SharedIntake.select(emptyList(), 20))
    }

    @Test
    fun `join puts the shared text on a new line`() {
        assertEquals("a", SharedIntake.join("", "a"))
        assertEquals("x\na", SharedIntake.join("x", "a"))
        assertEquals("x\na", SharedIntake.join("x\n", "a"))
    }

    @Test
    fun `a second offer replaces the first and releases its copies`() {
        val released = mutableListOf<String>()
        val first = PendingShare("one", listOf(SharedItem("file:///a", false), SharedItem("file:///b", false)), false)
        val second = PendingShare("two", emptyList(), false)
        SharedIntake.offer(first) { released += it }
        SharedIntake.offer(second) { released += it }
        assertEquals(listOf("file:///a", "file:///b"), released)
        assertEquals(second, SharedIntake.take())
        assertNull(SharedIntake.take())
    }

    @Test
    fun `dropForLogin releases every source and leaves a hint`() {
        val released = mutableListOf<String>()
        SharedIntake.offer(PendingShare(null, listOf(SharedItem("file:///a", false), SharedItem("content://x/1", true)), false)) {}
        SharedIntake.dropForLogin { released += it }
        assertEquals(listOf("file:///a", "content://x/1"), released)
        assertNull(SharedIntake.pending.value)
        assertTrue(SharedIntake.loginHint.value)
    }

    @Test
    fun `dropForLogin without a share still leaves the hint`() {
        SharedIntake.dropForLogin { }
        assertTrue(SharedIntake.loginHint.value)
        assertNull(SharedIntake.pending.value)
    }

    @Test
    fun `one release that fails does not skip the others`() {
        val released = mutableListOf<String>()
        val failing: (String) -> Unit = { if (it == "file:///a") error("gone") else released += it }
        val two = listOf(SharedItem("file:///a", false), SharedItem("file:///b", false))
        SharedIntake.offer(PendingShare(null, two, false)) {}
        SharedIntake.offer(PendingShare(null, emptyList(), false), failing)
        assertEquals(listOf("file:///b"), released)
        released.clear()
        SharedIntake.offer(PendingShare(null, two, false)) {}
        SharedIntake.dropForLogin(failing)
        assertEquals(listOf("file:///b"), released)
        assertNull(SharedIntake.pending.value)
        assertTrue(SharedIntake.loginHint.value)
    }
}
