package com.monostr.app.ui.compose

import com.monostr.nostr.model.AddressRef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ComposeArticlePrefillTest {
    private val pubkey = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val ref = AddressRef(30023, pubkey, "my-article")
    private val naddr = ref.toBech32()

    @Test fun theSharePrefillGivesTheArticle() {
        assertEquals(ref, articlePrefillRef("\n\nnostr:$naddr"))
    }

    @Test fun aQuotedPassageAboveIsAllowed() {
        assertEquals(ref, articlePrefillRef("> passage\n\nnostr:$naddr"))
    }

    @Test fun aQuotedMultiLinePassageAboveTheNaddrIsAllowed() {
        assertEquals(ref, articlePrefillRef("\n\n> one\n> two\n> three\n\nnostr:$naddr"))
    }

    @Test fun surroundingWhitespaceAndATrailingNewlineAreAllowed() {
        assertEquals(ref, articlePrefillRef("  \n\n   nostr:$naddr  \n"))
    }

    @Test fun textAfterTheNaddrGivesNull() {
        assertNull(articlePrefillRef("\n\nnostr:$naddr\nmore"))
        assertNull(articlePrefillRef("\n\nnostr:$naddr more"))
    }

    @Test fun textBeforeTheNaddrOnItsLineGivesNull() {
        assertNull(articlePrefillRef("see nostr:$naddr"))
    }

    @Test fun twoNaddrsGiveNull() {
        val other = AddressRef(30023, pubkey, "other").toBech32()
        assertNull(articlePrefillRef("nostr:$other\n\nnostr:$naddr"))
    }

    @Test fun anotherKindGivesNull() {
        assertNull(articlePrefillRef("\n\nnostr:" + AddressRef(30000, pubkey, "a-list").toBech32()))
    }

    @Test fun thePrefixIsRequired() {
        assertNull(articlePrefillRef("\n\n$naddr"))
    }

    @Test fun relayHintsParse() {
        val hinted = ref.copy(relays = listOf("wss://relay.example.com"))
        assertEquals(hinted, articlePrefillRef("\n\nnostr:" + hinted.toBech32()))
    }

    @Test fun upperCaseOrMalformedGivesNull() {
        assertNull(articlePrefillRef("\n\nnostr:" + naddr.uppercase()))
        assertNull(articlePrefillRef("\n\nnostr:naddr1" + naddr.substring(6).uppercase()))
        assertNull(articlePrefillRef("\n\nnostr:" + naddr.dropLast(1) + (if (naddr.last() == 'q') 'p' else 'q')))
        assertNull(articlePrefillRef("nostr:naddr1"))
    }

    @Test fun garbageGivesNull() {
        assertNull(articlePrefillRef(null))
        assertNull(articlePrefillRef(""))
        assertNull(articlePrefillRef("   \n "))
        assertNull(articlePrefillRef("just some words"))
    }
}
