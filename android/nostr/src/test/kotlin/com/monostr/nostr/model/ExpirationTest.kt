package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag

class ExpirationTest {
    @Test fun reads_seconds() = assertEquals(1765000000L, Expiration.of(listOf(listOf("expiration", "1765000000"))))
    @Test fun first_tag_counts() = assertEquals(5L, Expiration.of(listOf(listOf("expiration", "5"), listOf("expiration", "9"))))
    @Test fun no_tag_is_null() = assertNull(Expiration.of(listOf(listOf("e", "x"))))
    @Test fun unreadable_is_null() {
        for (v in listOf("soon", "-5", "0", "", " 12", "12.5", "1e9", "9".repeat(30))) assertNull(Expiration.of(listOf(listOf("expiration", v))), v)
        assertNull(Expiration.of(listOf(listOf("expiration"))))
    }
    @Test fun milliseconds_are_a_far_future_time_not_expired() {
        val at = Expiration.of(listOf(listOf("expiration", "1765000000000")))
        assertFalse(Expiration.isExpired(at, 1765000000L))
    }
    @Test fun expired_at_the_second() {
        assertTrue(Expiration.isExpired(100, 100)); assertTrue(Expiration.isExpired(100, 101))
        assertFalse(Expiration.isExpired(100, 99)); assertFalse(Expiration.isExpired(null, 101))
    }
    @Test fun tag_is_now_plus_lifetime() = assertEquals(listOf("expiration", "4600"), Expiration.tag(1000, 3600))
    @Test fun lifetimes() = assertEquals(listOf(3600L, 86_400L, 604_800L, 2_592_000L), Expiration.LIFETIMES)

    private val keys = Keys.generate()
    private fun mapped(kind: Int, vararg tags: List<String>) =
        NoteMapper.note(EventBuilder(Kind(kind.toUShort()), "x").tags(tags.map { Tag.parse(it) }).signWithKeys(keys))!!
    private val imeta = listOf("imeta", "url https://x.example/a.jpg", "m image/jpeg")
    private val options = arrayOf(listOf("option", "a", "A"), listOf("option", "b", "B"))

    @Test fun kind_1_maps_the_tag_or_null() {
        assertEquals(1765000000L, mapped(1, listOf("expiration", "1765000000")).expiresAt)
        assertNull(mapped(1).expiresAt)
    }
    @Test fun kind_1068_maps_the_tag_or_null() {
        assertEquals(1765000000L, mapped(1068, *options, listOf("expiration", "1765000000")).expiresAt)
        assertNull(mapped(1068, *options).expiresAt)
    }
    @Test fun kind_20_maps_the_tag_or_null() {
        assertEquals(1765000000L, mapped(20, imeta, listOf("expiration", "1765000000")).expiresAt)
        assertNull(mapped(20, imeta).expiresAt)
    }
}
