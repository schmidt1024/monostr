package com.monostr.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monostr.nostr.model.NoteMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag

/** Backlog 136: the `expiration` tag read once on the device, through the real mapper and the real rust-nostr build (no regex in the parser). */
@RunWith(AndroidJUnit4::class)
class ExpirationMapperDeviceTest {
    private val keys = Keys.generate()
    private fun note(value: String) =
        NoteMapper.note(EventBuilder(Kind(1u), "hi").tags(listOf(Tag.parse(listOf("expiration", value)))).signWithKeys(keys))!!

    @Test
    fun aSignedNoteMapsItsExpirationAndAnUnreadableOneMapsToNull() {
        assertEquals(1765000000L, note("1765000000").expiresAt)
        assertNull(note("soon").expiresAt)
    }
}
