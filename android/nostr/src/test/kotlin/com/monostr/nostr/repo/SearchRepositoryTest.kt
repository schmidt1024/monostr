package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.connectedEngine
import com.monostr.nostr.model.Profile
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Metadata
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path
import java.time.Duration

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SearchRepositoryTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.parse("0000000000000000000000000000000000000000000000000000000000000001")
    private val alice = Keys.generate()
    private val bob = Keys.generate()

    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())

    private fun meta(keys: Keys, json: String) = EventBuilder.metadata(Metadata.fromJson(json)).signWithKeys(keys)
    private fun note(keys: Keys, text: String, at: Long, tags: List<String> = emptyList()) =
        EventBuilder.textNote(text).tags(tags.map { Tag.hashtag(it) }).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(keys)

    @Test
    fun `local people match name, display name and nip05 case-insensitively`() = runTest {
        val e = engine()
        e.save(meta(alice, """{"name":"alice","display_name":"Alice Wonder","nip05":"alice@x.org"}"""))
        e.save(meta(bob, """{"name":"bobby","display_name":"Bob"}"""))
        val repo = NostrSearchRepository(e, Duration.ofMillis(200))
        assertEquals(listOf(alice.publicKey().toHex()), repo.profilesLocal("WONDER").map { it.pubkey })
        assertEquals(listOf(alice.publicKey().toHex()), repo.profilesLocal("x.org").map { it.pubkey })
        assertEquals(setOf(alice.publicKey().toHex(), bob.publicKey().toHex()), repo.profilesLocal("o").map { it.pubkey }.toSet())
        assertTrue(repo.profilesLocal("zzz").isEmpty())
    }

    @Test
    fun `stored people are read once per session, profiles that change later are found`() = runTest {
        val e = engine()
        e.save(meta(alice, """{"name":"alice"}"""))
        val updates = MutableSharedFlow<Map<String, Profile>>(extraBufferCapacity = 4)
        val repo = NostrSearchRepository(e, Duration.ofMillis(200), profileUpdates = updates, scope = backgroundScope)
        runCurrent()
        assertEquals(listOf(alice.publicKey().toHex()), repo.profilesLocal("ali").map { it.pubkey })
        // F6: every stored kind 0 was read and parsed on every search; now once, then kept current by the updates
        e.save(meta(bob, """{"name":"alina"}"""))
        val carol = Keys.generate().publicKey().toHex()
        updates.emit(mapOf(carol to Profile(carol, "alissa", null, null, null, null))); runCurrent()
        assertEquals(setOf(alice.publicKey().toHex(), carol), repo.profilesLocal("ali").map { it.pubkey }.toSet())
        // Review Focus: a changed profile is found under the new name only
        updates.emit(mapOf(carol to Profile(carol, "carol", null, null, null, null))); runCurrent()
        assertEquals(listOf(alice.publicKey().toHex()), repo.profilesLocal("ali").map { it.pubkey })
        assertEquals(listOf(carol), repo.profilesLocal("carol").map { it.pubkey })
    }

    @Test
    fun `stored hashtag notes are read without a relay`() = runTest {
        SilentWsRelay(recordRequests = true).use { relay ->
            val e = connectedEngine(dir, relay)
            e.save(note(alice, "xmr day", 1000, listOf("monero")))
            val repo = NostrSearchRepository(e, Duration.ofSeconds(5))
            assertEquals(listOf("xmr day"), repo.hashtagLocal("Monero").map { it.content })
            assertTrue(relay.requests.none { "\"#t\"" in it }, "asked: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `profiles without search relays are the local ones and carry no error`() = runTest {
        val e = engine()
        e.save(meta(alice, """{"name":"alice"}"""))
        val repo = NostrSearchRepository(e, Duration.ofMillis(200))
        val out = repo.profiles("ali", emptyList())
        assertEquals(listOf(alice.publicKey().toHex()), out.items.map { it.pubkey })
        assertNull(out.error)
    }

    @Test
    fun `a dead search relay keeps the local people and yields no notes`() = runTest {
        val e = engine()
        e.save(meta(alice, """{"name":"alice"}"""))
        val repo = NostrSearchRepository(e, Duration.ofMillis(300))
        val people = repo.profiles("ali", listOf("ws://127.0.0.1:9"))
        assertEquals(listOf(alice.publicKey().toHex()), people.items.map { it.pubkey })
        assertTrue(people.error is SearchRelayUnreachableException)
        val notes = repo.notes("anything", listOf("ws://127.0.0.1:9"))
        assertTrue(notes.items.isEmpty())
        assertTrue(notes.error is SearchRelayUnreachableException)
        repo.detach(listOf("ws://127.0.0.1:9"))
        assertTrue(e.temporaryRelayUrls().isEmpty())
    }

    @Test
    fun `an old profile from a search relay never replaces a newer one in the index`() = runTest {
        val e = engine()
        val at = { s: Long -> Timestamp.fromSecs(s.toULong()) }
        e.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alicenew"}""")).customCreatedAt(at(2000)).signWithKeys(alice))
        val old = EventBuilder.metadata(Metadata.fromJson("""{"name":"aliceold"}""")).customCreatedAt(at(1000)).signWithKeys(alice)
        SilentWsRelay(serve = listOf(old.asJson())).use { r ->
            val repo = NostrSearchRepository(e, Duration.ofSeconds(2))
            repo.profiles("aliceold", listOf(r.url))
            assertTrue(repo.profilesLocal("aliceold").isEmpty())
            assertEquals(listOf(alice.publicKey().toHex()), repo.profilesLocal("alicenew").map { it.pubkey })
        }
    }

    @Test
    fun `a search relay stays attached across two searches within one attach-detach session`() = runTest {
        val e = engine()
        SilentWsRelay().use { r ->
            val repo = NostrSearchRepository(e, Duration.ofMillis(300))
            repo.attach(listOf(r.url))
            repo.profiles("x", listOf(r.url))
            repo.notes("x", listOf(r.url))
            // profiles()/notes() each release their own fetchFrom-triggered attach again
            // (task-10 review round 1): the relay must still be held by the outer attach() alone.
            assertEquals(listOf(r.url), e.temporaryRelayUrls())
            repo.detach(listOf(r.url))
            assertTrue(e.temporaryRelayUrls().isEmpty())
        }
    }

    @Test
    fun `hashtag reads local notes newest first and pages with until`() = runTest {
        val e = engine()
        e.save(note(alice, "one #Monero", 1000, listOf("monero")))
        e.save(note(bob, "two", 2000, listOf("monero")))
        e.save(note(bob, "other", 3000, listOf("bitcoin")))
        val repo = NostrSearchRepository(e, Duration.ofMillis(200))
        assertEquals(listOf("two", "one #Monero"), repo.hashtag("monero").items.map { it.content })
        assertEquals(listOf("one #Monero"), repo.hashtag("monero", until = 1999).items.map { it.content })
        assertTrue(repo.hashtag("nothing").items.isEmpty())
    }

    @Test
    fun `hashtag matches mixed case tags`() = runTest {
        val e = engine()
        e.save(note(alice, "one #Monero", 1000, listOf("monero")))
        e.save(note(bob, "two #bitcoin", 2000, listOf("bitcoin")))
        val repo = NostrSearchRepository(e, Duration.ofMillis(200))
        assertEquals(listOf("one #Monero"), repo.hashtag("MONERO").items.map { it.content })
        assertEquals(listOf("two #bitcoin"), repo.hashtag("BITCOIN").items.map { it.content })
    }

    @Test
    fun `neither the note search nor a hashtag list asks for or reads highlights`() = runTest {
        // backlog 137: highlights show in feeds and profiles only; a search or hashtag list stays kind 1
        SilentWsRelay(answerEose = true, recordRequests = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val highlight = EventBuilder(Kind(9802u), "a passage on monero").tags(listOf(Tag.hashtag("monero")))
                .customCreatedAt(Timestamp.fromSecs(2000u)).signWithKeys(alice)
            e.save(highlight)
            e.save(note(alice, "xmr day", 1000, listOf("monero")))
            val repo = NostrSearchRepository(e, Duration.ofSeconds(2))
            assertEquals(listOf("xmr day"), repo.hashtagLocal("monero").map { it.content })
            assertEquals(listOf("xmr day"), repo.hashtag("monero").items.map { it.content })
            repo.notes("monero", listOf(relay.url))
            val kinds = relay.requests.flatMap { req ->
                kotlinx.serialization.json.Json.parseToJsonElement(req).let { it as kotlinx.serialization.json.JsonArray }.drop(2)
                    .mapNotNull { (it as kotlinx.serialization.json.JsonObject)["kinds"] as? kotlinx.serialization.json.JsonArray }
                    .flatten().map { it.toString().toInt() }
            }
            // both REQs went out (the #t list and the NIP-50 search), each for kind 1 alone
            assertTrue(relay.requests.any { "\"#t\"" in it } && relay.requests.any { "\"search\"" in it }, "asked: ${relay.requests}")
            assertEquals(setOf(1), kinds.toSet(), "asked: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `a note search drops a note the database knows as withdrawn`() = runTest {
        // a guard: rust-nostr's relay layer already skips an event the database marked deleted
        val withdrawn = note(alice, "monero withdrawn", 1000)
        val kept = note(alice, "monero kept", 2000)
        SilentWsRelay(serve = listOf(withdrawn.asJson(), kept.asJson())).use { relay ->
            val e = engine()
            e.save(withdrawn)
            e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", withdrawn.id().toHex())), Tag.parse(listOf("k", "1")))).signWithKeys(alice))
            val repo = NostrSearchRepository(e, Duration.ofSeconds(3))
            assertEquals(listOf("monero kept"), repo.notes("monero", listOf(relay.url)).items.map { it.content })
            e.close()
        }
    }
}
