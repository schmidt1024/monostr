package com.monostr.app.ui

import com.monostr.app.ui.common.Muted
import com.monostr.app.ui.common.mutedBy
import com.monostr.app.ui.common.sourceMuted
import com.monostr.app.ui.feed.NoteUi
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Highlight
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Profile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MutedTest {
    private val alice = "a".repeat(64); private val bob = "b".repeat(64)
    private fun ui(n: Note) = NoteUi(n, Profile.empty(n.author), Profile.empty(n.repostOf?.author ?: n.author))

    @Test
    fun `notes of a muted account and reposts of its notes disappear, reposts BY it of others' notes disappear too`() {
        val own = ui(note('1', alice))
        val other = ui(note('2', bob))
        val repostOfAlice = ui(repostOf(note('3', alice), by = bob, createdAt = 5))
        val repostByAlice = ui(repostOf(note('4', bob), by = alice, createdAt = 6))
        assertEquals(listOf(other), Muted.visible(listOf(own, other, repostOfAlice, repostByAlice), setOf(alice)))
    }

    @Test
    fun `the kept note stays even when its author is muted`() {
        val focused = ui(note('1', alice))
        assertEquals(listOf(focused), Muted.visible(listOf(focused), setOf(alice), keep = focused.note.id))
    }

    @Test
    fun `nothing muted means the same list instance`() {
        val list = listOf(ui(note('1', alice)))
        assertSame(list, Muted.visible(list, emptySet()))
    }

    // backlog 137: a muted account's words must not come back through someone else's highlight
    private val carol = "c".repeat(64)

    @Test
    fun `a highlight of a muted account's article is hidden`() {
        // the a coordinate's pubkey, no p tag
        val h = highlight('1', bob, sourceAuthors = listOf(alice)).copy(addressRef = AddressRef(30023, alice, "post"))
        val other = ui(highlight('2', bob, sourceAuthors = listOf(carol)))
        assertEquals(listOf(other), Muted.visible(listOf(ui(h), other), setOf(alice)))
    }

    @Test
    fun `a highlight whose p names a muted account is hidden`() {
        val h = ui(highlight('1', bob, sourceAuthors = listOf(carol, alice)))
        assertEquals(emptyList<NoteUi>(), Muted.visible(listOf(h), setOf(alice)))
    }

    @Test
    fun `a highlight of a muted account's note is hidden by the e source's author`() {
        val h = ui(highlight('1', bob, quotedId = "9".repeat(64), quoteAuthor = alice))
        assertEquals(emptyList<NoteUi>(), Muted.visible(listOf(h), setOf(alice)))
    }

    @Test
    fun `a forged p naming a muted account hides a highlight of an unrelated source`() {
        // accepted: a p tag can only hide, never show
        val h = highlight('1', bob).copy(highlight = Highlight("passage", url = "https://example.com/a", sourceAuthors = listOf(alice)))
        assertEquals(emptyList<NoteUi>(), Muted.visible(listOf(ui(h)), setOf(alice)))
    }

    @Test
    fun `a repost of such a highlight is hidden`() {
        val h = highlight('1', bob, sourceAuthors = listOf(alice))
        val repost = ui(genericRepostOf(h, by = carol, createdAt = 5))
        assertTrue(repost.note.mutedBy(setOf(alice)))
        assertEquals(emptyList<NoteUi>(), Muted.visible(listOf(repost), setOf(alice)))
    }

    @Test
    fun `a highlight decoded from a real event is hidden by each source form's muted author`() {
        val e = "9".repeat(64)
        val byA = ui(mappedHighlight("p", listOf(listOf("a", "30023:$alice:d1"))))
        val byP = ui(mappedHighlight("p", listOf(listOf("e", e), listOf("p", alice))))
        val byE = ui(mappedHighlight("p", listOf(listOf("e", e, "", "", alice))))
        val clean = ui(mappedHighlight("p", listOf(listOf("e", e, "", "", carol))))
        assertEquals(listOf(clean), Muted.visible(listOf(byA, byP, byE, clean), setOf(alice)))
    }

    @Test
    fun `a p marked mention names someone in the comment and hides nothing, an unmarked p still does`() {
        val e = "9".repeat(64)
        val named = mappedHighlight("p", listOf(listOf("e", e), listOf("p", alice, "", "mention")))
        assertFalse(named.sourceMuted(setOf(alice)))
        assertFalse(named.mutedBy(setOf(alice)))
        val source = mappedHighlight("p", listOf(listOf("e", e), listOf("p", alice)))
        assertTrue(source.sourceMuted(setOf(alice)))
    }

    @Test
    fun `the focused highlight stays`() {
        val h = ui(highlight('1', bob, sourceAuthors = listOf(alice)))
        assertEquals(listOf(h), Muted.visible(listOf(h), setOf(alice), keep = h.note.id))
    }

    @Test
    fun `a highlight's source author counts once the card loaded it, and only for a highlight`() {
        val h = highlight('1', bob, quotedId = "9".repeat(64))
        assertFalse(h.sourceMuted(setOf(alice)))
        assertTrue(h.sourceMuted(setOf(alice), loaded = alice))
        assertFalse(h.sourceMuted(setOf(alice), loaded = carol))
        // a kind 1 that quotes a muted account's note is judged by its own author, as before
        val quoting = note('2', bob).copy(quotedId = "9".repeat(64), quoteAuthor = alice)
        assertFalse(quoting.sourceMuted(setOf(alice), loaded = alice))
        assertFalse(quoting.mutedBy(setOf(alice)))
        assertTrue(note('3', alice).mutedBy(setOf(alice)))
    }
}
