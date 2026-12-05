package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MutedWordsTest {
    @Test
    fun `normalize trims, collapses, lower-cases and refuses empty or too long`() {
        assertEquals("free sats", MutedWords.normalize("  Free   SATS \n"))
        assertNull(MutedWords.normalize("   "))
        assertEquals("x".repeat(50), MutedWords.normalize("x".repeat(50)))
        assertNull(MutedWords.normalize("x".repeat(51)))
        assertEquals("é", MutedWords.normalize("é")) // NFC
    }

    @Test
    fun `a decomposed accent is composed, in the entry and in the text`() {
        val decomposed = "cafe\u0301"
        assertEquals("caf\u00e9", MutedWords.normalize(decomposed))
        assertEquals(decomposed, MutedWords.matcher(listOf(decomposed)).hit("Best caf\u00e9 in town"))
        assertEquals("caf\u00e9", MutedWords.matcher(listOf("caf\u00e9")).hit("Best $decomposed in town"))
    }

    @Test
    fun `unicode spaces count as spaces`() {
        // spammers write phrases with a no-break space or an ideographic space so that filters miss them
        val m = MutedWords.matcher(listOf("free sats"))
        assertEquals("free sats", m.hit("free\u00a0sats here"))
        assertEquals("free sats", m.hit("free\u3000sats here"))
        assertEquals("free sats", m.hit("free\u2002\u00a0 sats here"))
        assertEquals("free sats", MutedWords.normalize("free\u00a0sats"))
        assertEquals("free sats", MutedWords.normalize("\u3000free\u3000\u3000sats\u00a0"))
        assertEquals("free\u00a0sats", MutedWords.matcher(listOf("free\u00a0sats")).hit("free sats")) // returned as stored
    }

    @Test
    fun `a word that first occurs inside another word still hits where it stands alone`() {
        assertEquals("air", MutedWords.matcher(listOf("air")).hit("airdrop air"))
    }

    @Test
    fun `an over-long entry of another app is matched, not refused`() {
        val long = "spam ".repeat(12).trim() // 59 code points
        assertNull(MutedWords.normalize(long))
        assertEquals(long, MutedWords.matcher(listOf(long)).hit("look: $long!"))
    }

    @Test
    fun `a word hits only as a whole word`() {
        val m = MutedWords.matcher(listOf("air", "airdrop"))
        assertEquals("airdrop", m.hit("Claim your AIRDROP now!"))
        assertEquals("airdrop", m.hit("#airdrop"))
        assertEquals("airdrop", m.hit("see https://airdrop.example/x"))
        assertNull(MutedWords.matcher(listOf("air")).hit("airdrop"))
        assertNull(MutedWords.matcher(listOf("cat")).hit("category 5"))
        assertEquals("air", m.hit("fresh air."))
    }

    @Test
    fun `a phrase must stand together, accents count, case does not`() {
        val m = MutedWords.matcher(listOf("free sats", "cafe"))
        assertEquals("free sats", m.hit("FREE  sats today"))
        assertNull(m.hit("free the sats"))
        assertNull(m.hit("Café"))
        assertEquals("cafe", m.hit("cafe☕")) // emoji is a boundary
    }

    @Test
    fun `scripts without spaces hit as a substring`() {
        assertEquals("免费", MutedWords.matcher(listOf("免费")).hit("今天免费领取"))
        assertEquals("ฟรี", MutedWords.matcher(listOf("ฟรี")).hit("แจกฟรีวันนี้"))
    }

    @Test
    fun `foreign spellings are matched as if normalized, and returned as stored`() {
        assertEquals("Airdrop ", MutedWords.matcher(listOf("Airdrop ")).hit("airdrop"))
    }

    @Test
    fun `an empty list or a blank entry never hits`() {
        assertTrue(MutedWords.matcher(emptyList()).empty)
        assertNull(MutedWords.matcher(listOf(" ")).hit("anything"))
    }
}
