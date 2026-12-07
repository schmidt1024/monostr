package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** NIP-01/NIP-24: every #hashtag of a note becomes a `t` tag, so relays find the note by `#t`. */
class HashtagTagsTest {
    @Test
    fun `hashtags become lowercase t tags once, in text order`() {
        assertEquals(listOf("monero", "nostr", "xmr2026"), HashtagTags.names("Tips in #Monero on #nostr! #XMR2026 and #monero again"))
    }

    @Test
    fun `a hash inside a URL, a number alone and a hash inside a word are no tags`() {
        assertEquals(listOf("ok"), HashtagTags.names("see https://x.example/page#section and #123 or a#b and #ok"))
    }

    @Test
    fun `the tags are t tags`() {
        assertEquals(listOf(listOf("t", "monero")), HashtagTags.from("#Monero").map { it.asVec() })
    }

    @Test
    fun `a hashtag only in a quoted line gives no tag`() {
        assertEquals(emptyList<String>(), HashtagTags.names("> a passage with #monero\nmy own words"))
        assertEquals(emptyList<String>(), HashtagTags.names("intro\n   > indented quote #monero"))
    }

    @Test
    fun `a hashtag in a quoted and in a normal line gives one tag`() {
        assertEquals(listOf(listOf("t", "monero")), HashtagTags.from("> quoted #Monero\nand mine #monero").map { it.asVec() })
    }

    @Test
    fun `nsfw only in a quoted line gives no nsfw tag, so the note is not marked sensitive`() {
        val names = HashtagTags.names("> a passage #nsfw\nnothing to see here")
        assertEquals(emptyList<String>(), names.filter { it in NoteMedia.ADULT_TAGS })
    }

    @Test
    fun `a quote mark inside a line does not make it a quoted line`() {
        assertEquals(listOf("monero"), HashtagTags.names("2 > 1 and #monero"))
    }
}
