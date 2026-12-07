package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.connectedEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Contact
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Backlog 135: the feeds fetch picture posts (20), video posts (21, 22) and generic reposts (16) in the one page filter they had. */
class FeedMediaKindsTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private val aliceHex = alice.publicKey().toHex()

    // backlog 137: highlights (9802) joined the same filter
    private val pageKinds = setOf(1, 6, 1068, 20, 21, 22, 16, 9802)

    private suspend fun engine(): NostrEngine = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())

    private fun event(keys: Keys, kind: Int, content: String, at: Long, tags: List<List<String>> = emptyList()): Event =
        EventBuilder(Kind(kind.toUShort()), content).tags(tags.map { Tag.parse(it) }).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(keys)

    private fun picture(keys: Keys = alice, at: Long, text: String = "view $at") =
        event(keys, 20, text, at, listOf(listOf("title", "Alps"), listOf("imeta", "url https://m.example/$at.jpg", "m image/jpeg")))

    private fun video(keys: Keys = alice, kind: Int = 21, at: Long) =
        event(keys, kind, "clip $at", at, listOf(listOf("imeta", "url https://m.example/$at.mp4", "m video/mp4")))

    private fun note(keys: Keys = alice, text: String, at: Long) = event(keys, 1, text, at)

    private fun contacts() = EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me)

    private fun filters(relay: SilentWsRelay, from: Int = 0): List<JsonObject> =
        relay.requests.drop(from).flatMap { req -> Json.parseToJsonElement(req).jsonArray.drop(2).map { it.jsonObject } }

    private fun kinds(f: JsonObject) = f["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }?.toSet()

    @Test
    fun `the page filter and the live subscription hold picture, video and generic repost kinds`() = runTest {
        SilentWsRelay(answerEose = true, recordRequests = true).use { relay ->
            val e = connectedEngine(dir, relay, me.secretKey().toHex())
            e.save(contacts())
            val repo = NostrFeedRepository(e)
            repo.refresh()
            assertTrue(filters(relay).any { kinds(it) == pageKinds }, "no page REQ for exactly $pageKinds: ${relay.requests}")
            val from = relay.requests.size
            repo.loadMore(before = 5000)
            assertTrue(filters(relay, from).any { kinds(it) == pageKinds }, "no older page REQ for exactly $pageKinds: ${relay.requests}")
            val scope = CoroutineScope(Dispatchers.IO)
            val lists = CopyOnWriteArrayList<List<com.monostr.nostr.model.Note>>()
            scope.launch { repo.live().collect { lists += it } }
            try {
                assertTrue(awaitTrue { filters(relay).any { it["since"] != null && kinds(it) == pageKinds + 5 } }, "no live REQ for ${pageKinds + 5}: ${relay.requests}")
                // the live check takes the new kinds too: a picture post that arrives later shows without a refresh
                val now = System.currentTimeMillis() / 1000
                val live = picture(at = now, text = "live picture").asJson()
                assertTrue(awaitTrue { relay.push(live); lists.lastOrNull()?.any { it.content == "live picture" } == true }, "the live picture post never showed: $lists")
            } finally {
                scope.cancel(); e.close()
            }
        }
    }

    @Test
    fun `a followed author's picture post sits in the home page in its place by time`() = runTest {
        val e = engine()
        e.save(contacts())
        val older = note(text = "older", at = 1000).also { e.save(it) }
        val pic = picture(at = 1500).also { e.save(it) }
        val clip = video(kind = 22, at = 1700).also { e.save(it) }
        val newer = note(text = "newer", at = 2000).also { e.save(it) }
        val notes = NostrFeedRepository(e).notes()
        assertEquals(listOf(newer, clip, pic, older).map { it.id().toHex() }, notes.map { it.id })
        assertEquals("Alps", notes[2].title)
        e.close()
    }

    @Test
    fun `a picture post its author withdrew is gone, also when it is stored after the request`() = runTest {
        val e = engine()
        e.save(contacts())
        val kept = picture(at = 1400).also { e.save(it) }
        val withdrawn = picture(at = 1500)
        e.save(event(alice, 5, "", 1600, listOf(listOf("e", withdrawn.id().toHex()), listOf("k", "20"))))
        e.save(withdrawn)
        val repo = NostrFeedRepository(e)
        assertEquals(listOf(kept.id().toHex()), repo.notes().map { it.id })
        assertEquals(listOf(kept.id().toHex()), repo.profileNotes(aliceHex, ProfileSection.POSTS, 20, fetch = false).map { it.id })
        e.close()
    }

    @Test
    fun `a muted author's picture post is not in the feed`() = runTest {
        val e = engine()
        e.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null), Contact(bob.publicKey(), null, null))).signWithKeys(me))
        val pic = picture(at = 1500).also { e.save(it) }
        val bobs = note(bob, "bob", 1000).also { e.save(it) }
        // control: unmuted, the picture post is there
        assertEquals(listOf(pic.id().toHex(), bobs.id().toHex()), NostrFeedRepository(e).notes().map { it.id })
        val repo = NostrFeedRepository(e, excluded = { setOf(aliceHex) })
        assertEquals(listOf(bobs.id().toHex()), repo.notes().map { it.id })
        e.close()
    }

    @Test
    fun `a video post dated far ahead is left out`() = runTest {
        val e = engine()
        e.save(contacts())
        val now = System.currentTimeMillis() / 1000
        val shown = video(at = now - 60).also { e.save(it) }
        video(at = now + 86_400).also { e.save(it) }
        assertEquals(listOf(shown.id().toHex()), NostrFeedRepository(e).notes().map { it.id })
        e.close()
    }

    @Test
    fun `profile posts hold picture and video roots but no repost, reposts hold kind 6 and 16`() = runTest {
        val e = engine()
        val bobsNote = note(bob, "bob's", 900).also { e.save(it) }
        val poll = event(bob, 1068, "lunch?", 950, listOf(listOf("option", "a", "pizza"), listOf("option", "b", "soup"))).also { e.save(it) }
        val pic = picture(at = 1000).also { e.save(it) }
        val clip = video(at = 1100).also { e.save(it) }
        val plain = note(text = "plain", at = 1200).also { e.save(it) }
        val six = EventBuilder.repost(bobsNote, null).customCreatedAt(Timestamp.fromSecs(1300u)).signWithKeys(alice).also { e.save(it) }
        val ofPoll = event(alice, 16, "", 1400, listOf(listOf("e", poll.id().toHex()), listOf("k", "1068"))).also { e.save(it) }
        val bobHex = bob.publicKey().toHex()
        val ofArticle = event(alice, 16, "", 1500, listOf(listOf("a", "30023:$bobHex:post"), listOf("k", "30023"))).also { e.save(it) }
        val repo = NostrFeedRepository(e)
        assertEquals(listOf(plain, clip, pic).map { it.id().toHex() }, repo.profileNotes(aliceHex, ProfileSection.POSTS, 20, fetch = false).map { it.id })
        assertEquals(listOf(ofArticle, ofPoll, six).map { it.id().toHex() }, repo.profileNotes(aliceHex, ProfileSection.REPOSTS, 20, fetch = false).map { it.id })
        assertTrue(repo.profileNotes(aliceHex, ProfileSection.REPLIES, 20, fetch = false).isEmpty())
        // older pages of the tabs ask the relays for the same kinds (none connected here: the database answers)
        assertEquals(listOf(clip, pic).map { it.id().toHex() }, repo.moreProfileNotes(aliceHex, ProfileSection.POSTS, before = 1199, limit = 20).map { it.id })
        assertEquals(listOf(ofPoll, six).map { it.id().toHex() }, repo.moreProfileNotes(aliceHex, ProfileSection.REPOSTS, before = 1499, limit = 20).map { it.id })
        e.close()
    }

    @Test
    fun `a profile refresh asks for posts and reposts with the new kinds`() = runTest {
        SilentWsRelay(answerEose = true, recordRequests = true).use { relay ->
            val e = connectedEngine(dir, relay, me.secretKey().toHex())
            NostrFeedRepository(e).refreshProfile(aliceHex)
            val asked = filters(relay).filter { it["authors"] != null }.mapNotNull { kinds(it) }
            assertTrue(setOf(1, 1068, 20, 21, 22, 9802) in asked, "no posts REQ: ${relay.requests}")
            assertTrue(setOf(6, 16) in asked, "no reposts REQ: ${relay.requests}")
            e.close()
        }
    }
}
