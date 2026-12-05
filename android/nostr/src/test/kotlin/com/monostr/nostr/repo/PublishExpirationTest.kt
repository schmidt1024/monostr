package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMapper
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.nio.file.Path

/** Expiring notes (backlog 136): a note, reply, quote, comment or poll sent with a lifetime carries one NIP-40 `expiration` tag. */
class PublishExpirationTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.parse("0000000000000000000000000000000000000000000000000000000000000001")
    private val alice = Keys.parse("0000000000000000000000000000000000000000000000000000000000000002")
    private suspend fun engine(relays: List<String> = emptyList()) =
        NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), relays)
    private suspend fun expirations(e: NostrEngine, id: String) =
        e.eventById(id)!!.tags().toVec().map { it.asVec() }.filter { it[0] == "expiration" }
    private fun pollNote(): Note {
        val tags = listOf(listOf("option", "a", "Yes"), listOf("option", "b", "No")).map { Tag.parse(it) }
        return NoteMapper.note(EventBuilder(Kind(1068u), "Q?").tags(tags).signWithKeys(alice))!!
    }

    @Test
    fun `post, reply, quote and comment carry one expiration tag of now plus the lifetime`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e, now = { 1000 })
        val parent = EventBuilder.textNote("parent").signWithKeys(alice).also { e.save(it) }
        val parentNote = NoteMapper.note(parent)!!
        val ids = listOf(
            repo.post("hi", lifetime = 3600).eventId,
            repo.reply("re", parentNote, lifetime = 3600).eventId,
            repo.quote("q", parentNote, lifetime = 3600).eventId,
            repo.comment("c", pollNote(), lifetime = 3600).eventId,
        )
        ids.forEach { assertEquals(listOf(listOf("expiration", "4600")), expirations(e, it)) }
        e.close()
    }

    @Test
    fun `without a lifetime none of them carries an expiration tag`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e, now = { 1000 })
        val parent = EventBuilder.textNote("parent").signWithKeys(alice).also { e.save(it) }
        val parentNote = NoteMapper.note(parent)!!
        val ids = listOf(
            repo.post("hi").eventId,
            repo.reply("re", parentNote).eventId,
            repo.quote("q", parentNote).eventId,
            repo.comment("c", pollNote()).eventId,
        )
        ids.forEach { assertEquals(emptyList<List<String>>(), expirations(e, it)) }
        e.close()
    }

    @Test
    fun `like, react and repost carry no expiration tag`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e, now = { 1000 })
        val note = EventBuilder.textNote("n").signWithKeys(alice).also { e.save(it) }
        val n = NoteMapper.note(note)!!
        listOf(repo.like(n), repo.react(n, "🔥"), repo.repost(n)).forEach { assertEquals(emptyList<List<String>>(), expirations(e, it.eventId)) }
        e.close()
    }

    @Test
    fun `delete and withdraw carry no expiration tag`() = runTest {
        SilentWsRelay(acceptEvents = true).use { relay ->
            val e = engine(listOf(relay.url))
            e.connect()
            assertTrue(awaitTrue { e.connectedNormalRelayUrls().isNotEmpty() }, "loopback relay never connected")
            val repo = NostrPublishRepository(e, now = { 1000 })
            val n = NoteMapper.note(EventBuilder.textNote("n").signWithKeys(me).also { e.save(it) })!!
            repo.like(n)
            val withdrawn = repo.withdraw(n.id, 7)!!
            val deleted = repo.delete(n)
            assertEquals(emptyList<List<String>>(), expirations(e, withdrawn.eventId))
            assertEquals(emptyList<List<String>>(), expirations(e, deleted.eventId))
            e.close()
        }
    }

    @Test
    fun `a poll carries the expiration tag only with a lifetime`() = runTest {
        val e = engine()
        val repo = NostrPollRepository(e, powBits = { 0 }, now = { 1000 })
        val with = repo.create("Q", listOf("a", "b"), 1_900_000_000L, lifetime = 3600)
        val without = repo.create("Q", listOf("a", "b"), 1_900_000_000L)
        assertEquals(listOf(listOf("expiration", "4600")), expirations(e, with.eventId))
        assertEquals(emptyList<List<String>>(), expirations(e, without.eventId))
        e.close()
    }

    @Test
    fun `a lifetime of zero or less throws before anything is signed`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e, now = { 1000 })
        val polls = NostrPollRepository(e, powBits = { 0 }, now = { 1000 })
        val parentNote = NoteMapper.note(EventBuilder.textNote("parent").signWithKeys(alice).also { e.save(it) })!!
        for (bad in listOf(0L, -1L)) {
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { repo.post("x", lifetime = bad) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { repo.reply("x", parentNote, lifetime = bad) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { repo.quote("x", parentNote, lifetime = bad) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { repo.comment("x", pollNote(), lifetime = bad) } }
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { polls.create("x", listOf("a", "b"), 1_900_000_000L, lifetime = bad) } }
        }
        e.close()
    }
}
