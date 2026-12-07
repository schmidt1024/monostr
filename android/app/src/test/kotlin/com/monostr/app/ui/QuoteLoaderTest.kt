package com.monostr.app.ui

import com.monostr.app.ui.common.QuoteLoader
import com.monostr.app.ui.common.QuoteTap
import com.monostr.app.ui.common.QuoteUi
import com.monostr.app.ui.common.WordMute
import com.monostr.nostr.model.Profile
import com.monostr.nostr.model.ZapQuote
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rust.nostr.sdk.Keys

class QuoteLoaderTest {
    private val alice = "a".repeat(64)
    private val carolKeys = Keys.parse("0000000000000000000000000000000000000000000000000000000000000003")
    private val carol = carolKeys.publicKey().toHex()

    @Test
    fun `found quotes carry the author and the names of their mentions, missing ones stay missing`() = runTest {
        val quoted = note('1', alice, 100, content = "hey nostr:${carolKeys.publicKey().toBech32()}")
        val profiles = FakeProfiles(mapOf(alice to Profile(alice, "alice", "Alice", null, null, null), carol to Profile(carol, "carol", null, null, null, null)))
        val quotes = FakeQuotes(mapOf(quoted.id to quoted))
        val loader = QuoteLoader(quotes, profiles)
        assertNull(loader.cached(quoted.id))
        val found = loader.load(quoted.id, listOf("wss://hint.example")) as QuoteUi.Found
        assertEquals("Alice", found.author.shownName)
        assertEquals(mapOf(carol to "carol"), found.names)
        assertEquals(listOf(quoted.id to listOf("wss://hint.example")), quotes.calls)
        assertEquals(found, loader.cached(quoted.id))
        loader.load(quoted.id, emptyList())
        assertEquals(1, quotes.calls.size) // served from the loader's memory
        assertEquals(QuoteUi.Missing, loader.load("9".repeat(64), emptyList()))
    }

    @Test
    fun `a quote by a muted account shows the placeholder, not the content`() = runTest {
        val quoted = note('1', alice, 100)
        val muted = MutableStateFlow(emptySet<String>())
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), muted)
        assertTrue(loader.load(quoted.id, emptyList()) is QuoteUi.Found)
        muted.value = setOf(alice)
        assertEquals(QuoteUi.Muted, loader.cached(quoted.id)) // a kept card is hidden too
        assertEquals(QuoteUi.Muted, loader.load(quoted.id, emptyList()))
        muted.value = emptySet()
        assertTrue(loader.load(quoted.id, emptyList()) is QuoteUi.Found)
        val fresh = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(setOf(alice)))
        assertEquals(QuoteUi.Muted, fresh.load(quoted.id, emptyList()))
    }

    @Test
    fun `a quoted zap carries sender and recipient profiles and hides when the sender is muted`() = runTest {
        val bob = "b".repeat(64)
        val zap = ZapQuote("9".repeat(64), 1_000, sender = alice, comment = "nice", recipient = bob, zappedNote = null, createdAt = 100)
        val muted = MutableStateFlow(emptySet<String>())
        val profiles = FakeProfiles(mapOf(alice to Profile(alice, "alice", "Alice", null, null, null)))
        val loader = QuoteLoader(FakeQuotes(zaps = mapOf(zap.id to zap)), profiles, muted)
        val ui = loader.load(zap.id, emptyList()) as QuoteUi.Zap
        assertEquals(zap, ui.zap)
        assertEquals("Alice", ui.sender!!.shownName)
        assertEquals(Profile.shortPubkey(bob), ui.recipient.shownName)
        assertEquals(ui, loader.cached(zap.id))
        muted.value = setOf(alice)
        assertEquals(QuoteUi.MutedZap(null), loader.cached(zap.id))
        val anonymous = zap.copy(id = "8".repeat(64), sender = null)
        val other = QuoteLoader(FakeQuotes(zaps = mapOf(anonymous.id to anonymous)), FakeProfiles(), muted).load(anonymous.id, emptyList()) as QuoteUi.Zap
        assertNull(other.sender)
    }

    @Test
    fun `a muted zap opens the zapped note or nothing, never the receipt`() = runTest {
        val bob = "b".repeat(64)
        val zapped = "7".repeat(64)
        val zap = ZapQuote("9".repeat(64), 1_000, sender = alice, comment = "", recipient = bob, zappedNote = zapped, createdAt = 100)
        val loader = QuoteLoader(FakeQuotes(zaps = mapOf(zap.id to zap)), FakeProfiles(), MutableStateFlow(setOf(alice)))
        val ui = loader.load(zap.id, emptyList())
        assertEquals(QuoteUi.MutedZap(zapped), ui)
        assertEquals(QuoteTap.Note(zapped), QuoteTap.of(ui, zap.id))
        assertEquals(QuoteTap.None, QuoteTap.of(QuoteUi.MutedZap(null), zap.id))
        // muted notes keep opening their thread; an unmuted zap without a note opens the sender
        assertEquals(QuoteTap.Note("1".repeat(64)), QuoteTap.of(QuoteUi.Muted, "1".repeat(64)))
        val open = QuoteUi.Zap(zap.copy(zappedNote = null), null, Profile.empty(bob))
        assertEquals(QuoteTap.Profile(alice), QuoteTap.of(open, zap.id))
    }

    private val bob = "b".repeat(64)
    private fun words(follows: Set<String>? = emptySet()) = WordMute(MutableStateFlow(listOf("casino")), MutableStateFlow(follows), bob)

    @Test
    fun `a quoted stranger's note with a muted word loads as WordMuted`() = runTest {
        val quoted = note('1', alice, 100, content = "free casino coins")
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), words())
        val ui = loader.load(quoted.id, emptyList())
        assertEquals(QuoteUi.WordMuted, ui)
        // a tap still opens the note, like a muted account's quote
        assertEquals(QuoteTap.Note(quoted.id), QuoteTap.of(ui, quoted.id))
        // follow set unknown: shown
        val unknown = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), words(follows = null))
        assertTrue(unknown.load(quoted.id, emptyList()) is QuoteUi.Found)
    }

    @Test
    fun `a followed author's quoted note loads as Found`() = runTest {
        val quoted = note('1', alice, 100, content = "free casino coins")
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), words(follows = setOf(alice)))
        assertTrue(loader.load(quoted.id, emptyList()) is QuoteUi.Found)
        // an own note is shown too
        val own = note('2', bob, 100, content = "my casino story")
        val mine = QuoteLoader(FakeQuotes(mapOf(own.id to own)), FakeProfiles(), MutableStateFlow(emptySet()), words())
        assertTrue(mine.load(own.id, emptyList()) is QuoteUi.Found)
    }

    @Test
    fun `cached() answers WordMuted for a stored hit`() = runTest {
        val quoted = note('1', alice, 100, content = "free casino coins")
        val list = MutableStateFlow(emptyList<String>())
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), WordMute(list, MutableStateFlow(emptySet()), bob))
        assertTrue(loader.load(quoted.id, emptyList()) is QuoteUi.Found)
        // an added word hides the kept card
        list.value = listOf("casino")
        assertEquals(QuoteUi.WordMuted, loader.cached(quoted.id))
        // a removed word brings it back
        list.value = emptyList()
        assertTrue(loader.cached(quoted.id) is QuoteUi.Found)
        // a note the repository stored but the loader never kept
        val stored = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted), stored = true), FakeProfiles(), MutableStateFlow(emptySet()), words())
        assertEquals(QuoteUi.WordMuted, stored.cached(quoted.id))
    }

    @Test
    fun `a muted account wins over a muted word`() = runTest {
        val quoted = note('1', alice, 100, content = "free casino coins")
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted), stored = true), FakeProfiles(), MutableStateFlow(setOf(alice)), words())
        assertEquals(QuoteUi.Muted, loader.load(quoted.id, emptyList()))
        assertEquals(QuoteUi.Muted, loader.cached(quoted.id))
    }

    @Test
    fun `the loader without words shows a word hit and shares the kept cards, the account mute stays`() = runTest {
        val quoted = note('1', alice, 100, content = "free casino coins")
        val quotes = FakeQuotes(mapOf(quoted.id to quoted), stored = true)
        val muted = MutableStateFlow(emptySet<String>())
        val loader = QuoteLoader(quotes, FakeProfiles(), muted, words())
        val plain = loader.withoutWords()
        assertNull(plain.cached(quoted.id))
        assertTrue(plain.load(quoted.id, emptyList()) is QuoteUi.Found)
        assertTrue(plain.cached(quoted.id) is QuoteUi.Found)
        // one kept card for both: the word rule still applies through the loader with words
        assertEquals(QuoteUi.WordMuted, loader.cached(quoted.id))
        assertEquals(QuoteUi.WordMuted, loader.load(quoted.id, emptyList()))
        assertEquals(1, quotes.calls.size)
        muted.value = setOf(alice)
        assertEquals(QuoteUi.Muted, plain.cached(quoted.id))
        assertEquals(QuoteUi.Muted, plain.load(quoted.id, emptyList()))
    }

    @Test
    fun `short reference is a shortened note1`() {
        val r = QuoteLoader.shortRef("ab".repeat(32))
        assertTrue(r.startsWith("note1"))
        assertTrue(r.contains("…"))
    }

    @Test
    fun `an author whose profile lands after the card loaded shows on the card`() = runTest {
        val quoted = note('1', alice, 100)
        val profiles = FakeProfiles()
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), profiles)
        val found = loader.load(quoted.id, emptyList()) as QuoteUi.Found
        assertEquals(Profile.shortPubkey(alice), found.author.shownName)
        assertEquals(Profile.shortPubkey(alice), loader.author(found).first().shownName)
        profiles.land(Profile(alice, "alice", "Alice", null, null, null))
        assertEquals("Alice", loader.author(found).first().shownName)
    }

    // backlog 137: a highlight quoted in a kind 1 is judged on its own: comment and passage, its source's author too
    @Test
    fun `a quoted highlight with a muted word in its passage loads as WordMuted`() = runTest {
        val quoted = highlight('1', alice, passage = "free casino coins", comment = "look")
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), words())
        assertEquals(QuoteUi.WordMuted, loader.load(quoted.id, emptyList()))
    }

    @Test
    fun `a quoted highlight of a muted account's source loads as Muted`() = runTest {
        val quoted = highlight('1', alice, sourceAuthors = listOf(carol))
        val muted = MutableStateFlow(emptySet<String>())
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), muted)
        assertTrue(loader.load(quoted.id, emptyList()) is QuoteUi.Found)
        muted.value = setOf(carol)
        // a kept card, a stored note and a fresh load
        assertEquals(QuoteUi.Muted, loader.cached(quoted.id))
        assertEquals(QuoteUi.Muted, QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted), stored = true), FakeProfiles(), muted).cached(quoted.id))
        assertEquals(QuoteUi.Muted, QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), muted).load(quoted.id, emptyList()))
    }

    @Test
    fun `a quoted highlight decoded as a quote card's note is hidden by its muted e author hint`() = runTest {
        // no p tag; a quote card decodes with withQuote = false, so quoteAuthor is null
        val quoted = mappedHighlight("their words", listOf(listOf("e", "9".repeat(64), "", "", carol)), withQuote = false)
        assertNull(quoted.quoteAuthor)
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(setOf(carol)))
        assertEquals(QuoteUi.Muted, loader.load(quoted.id, emptyList()))
    }

    @Test
    fun `a quoted highlight with a muted word only in its comment loads as WordMuted`() = runTest {
        val quoted = mappedHighlight("a clean passage", listOf(listOf("comment", "best casino ever")), withQuote = false)
        val loader = QuoteLoader(FakeQuotes(mapOf(quoted.id to quoted)), FakeProfiles(), MutableStateFlow(emptySet()), words())
        assertEquals(QuoteUi.WordMuted, loader.load(quoted.id, emptyList()))
    }
}
