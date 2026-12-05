package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.model.NoteMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Filter
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.nio.file.Path

/** Backlog 136, NIP-40: [Withdrawn] also keeps notes whose `expiration` has passed off every list and out of the database. */
class ExpiredTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private val now = 1000L

    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
    private fun exp(value: String) = Tag.parse(listOf("expiration", value))
    private fun note(text: String, vararg tags: Tag): Event = EventBuilder.textNote(text).tags(tags.toList()).signWithKeys(alice)
    private suspend fun shown(e: NostrEngine, events: List<Event>): List<String> =
        Withdrawn.filterDecoded(e, events.map { it to NoteMapper.decoded(it) }, now).map { it.second.content }

    /**
     * Observed with the bundled nostr-sdk LMDB database: an event whose expiration is already past (in real time) is
     * stored, and both `eventById` and `query` return it. The library neither refuses nor hides it, so the app's
     * filter has to (it is needed anyway: a note can expire after it was stored).
     */
    @Test
    fun library_behaviour() = runTest {
        val e = engine()
        val expired = note("expired", exp((System.currentTimeMillis() / 1000 - 60).toString()))
        e.save(expired)
        assertNotNull(e.eventById(expired.id().toHex()))
        assertEquals(1, e.query(Filter().id(expired.id())).size)
        e.close()
    }

    @Test
    fun `a note goes from the second its expiration names, a later one, none and an unreadable one stay`() = runTest {
        val e = engine()
        val events = listOf(note("999", exp("999")), note("1000", exp("1000")), note("1001", exp("1001")), note("none"), note("soon", exp("soon")))
        assertEquals(listOf("1001", "none", "soon"), shown(e, events))
        e.close()
    }

    @Test
    fun `a repost of an expired original goes with it, embedded or named by e`() = runTest {
        val e = engine()
        val original = note("original", exp("999"))
        val repost = EventBuilder.repost(original, null).signWithKeys(bob)
        val generic = EventBuilder(Kind(16u), original.asJson())
            .tags(listOf(Tag.parse(listOf("e", original.id().toHex())), Tag.parse(listOf("k", "1")))).signWithKeys(bob)
        // final review M8: the original is not stored, so only the embedded copy can judge these two
        assertEquals(emptyList<String>(), shown(e, listOf(repost, generic)))
        e.save(original)
        val bare = EventBuilder(Kind(6u), "bare").tags(listOf(Tag.parse(listOf("e", original.id().toHex())))).signWithKeys(bob)
        val kept = note("kept", exp("1001"))
        e.save(kept)
        val bareKept = EventBuilder(Kind(6u), "bare kept").tags(listOf(Tag.parse(listOf("e", kept.id().toHex())))).signWithKeys(bob)
        assertEquals(listOf("bare kept"), shown(e, listOf(bare, bareKept)))
        e.close()
    }

    @Test
    fun `a generic repost of an article is not judged by its e tag, its own expiration counts`() = runTest {
        val e = engine()
        val expired = note("expired", exp("999")); e.save(expired)
        fun articleRepost(content: String, vararg extra: Tag) = EventBuilder(Kind(16u), content).tags(
            listOf(
                Tag.parse(listOf("a", "30023:${alice.publicKey().toHex()}:essay")),
                Tag.parse(listOf("e", expired.id().toHex())),
                Tag.parse(listOf("k", "30023")),
            ) + extra,
        ).signWithKeys(bob)
        assertEquals(listOf("stays"), shown(e, listOf(articleRepost("stays"), articleRepost("own expiration", exp("999")))))
        e.close()
    }

    @Test
    fun `the tag counts for every kind the filter sees`() = runTest {
        val e = engine()
        val target = note("target")
        val like = EventBuilder.reaction(target, "+").tags(listOf(exp("999"))).signWithKeys(bob)
        val comment = EventBuilder(Kind(1111u), "comment").tags(listOf(Tag.parse(listOf("e", target.id().toHex())), exp("999"))).signWithKeys(bob)
        assertEquals(listOf("target"), shown(e, listOf(target, like, comment)))
        e.close()
    }

    @Test
    fun `an expired event is deleted from the database in the background and counts as withdrawn`() = runTest {
        val e = engine()
        val expired = note("expired", exp("999")); e.save(expired)
        val kept = note("kept", exp("1001")); e.save(kept)
        assertEquals(listOf("kept"), shown(e, listOf(expired, kept)))
        assertTrue(awaitTrue(2000) { e.eventById(expired.id().toHex()) == null }, "the expired note is still stored")
        assertNotNull(e.eventById(kept.id().toHex()))
        assertTrue(Withdrawn.isWithdrawn(e, expired)) // 999 is long past in real time too
        e.close()
    }

    @Test
    fun `final review I1, a bare repost goes with an expired original in the same list, also one not stored`() = runTest {
        val e = engine()
        val original = note("original", exp("999")) // never stored: only the list holds it
        val bare = EventBuilder(Kind(6u), "bare").tags(listOf(Tag.parse(listOf("e", original.id().toHex())))).signWithKeys(bob)
        assertEquals(emptyList<String>(), shown(e, listOf(original, bare)))
        e.close()
    }

    @Test
    fun `final review I1, after the delete a bare repost of the expired original still goes`() = runTest {
        val e = engine()
        val original = note("original", exp("999")); e.save(original)
        assertEquals(emptyList<String>(), shown(e, listOf(original)))
        assertTrue(awaitTrue(2000) { e.eventById(original.id().toHex()) == null }, "the expired note is still stored")
        val bare = EventBuilder(Kind(6u), "bare").tags(listOf(Tag.parse(listOf("e", original.id().toHex())))).signWithKeys(bob)
        val generic = EventBuilder(Kind(16u), "").tags(listOf(Tag.parse(listOf("e", original.id().toHex())), Tag.parse(listOf("k", "1")))).signWithKeys(bob)
        assertEquals(emptyList<String>(), shown(e, listOf(bare, generic)))
        // the feed's mapping shows no «not available» card (and so asks no relay for the original)
        assertTrue(NoteLoader.notes(e, listOf(bare, generic)).isEmpty())
        e.close()
    }

    @Test
    fun `final review I1, the thread knows an expired note is gone after the delete`() = runTest {
        val e = engine()
        val original = note("original", exp("999")); e.save(original)
        val threads = NostrThreadRepository(e)
        assertTrue(threads.withdrawn(original.id().toHex()))
        assertTrue(awaitTrue(2000) { e.eventById(original.id().toHex()) == null }, "the expired note is still stored")
        assertTrue(threads.withdrawn(original.id().toHex()), "after the delete the expired root counts as missing: a comment would go out")
        e.close()
    }

    @Test
    fun `final review I1, a walk above a reply does not wait for a known expired parent`() = runTest {
        val e = engine()
        val parent = note("parent", exp("999")); e.save(parent)
        val reply = EventBuilder.textNoteReply("reply", parent, parent, null).signWithKeys(bob); e.save(reply)
        assertEquals(emptyList<String>(), shown(e, listOf(parent)))
        assertTrue(awaitTrue(2000) { e.eventById(parent.id().toHex()) == null }, "the expired note is still stored")
        val walk = NostrConversationRepository(e).localAncestors(NoteMapper.note(reply)!!)
        assertEquals(emptySet<String>(), walk.missing, "a known expired parent would be asked of the relays again")
        assertEquals(listOf<Slot>(Slot.Unavailable(parent.id().toHex())), walk.ancestors)
        e.close()
    }

    @Test
    fun `S1, a repost cannot make a real note expire with a duplicated member in its content`() = runTest {
        val e = engine()
        val victim = note("victim, never expires"); e.save(victim)
        val id = victim.id().toHex()
        val json = victim.asJson()
        val extra = "\"tags\":[[\"expiration\",\"1\"]]"
        // a first-wins and a last-wins parser would disagree on the tags. Observed 2026-12-05: the bundled rust-nostr refuses
        // both (a duplicate member is a parse error), so such a repost is judged by its `e` tag and the stored victim; should
        // a later library accept one, the expiry of an embedded original is read from the verified event, never the raw content
        val crafted = listOf("{" + extra + "," + json.drop(1), json.dropLast(1) + "," + extra + "}")
        for (content in crafted) {
            val repost = EventBuilder(Kind(6u), content).tags(listOf(Tag.parse(listOf("e", id)))).signWithKeys(bob)
            assertEquals(listOf(content), shown(e, listOf(repost)), "the repost of a note that never expires stays")
        }
        withContext(Dispatchers.IO) { delay(300) } // a delete would run in the background
        assertNotNull(e.eventById(id), "the victim's note was deleted")
        assertTrue(!e.knownExpired(id), "the victim's note is in the expired-id set")
        assertEquals(listOf("victim, never expires"), shown(e, listOf(victim)))
        e.close()
    }

    @Test
    fun `R2, an embedded expired original whose tag name is written with an escape still takes its repost along`() = runTest {
        val e = engine()
        val original = note("original", exp("999")) // not stored: only the embedded copy can judge
        val escaped = original.asJson().replace("\"expiration\"", "\"\\u0065xpiration\"")
        assertTrue(escaped != original.asJson() && !escaped.contains("\"expiration\""))
        assertNotNull(NoteMapper.verifiedEmbedded(escaped, original.id().toHex()), "the escaped copy still verifies")
        val repost = EventBuilder(Kind(6u), escaped).tags(listOf(Tag.parse(listOf("e", original.id().toHex())))).signWithKeys(bob)
        assertEquals(emptyList<String>(), shown(e, listOf(repost)))
        e.close()
    }

    @Test
    fun `final review I2, an event of a kind the feature does not cover stays, also in the database`() = runTest {
        val e = engine()
        // a tip intent's expiration is its payment window, not a wish to disappear
        val intent = EventBuilder(Kind(9738u), "intent").tags(listOf(exp("999"))).signWithKeys(alice); e.save(intent)
        val wrap = EventBuilder(Kind(1059u), "wrap").tags(listOf(exp("999"))).signWithKeys(alice); e.save(wrap)
        assertEquals(listOf("intent", "wrap"), shown(e, listOf(intent, wrap)))
        withContext(Dispatchers.IO) { delay(300) } // the delete would run in the background
        assertNotNull(e.eventById(intent.id().toHex()))
        assertNotNull(e.eventById(wrap.id().toHex()))
        e.close()
    }
}
