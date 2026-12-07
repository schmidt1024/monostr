package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.connectedEngine
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.untilFirst
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Contact
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Nip19Event
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Backlog 137, part 1: a NIP-84 highlight (kind 9802) is fetched, shown, answered and reposted where a poll or a picture post is. */
class HighlightsInRepositoriesTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private val aliceHex = alice.publicKey().toHex()
    private val bobHex = bob.publicKey().toHex()

    private companion object { val SOURCE_NOTE = "c".repeat(64) }

    private val pageKinds = setOf(1, 6, 1068, 20, 21, 22, 16, 9802)

    private suspend fun engine(): NostrEngine = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
    private suspend fun tags(e: NostrEngine, id: String) = e.eventById(id)!!.tags().toVec().map { it.asVec() }
    private fun Event.hex() = id().toHex()
    private fun Event.kindInt() = kind().asU16().toInt()

    private fun event(keys: Keys, kind: Int, content: String, at: Long, tags: List<List<String>> = emptyList()): Event =
        EventBuilder(Kind(kind.toUShort()), content).tags(tags.map { Tag.parse(it) }).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(keys)

    /** A highlight of one of Bob's articles, as other clients write it: `a` source, `p` of the article's author, a comment. */
    private fun highlight(keys: Keys = alice, at: Long = 1500, passage: String = "passage $at") = event(
        keys, 9802, passage, at,
        listOf(listOf("a", "30023:$bobHex:post"), listOf("p", bobHex), listOf("comment", "worth reading")),
    )

    /** A highlight of a note, as other clients write it: one unmarked `e` (which NIP-10 would read as a reply) and a `p`. */
    private fun noteHighlight(keys: Keys = alice, at: Long = 1500, passage: String = "from a note $at") = event(
        keys, 9802, passage, at, listOf(listOf("e", SOURCE_NOTE), listOf("p", bobHex)),
    )

    private suspend fun savedHighlight(e: NostrEngine, keys: Keys = alice): Note = highlight(keys).also { e.save(it) }.let { NoteMapper.note(it)!! }

    private fun note(keys: Keys = alice, text: String, at: Long) = event(keys, 1, text, at)

    private fun contacts() = EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me)

    private fun filters(relay: SilentWsRelay, from: Int = 0): List<JsonObject> =
        relay.requests.drop(from).flatMap { req -> Json.parseToJsonElement(req).jsonArray.drop(2).map { it.jsonObject } }

    private fun kinds(f: JsonObject) = f["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }?.toSet()

    private fun comment(text: String, root: Event, parent: Event, at: Long, keys: Keys = bob) = EventBuilder(Kind(1111u), text).tags(listOf(
        listOf("E", root.hex()), listOf("K", root.kindInt().toString()), listOf("P", root.author().toHex()),
        listOf("e", parent.hex()), listOf("k", parent.kindInt().toString()), listOf("p", parent.author().toHex()),
    ).map { Tag.parse(it) }).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(keys)

    @Test
    fun `the page filter and the live subscription hold kind 9802`() = runTest {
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
            val lists = CopyOnWriteArrayList<List<Note>>()
            scope.launch { repo.live().collect { lists += it } }
            try {
                assertTrue(awaitTrue { filters(relay).any { it["since"] != null && kinds(it) == pageKinds + 5 } }, "no live REQ for ${pageKinds + 5}: ${relay.requests}")
                // the live check takes the kind too: a highlight that arrives later shows without a refresh
                val now = System.currentTimeMillis() / 1000
                val live = noteHighlight(at = now, passage = "live passage").asJson()
                assertTrue(awaitTrue { relay.push(live); lists.lastOrNull()?.any { it.highlight?.passage == "live passage" } == true }, "the live highlight never showed: $lists")
                // its `e` names the source note: a root post, not a reply
                assertTrue(lists.last().single { it.highlight?.passage == "live passage" }.let { isRoot(it) && it.quotedId == SOURCE_NOTE })
            } finally {
                scope.cancel(); e.close()
            }
        }
    }

    @Test
    fun `a followed author's highlight sits in the home page in its place by time`() = runTest {
        val e = engine()
        e.save(contacts())
        val older = note(text = "older", at = 1000).also { e.save(it) }
        val hl = highlight(at = 1500).also { e.save(it) }
        val ofNote = noteHighlight(at = 1700).also { e.save(it) }
        val newer = note(text = "newer", at = 2000).also { e.save(it) }
        val notes = NostrFeedRepository(e).notes()
        assertEquals(listOf(newer, ofNote, hl, older).map { it.hex() }, notes.map { it.id })
        assertEquals("passage 1500", notes[2].highlight?.passage)
        // the highlight of a note is a root post: its unmarked `e` is the source, not a parent
        assertTrue(isRoot(notes[1]), "${notes[1]}")
        assertEquals(SOURCE_NOTE, notes[1].quotedId)
        e.close()
    }

    @Test
    fun `a list feed holds a highlight of a note as a root post`() = runTest {
        val e = engine()
        val ofNote = noteHighlight(at = 1500).also { e.save(it) }
        val notes = NostrFeedRepository(e).notes(FeedSource.Authors(listOf(aliceHex)))
        assertEquals(listOf(ofNote.hex()), notes.map { it.id })
        assertTrue(isRoot(notes.single()))
        e.close()
    }

    @Test
    fun `a muted author's highlight is not in the feed`() = runTest {
        val e = engine()
        e.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null), Contact(bob.publicKey(), null, null))).signWithKeys(me))
        val hl = highlight(at = 1500).also { e.save(it) }
        val bobs = note(bob, "bob", 1000).also { e.save(it) }
        // control: unmuted, the highlight is there
        assertEquals(listOf(hl.hex(), bobs.hex()), NostrFeedRepository(e).notes().map { it.id })
        val repo = NostrFeedRepository(e, excluded = { setOf(aliceHex) })
        assertEquals(listOf(bobs.hex()), repo.notes().map { it.id })
        e.close()
    }

    @Test
    fun `a highlight dated far ahead is left out`() = runTest {
        val e = engine()
        e.save(contacts())
        val now = System.currentTimeMillis() / 1000
        val shown = highlight(at = now - 60).also { e.save(it) }
        highlight(at = now + 86_400).also { e.save(it) }
        assertEquals(listOf(shown.hex()), NostrFeedRepository(e).notes().map { it.id })
        e.close()
    }

    @Test
    fun `a highlight its author withdrew is gone, also when stored after the request`() = runTest {
        val e = engine()
        e.save(contacts())
        val kept = highlight(at = 1400).also { e.save(it) }
        val withdrawn = highlight(at = 1500)
        e.save(event(alice, 5, "", 1600, listOf(listOf("e", withdrawn.hex()), listOf("k", "9802"))))
        e.save(withdrawn)
        val repo = NostrFeedRepository(e)
        assertEquals(listOf(kept.hex()), repo.notes().map { it.id })
        assertEquals(listOf(kept.hex()), repo.profileNotes(aliceHex, ProfileSection.POSTS, 20, fetch = false).map { it.id })
        assertTrue(Withdrawn.isWithdrawn(e, withdrawn))
        e.close()
    }

    @Test
    fun `a highlight past its expiration is left out`() = runTest {
        val e = engine()
        e.save(contacts())
        val now = System.currentTimeMillis() / 1000
        val kept = highlight(at = now - 120).also { e.save(it) }
        event(alice, 9802, "gone", now - 60, listOf(listOf("expiration", "${now - 30}"))).also { e.save(it) }
        assertEquals(listOf(kept.hex()), NostrFeedRepository(e).notes().map { it.id })
        e.close()
    }

    @Test
    fun `profile posts hold a highlight, replies and reposts do not`() = runTest {
        val e = engine()
        val hl = highlight(at = 1000).also { e.save(it) }
        // a highlight of a note: its unmarked `e` must not make it a reply
        val ofNote = noteHighlight(at = 1100).also { e.save(it) }
        val plain = note(text = "plain", at = 1200).also { e.save(it) }
        val repo = NostrFeedRepository(e)
        assertEquals(listOf(plain, ofNote, hl).map { it.hex() }, repo.profileNotes(aliceHex, ProfileSection.POSTS, 20, fetch = false).map { it.id })
        assertTrue(repo.profileNotes(aliceHex, ProfileSection.REPLIES, 20, fetch = false).isEmpty())
        assertTrue(repo.profileNotes(aliceHex, ProfileSection.REPOSTS, 20, fetch = false).isEmpty())
        // an older page of the tab asks for the same kinds (none connected here: the database answers)
        assertEquals(listOf(ofNote, hl).map { it.hex() }, repo.moreProfileNotes(aliceHex, ProfileSection.POSTS, before = 1199, limit = 20).map { it.id })
        e.close()
    }

    @Test
    fun `a profile refresh asks for 9802`() = runTest {
        SilentWsRelay(answerEose = true, recordRequests = true).use { relay ->
            val e = connectedEngine(dir, relay, me.secretKey().toHex())
            NostrFeedRepository(e).refreshProfile(aliceHex)
            val asked = filters(relay).filter { it["authors"] != null }.mapNotNull { kinds(it) }
            assertTrue(setOf(1, 1068, 20, 21, 22, 9802) in asked, "no posts REQ with 9802: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `a blank highlight is not in the page`() = runTest {
        val e = engine()
        e.save(contacts())
        val shown = highlight(at = 1400).also { e.save(it) }
        highlight(at = 1500, passage = "  \n ").also { e.save(it) }
        val repo = NostrFeedRepository(e)
        assertEquals(listOf(shown.hex()), repo.notes().map { it.id })
        assertEquals(listOf(shown.hex()), repo.profileNotes(aliceHex, ProfileSection.POSTS, 20, fetch = false).map { it.id })
        e.close()
    }

    @Test
    fun `a highlight's thread shows its 1111 comments`() = runTest {
        val e = engine()
        val root = highlight(at = 1000).also { e.save(it) }
        val first = comment("first", root, root, 1100)
        val second = comment("second", root, root, 1200, me)
        val answer = comment("answer", root, first, 1300, me)
        // stored out of order: the view sorts by time
        e.save(answer); e.save(second); e.save(first)
        val view = NostrThreadRepository(e).observe(root.hex()).untilFirst { it.replies.size == 3 }.last()
        assertEquals(root.hex(), view.root?.id)
        assertEquals(9802, view.root?.kind)
        assertEquals(listOf(first.hex(), second.hex(), answer.hex()), view.replies.map { it.id })
        e.close()
    }

    @Test
    fun `a highlight of a note is no reply in that note's thread`() = runTest {
        val e = engine()
        val source = note(bob, "quotable", 1000).also { e.save(it) }
        event(alice, 9802, "quotable", 1100, listOf(listOf("e", source.hex()), listOf("p", bobHex))).also { e.save(it) }
        val reply = EventBuilder.textNoteReply("agreed", source, source, null).customCreatedAt(Timestamp.fromSecs(1200u)).signWithKeys(me).also { e.save(it) }
        val view = NostrThreadRepository(e).observe(source.hex()).untilFirst { it.replies.isNotEmpty() }.last()
        assertEquals(listOf(reply.hex()), view.replies.map { it.id })
        e.close()
    }

    @Test
    fun `a reply to a highlight is a 1111 with K and k 9802`() = runTest {
        val e = engine(); val repo = NostrPublishRepository(e); val hl = savedHighlight(e)
        val top = repo.comment("my take", hl)
        assertEquals(1111, e.eventById(top.eventId)!!.kindInt())
        assertEquals(
            listOf(listOf("E", hl.id), listOf("K", "9802"), listOf("P", aliceHex), listOf("e", hl.id), listOf("k", "9802"), listOf("p", aliceHex)),
            tags(e, top.eventId),
        )
        // the comment reads back as one under the highlight
        assertEquals(hl.id, NoteMapper.note(e.eventById(top.eventId)!!)!!.commentRootId)
        e.close()
    }

    @Test
    fun `an answer to a comment under a highlight keeps the highlight as root`() = runTest {
        val e = engine(); val repo = NostrPublishRepository(e); val hl = savedHighlight(e)
        val theirs = EventBuilder(Kind(1111u), "hm").tags(listOf(
            listOf("E", hl.id), listOf("K", "9802"), listOf("P", aliceHex), listOf("e", hl.id), listOf("k", "9802"), listOf("p", aliceHex),
        ).map { Tag.parse(it) }).signWithKeys(bob)
        e.save(theirs)
        val parent = NoteMapper.note(theirs)!!
        val reply = repo.comment("thanks", hl, parent)
        assertEquals(
            listOf(listOf("E", hl.id), listOf("K", "9802"), listOf("P", aliceHex), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bobHex)),
            tags(e, reply.eventId),
        )
        e.close()
    }

    @Test
    fun `a like of a highlight is a kind 7 with e, p and k 9802 as it goes out`() = runTest {
        val e = engine(); val repo = NostrPublishRepository(e); val hl = savedHighlight(e)
        val r = repo.like(hl)
        val ev = e.eventById(r.eventId)!!
        assertEquals(7, ev.kindInt())
        assertEquals("+", ev.content())
        // the article source's `a` must not turn it into a like of the article
        assertEquals(listOf(listOf("e", hl.id, "", aliceHex), listOf("p", aliceHex), listOf("k", "9802")), tags(e, r.eventId))
        e.close()
    }

    @Test
    fun `a repost of a highlight is kind 16 with e, p, k 9802 and no content`() = runTest {
        val e = engine(); val repo = NostrPublishRepository(e); val hl = savedHighlight(e)
        val rp = repo.repost(hl)
        val ev = e.eventById(rp.eventId)!!
        assertEquals(16, ev.kindInt())
        assertEquals("", ev.content())
        assertEquals(listOf(listOf("e", hl.id), listOf("p", aliceHex), listOf("k", "9802")), tags(e, rp.eventId))
        assertEquals(listOf(listOf("e", hl.id, "wss://r.example"), listOf("p", aliceHex), listOf("k", "9802")), eventRepostTags(hl, "wss://r.example"))
        e.close()
    }

    @Test
    fun `a deletion request for an own highlight names k 9802`() = runTest {
        SilentWsRelay(acceptEvents = true).use { relay ->
            val e = connectedEngine(dir, relay, me.secretKey().toHex())
            val ev = highlight(keys = me).also { e.save(it) }
            val r = NostrPublishRepository(e).delete(NoteMapper.note(ev)!!)
            assertTrue(r.sentToAny)
            val sent = relay.events.single { it.contains("\"kind\":5") }.replace(" ", "")
            assertTrue(sent.contains("[\"k\",\"9802\"]"), sent)
            assertTrue(sent.contains("[\"e\",\"${ev.hex()}\"]"), sent)
            e.close()
        }
    }

    @Test
    fun `noteLink of a highlight is an nevent of kind 9802`() = runTest {
        val e = engine(); val hl = savedHighlight(e)
        val link = NostrPublishRepository(e).noteLink(hl)
        assertTrue(link.startsWith("nostr:nevent1"), link)
        val parsed = Nip19Event.fromNostrUri(link)
        assertEquals(Triple(hl.id, aliceHex, 9802), Triple(parsed.eventId().toHex(), parsed.author()?.toHex(), parsed.kind()?.asU16()?.toInt()))
        e.close()
    }

    @Test
    fun `a quoted highlight resolves`() = runTest {
        val e = engine()
        val ev = highlight().also { e.save(it) }
        val found = NostrQuoteRepository(e, scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)).get(ev.hex()) as QuoteResult.Found
        assertEquals("passage 1500", found.note.highlight?.passage)
        e.close()
    }

    @Test
    fun `a kind 16 of a highlight is drawable and shows its original`() = runTest {
        val e = engine()
        val hl = highlight().also { e.save(it) }
        val byId = event(bob, 16, "", 1600, listOf(listOf("e", hl.hex()), listOf("k", "9802"), listOf("p", aliceHex)))
        val shown = NoteLoader.notes(e, listOf(byId)).single()
        assertTrue(shown.drawableRepost)
        assertEquals(9802, shown.repostOf?.kind)
        assertEquals("passage 1500", shown.repostOf?.highlight?.passage)
        // a verified embedded copy is stored and shown as well
        val other = highlight(at = 1700)
        val embedded = event(bob, 16, other.asJson(), 1800, listOf(listOf("e", other.hex()), listOf("k", "9802")))
        assertEquals("passage 1700", NoteLoader.notes(e, listOf(embedded)).single().repostOf?.highlight?.passage)
        assertNotNull(e.eventById(other.hex()))
        // the original not here yet: kept by its `k`, the card waits for it
        val missing = event(bob, 16, "", 1900, listOf(listOf("e", "b".repeat(64)), listOf("k", "9802")))
        assertTrue(NoteLoader.notes(e, listOf(missing)).single().drawableRepost)
        e.close()
    }
}
