package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Backlog 137: a host that would read empty or as another host is never shortened. */
class LinkDisplayTest {
    @Test
    fun `a host of a dot reads as the full url`() {
        assertEquals("https://./a", LinkDisplay.shownUrl("https://./a"))
    }

    @Test
    fun `a host that is only www reads as the full url, never as an empty host`() {
        assertEquals("https://www./a/b", LinkDisplay.shownUrl("https://www./a/b"))
        assertEquals("https://www.", LinkDisplay.shownUrl("https://www."))
    }

    @Test
    fun `a host ending in a dot reads as the full url, uncut`() {
        val long = "https://example.com./" + "p".repeat(60)
        assertEquals(long, LinkDisplay.shownUrl(long))
        assertEquals("https://www.example.com.:8080/x", LinkDisplay.shownUrl("https://www.example.com.:8080/x"))
    }

    @Test
    fun `a normal host reads as before`() {
        assertEquals("example.com/a", LinkDisplay.shownUrl("https://www.example.com/a"))
        assertEquals("example.com", LinkDisplay.shownUrl("https://example.com/"))
        assertEquals("ex.com:8080/a", LinkDisplay.shownUrl("https://ex.com:8080/a"))
        assertEquals("a.example/" + "b".repeat(21) + "…", LinkDisplay.shownUrl("https://a.example/" + "b".repeat(23)))
    }
}
