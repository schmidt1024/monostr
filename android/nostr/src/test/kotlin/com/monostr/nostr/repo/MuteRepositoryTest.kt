package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.PublishResult
import com.monostr.nostr.Signer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Filter
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path

class MuteRepositoryTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val signer = LocalSigner(me.secretKey().toHex())
    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), signer, emptyList())

    /** Publishing "succeeds": the event is signed with the test key, stored, and one relay is reported. */
    private fun okSend(e: NostrEngine, onSend: () -> Unit = {}): suspend (EventBuilder) -> PublishResult = { b ->
        onSend()
        val ev = b.signWithKeys(me); e.save(ev); PublishResult(ev.id().toHex(), ev.kind().asU16().toInt(), listOf("wss://r"), emptyMap())
    }
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    /** An already-synced empty list, so the load does not depend on a reachable relay (no relays in these tests). */
    private suspend fun seedEmptyList(e: NostrEngine) {
        val content = signer.nip44Encrypt(signer.pubkey, "[]")
        e.save(EventBuilder(Kind(10000u), content).customCreatedAt(Timestamp.fromSecs(1u)).signWithKeys(me))
    }

    private fun pTag(id: String) = JsonArray(listOf(JsonPrimitive("p"), JsonPrimitive(id)))

    /** An external signer without a remembered permission: no silent answer; interactive decrypt works. */
    private class NoSilentSigner(private val inner: LocalSigner) : Signer by inner {
        override suspend fun nip44DecryptSilent(peerPubkey: String, payload: String): String? = null
    }

    @Test
    fun `a mute is written privately, foreign entries and public p stay, unmute removes from both parts`() = runTest {
        val e = engine()
        val private = JsonArray(listOf(pTag(b), JsonArray(listOf(JsonPrimitive("word"), JsonPrimitive("spam"))))).toString()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, private)).tags(listOf(Tag.parse(listOf("p", a)), Tag.parse(listOf("t", "nsfw")))).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(setOf(a, b), repo.muted.value)
        assertEquals(ListOutcome.Ok, repo.mute(c))
        assertEquals(setOf(a, b, c), repo.muted.value)
        var stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        assertEquals(listOf(listOf("p", a), listOf("t", "nsfw")), stored.tags().toVec().map { it.asVec() })
        assertTrue(signer.nip44Decrypt(signer.pubkey, stored.content()).let { it.contains(c) && it.contains(b) && it.contains("spam") })
        assertEquals(ListOutcome.Ok, repo.unmute(a))
        stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        assertEquals(listOf(listOf("t", "nsfw")), stored.tags().toVec().map { it.asVec() })
        assertFalse(a in repo.muted.value)
        e.close()
    }

    private fun eTag(id: String) = JsonArray(listOf(JsonPrimitive("e"), JsonPrimitive(id)))

    @Test
    fun `the newest mute comes first, for accounts and conversations`() = runTest {
        val e = engine(); seedEmptyList(e)
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        repo.mute(a); repo.mute(b)
        repo.muteThread(a); repo.muteThread(c); repo.muteThread(b)
        assertEquals(listOf(b, a), repo.mutedNewestFirst.first())
        assertEquals(listOf(b, c, a), repo.mutedThreadsNewestFirst.first())
        assertEquals(setOf(a, b), repo.muted.value)
        e.close()
    }

    @Test
    fun `muteThread writes a private e tag and leaves the muted accounts alone`() = runTest {
        val e = engine(); seedEmptyList(e)
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(ListOutcome.Ok, repo.muteThread(a))
        assertEquals(setOf(a), repo.mutedThreads.value)
        assertTrue(repo.muted.value.isEmpty())
        val stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        assertTrue(stored.tags().toVec().map { it.asVec() }.none { it.firstOrNull() == "e" })
        assertTrue(signer.nip44Decrypt(signer.pubkey, stored.content()).contains(eTag(a).toString()))
        e.close()
    }

    @Test
    fun `foreign thread entries are read and kept`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, JsonArray(listOf(eTag(b))).toString()))
            .tags(listOf(Tag.parse(listOf("e", a)), Tag.parse(listOf("e", "garbage")), Tag.parse(listOf("t", "x"))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(setOf(a, b), repo.mutedThreads.value)
        assertEquals(ListOutcome.Ok, repo.mute(c))
        val stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        val pub = stored.tags().toVec().map { it.asVec() }
        assertTrue(listOf("e", a) in pub && listOf("e", "garbage") in pub && listOf("t", "x") in pub)
        assertTrue(signer.nip44Decrypt(signer.pubkey, stored.content()).contains(eTag(b).toString()))
        assertEquals(setOf(a, b), repo.mutedThreads.value)
        e.close()
    }

    @Test
    fun `unmuteThread removes the entry`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, "[]")).tags(listOf(Tag.parse(listOf("e", a))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(setOf(a), repo.mutedThreads.value)
        assertEquals(ListOutcome.Ok, repo.unmuteThread(a))
        assertFalse(a in repo.mutedThreads.value)
        e.close()
    }

    @Test
    fun `an unreadable private part makes the list read-only and nothing is published`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), "not-nip44-ciphertext").tags(listOf(Tag.parse(listOf("p", a)))).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        var sends = 0
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = { sends++; throw IllegalStateException("must not send") })
        repo.ensureLoaded()
        assertEquals(setOf(a), repo.muted.value) // public entries work
        assertTrue(repo.state.value.loaded); assertFalse(repo.state.value.writable)
        assertEquals(ListOutcome.Unsupported, repo.mute(b))
        assertEquals(0, sends)
        e.close()
    }

    @Test
    fun `a mute merges with a list another device changed meanwhile`() = runTest {
        val e = engine()
        seedEmptyList(e)
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(ListOutcome.Ok, repo.mute(a))
        // another device adds b (private) at a later time; it lands in the database before our next write
        val other = JsonArray(listOf(pTag(a), pTag(b))).toString()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, other)).customCreatedAt(Timestamp.fromSecs(2500u)).signWithKeys(me))
        assertEquals(ListOutcome.Ok, repo.mute(c))
        assertEquals(setOf(a, b, c), repo.muted.value)
        val stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        assertTrue(stored.createdAt().asSecs().toLong() > 2500)
        e.close()
    }

    @Test
    fun `without a silent decrypt only the public entries apply until an interactive load`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, JsonArray(listOf(pTag(b))).toString())).tags(listOf(Tag.parse(listOf("p", a)))).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, NoSilentSigner(signer), now = { 2000 }, send = okSend(e))
        repo.ensureLoaded(interactive = false)
        assertEquals(setOf(a), repo.muted.value)
        assertFalse(repo.state.value.loaded)
        repo.ensureLoaded(interactive = true)
        assertEquals(setOf(a, b), repo.muted.value)
        assertTrue(repo.state.value.loaded); assertTrue(repo.state.value.writable)
        e.close()
    }

    @Test
    fun `a failed publish reverts the mute`() = runTest {
        val e = engine()
        seedEmptyList(e)
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = { throw IllegalStateException("relay down") })
        repo.ensureLoaded()
        assertEquals(ListOutcome.PublishFailed, repo.mute(a))
        assertTrue(repo.muted.value.isEmpty())
        e.close()
    }

    @Test
    fun `a change that changes nothing is Ok without signing or publishing`() = runTest {
        val e = engine()
        seedEmptyList(e)
        var sends = 0
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e) { sends++ })
        repo.ensureLoaded()
        assertEquals(ListOutcome.Ok, repo.mute(a))
        assertEquals(1, sends)
        assertEquals(ListOutcome.Ok, repo.mute(a)) // already muted
        assertEquals(1, sends)
        assertEquals(ListOutcome.Ok, repo.unmute(b)) // never muted
        assertEquals(1, sends)
        assertEquals(setOf(a), repo.muted.value)
        e.close()
    }

    @Test
    fun `only foreign 64-hex pubkeys count as muted`() = runTest {
        val e = engine()
        // what another app may have written: an npub, an empty entry, upper case, the own key
        val npub = "npub1" + "q".repeat(58)
        val private = JsonArray(listOf(pTag(npub), pTag(""), pTag("C".repeat(64)), pTag(signer.pubkey), pTag(b))).toString()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, private)).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(setOf(b), repo.muted.value)
        e.close()
    }

    @Test
    fun `a list with a NIP-04 private part from another client is read, writable, and written back as NIP-44`() = runTest {
        // older clients encrypted NIP-51 private parts with NIP-04 ("…?iv=…"); NIP-51 says to keep reading them
        val e = engine()
        val legacy = rust.nostr.sdk.nip04Encrypt(me.secretKey(), me.publicKey(), JsonArray(listOf(pTag(b))).toString())
        assertTrue("?iv=" in legacy)
        e.save(EventBuilder(Kind(10000u), legacy).tags(listOf(Tag.parse(listOf("p", a)))).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(setOf(a, b), repo.muted.value)
        assertTrue(repo.state.value.writable)
        assertEquals(ListOutcome.Ok, repo.mute(c))
        val stored = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
        assertFalse("?iv=" in stored.content())
        assertTrue(signer.nip44Decrypt(signer.pubkey, stored.content()).let { it.contains(b) && it.contains(c) })
        e.close()
    }

    private fun wTag(w: String) = JsonArray(listOf(JsonPrimitive("word"), JsonPrimitive(w)))

    private suspend fun stored(e: NostrEngine) = e.query(Filter().kind(Kind(10000u)).author(me.publicKey())).single()
    private fun publicTags(ev: rust.nostr.sdk.Event) = ev.tags().toVec().map { it.asVec() }
    private suspend fun privateEntries(ev: rust.nostr.sdk.Event) =
        (kotlinx.serialization.json.Json.parseToJsonElement(signer.nip44Decrypt(signer.pubkey, ev.content())) as JsonArray)
            .map { t -> (t as JsonArray).map { (it as JsonPrimitive).content } }

    @Test
    fun `a word is written into the private part only`() = runTest {
        val e = engine(); seedEmptyList(e)
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(ListOutcome.Ok, repo.muteWord(" Free  Sats "))
        val ev = stored(e)
        assertTrue(publicTags(ev).none { it.firstOrNull() == "word" })
        assertEquals(listOf(listOf("word", "free sats")), privateEntries(ev))
        assertEquals(listOf("free sats"), repo.mutedWords.value)
        e.close()
    }

    @Test
    fun `public and private words are read, accounts and conversations are untouched`() = runTest {
        val e = engine()
        val private = JsonArray(listOf(wTag("casino"))).toString()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, private))
            .tags(listOf(Tag.parse(listOf("word", "Airdrop ")), Tag.parse(listOf("p", a)), Tag.parse(listOf("e", b))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(listOf("casino", "Airdrop "), repo.mutedWords.value)
        assertEquals(setOf(a), repo.muted.value)
        assertEquals(setOf(b), repo.mutedThreads.value)
        e.close()
    }

    @Test
    fun `adding and removing a word keeps every other entry`() = runTest {
        val e = engine()
        // a private word of another app, in its own spelling, must survive our write as written
        val private = JsonArray(listOf(pTag(b), JsonArray(listOf(JsonPrimitive("foo"), JsonPrimitive("bar"))), wTag("Casino "))).toString()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, private))
            .tags(listOf(Tag.parse(listOf("p", a)), Tag.parse(listOf("e", c)), Tag.parse(listOf("t", "nsfw"))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        val startPublic = publicTags(stored(e)); val startPrivate = privateEntries(stored(e))
        assertEquals(ListOutcome.Ok, repo.muteWord("x"))
        assertEquals(ListOutcome.Ok, repo.unmuteWord("x"))
        val ev = stored(e)
        assertEquals(startPublic, publicTags(ev))
        assertEquals(startPrivate.toSet(), privateEntries(ev).toSet())
        assertEquals(startPrivate.size, privateEntries(ev).size)
        assertTrue(listOf("word", "Casino ") in privateEntries(ev))
        assertEquals(listOf("Casino "), repo.mutedWords.value)
        e.close()
    }

    @Test
    fun `a foreign public word can be removed by its stored value`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, "[]"))
            .tags(listOf(Tag.parse(listOf("word", "Airdrop ")), Tag.parse(listOf("p", a))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertEquals(ListOutcome.Ok, repo.unmuteWord("Airdrop "))
        assertEquals(listOf(listOf("p", a)), publicTags(stored(e)))
        assertTrue(repo.mutedWords.value.isEmpty())
        e.close()
    }

    @Test
    fun `words of an unreadable private part - the public ones still count, writing is refused`() = runTest {
        val e = engine()
        e.save(EventBuilder(Kind(10000u), "not-nip44-ciphertext").tags(listOf(Tag.parse(listOf("word", "Airdrop "))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = { throw IllegalStateException("must not send") })
        repo.ensureLoaded()
        assertFalse(repo.state.value.writable)
        assertEquals(listOf("Airdrop "), repo.mutedWords.value)
        assertEquals(ListOutcome.Unsupported, repo.muteWord("x"))
        e.close()
    }

    @Test
    fun `a 64-hex word is a word, not a conversation`() = runTest {
        val e = engine()
        val hex = "a".repeat(64)
        e.save(EventBuilder(Kind(10000u), signer.nip44Encrypt(signer.pubkey, "[]"))
            .tags(listOf(Tag.parse(listOf("word", hex)))).customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me))
        val repo = NostrMuteRepository(e, signer, now = { 2000 }, send = okSend(e))
        repo.ensureLoaded()
        assertTrue(hex in repo.mutedWords.value)
        assertFalse(hex in repo.mutedThreads.value)
        e.close()
    }
}
