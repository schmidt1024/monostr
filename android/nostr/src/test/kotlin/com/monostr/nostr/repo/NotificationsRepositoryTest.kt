package com.monostr.nostr.repo

import com.monostr.monero.MoneroKeys
import com.monostr.monero.Network
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.RustConvert
import com.monostr.tips.PaymentInfo
import com.monostr.tips.Watcher
import com.monostr.tips.TipReceipt
import com.monostr.tips.TipType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.connectedEngine
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path

class NotificationsRepositoryTest {
    @TempDir lateinit var dir: Path

    private val me = Keys.parse("0000000000000000000000000000000000000000000000000000000000000001")
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private val watcher = Keys.generate()
    private val otherWatcher = Keys.generate()

    @Test
    fun `lists replies, mentions, reactions and valid tips newest first, never own events`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val meHex = me.publicKey().toHex()
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        // reply (kind 1 with e + p), mention (kind 1 with p only), reaction, receipts
        e.save(EventBuilder.textNoteReply("reply", mine, null, null).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice))
        e.save(EventBuilder.textNote("hey nostr:$meHex").tags(listOf(Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob))
        e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(alice))
        // my own payment info names `watcher`
        val myAddress = MoneroKeys.generate().address(Network.MAINNET)
        e.signAndSend(PaymentInfo.build(myAddress, Watcher.Http("https://watcher.example", watcher.publicKey().toHex()), 50))
        val intentId = "a".repeat(64)
        e.save(RustConvert.toBuilder(TipReceipt.build(mine.id().toHex(), meHex, alice.publicKey().toHex(), 5_000_000_000, intentId, TipType.LIKE, 500)).signWithKeys(watcher))
        e.save(RustConvert.toBuilder(TipReceipt.build(mine.id().toHex(), meHex, bob.publicKey().toHex(), 7_000_000_000, intentId, TipType.LIKE, 600)).signWithKeys(otherWatcher))
        // my own reply to myself is not a notification
        e.save(EventBuilder.textNoteReply("self", mine, null, null).customCreatedAt(Timestamp.fromSecs(700u)).signWithKeys(me))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val items = repo.list()
        assertEquals(listOf(NotificationKind.TIP, NotificationKind.REACTION, NotificationKind.MENTION, NotificationKind.REPLY), items.map { it.kind })
        assertEquals(listOf(500L, 400L, 300L, 200L), items.map { it.createdAt })
        val tip = items[0]
        assertEquals(alice.publicKey().toHex(), tip.from)
        assertEquals(5_000_000_000, tip.amount)
        assertEquals(mine.id().toHex(), tip.noteId)
        assertEquals(mine.id().toHex(), items[1].noteId)
        assertEquals(mine.id().toHex(), items[0].aboutId) // the tip is about my note
        assertEquals("hey nostr:$meHex", items[2].text)
        assertEquals("reply", items[3].text)
        assertEquals(listOf(500L), repo.list().filter { it.createdAt > 450 }.map { it.createdAt })
    }

    @Test
    fun `profile tips have no note and anonymous tips no sender`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val meHex = me.publicKey().toHex()
        e.signAndSend(PaymentInfo.build(MoneroKeys.generate().address(Network.MAINNET), Watcher.Http("https://watcher.example", watcher.publicKey().toHex()), 50))
        e.save(RustConvert.toBuilder(TipReceipt.build(null, meHex, alice.publicKey().toHex(), 5, "a".repeat(64), TipType.TIP, 500)).signWithKeys(watcher))
        e.save(RustConvert.toBuilder(TipReceipt.build(null, meHex, null, 7, "b".repeat(64), TipType.TIP, 600)).signWithKeys(watcher))
        e.save(RustConvert.toBuilder(TipReceipt.build("c".repeat(64), meHex, null, null, "d".repeat(64), TipType.TIP, 700)).signWithKeys(watcher))
        val items = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }.list()
        assertEquals(listOf(700L, 600L, 500L), items.map { it.createdAt })
        assertNull(items[0].from)
        assertNull(items[0].amount)
        assertEquals("c".repeat(64), items[0].noteId)
        assertNull(items[1].from)
        assertNull(items[1].noteId)
        assertEquals(7L, items[1].amount)
        assertEquals(alice.publicKey().toHex(), items[2].from)
        assertNull(items[2].noteId)
    }

    @Test
    fun `reposts and quotes are notifications, and every item names the note it is about`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val meHex = me.publicKey().toHex()
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        val mineId = mine.id().toHex()
        val reply = EventBuilder.textNoteReply("reply", mine, null, null).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice); e.save(reply)
        e.save(EventBuilder.textNote("hey nostr:$meHex").tags(listOf(Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob))
        e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(alice))
        // a repost: NIP-18 kind 6 with `e` (a relay-hint `e` first, the original last) and `p` = me
        val repost = EventBuilder.repost(mine, null).customCreatedAt(Timestamp.fromSecs(500u)).signWithKeys(bob); e.save(repost)
        // a quote: kind 1 with `q` = my note and `p` = me, no reply marker
        val quote = EventBuilder.textNote("look nostr:note1xyz").tags(listOf(Tag.parse(listOf("q", mineId)), Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(600u)).signWithKeys(alice); e.save(quote)
        // a reply that also carries `q`: a reply wins
        val both = EventBuilder.textNoteReply("reply with quote", mine, null, null).tags(listOf(Tag.parse(listOf("q", "c".repeat(64))))).customCreatedAt(Timestamp.fromSecs(700u)).signWithKeys(bob); e.save(both)
        // a kind 6 without an `e` tag is nothing
        e.save(EventBuilder(Kind(6u), "").tags(listOf(Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(800u)).signWithKeys(bob))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val items = repo.list()
        assertEquals(listOf(NotificationKind.REPLY, NotificationKind.QUOTE, NotificationKind.REPOST, NotificationKind.REACTION, NotificationKind.MENTION, NotificationKind.REPLY), items.map { it.kind })
        val byId = items.associateBy { it.id }
        assertEquals(mineId, byId[reply.id().toHex()]!!.aboutId)
        assertEquals(reply.id().toHex(), byId[reply.id().toHex()]!!.noteId)
        assertEquals(mineId, byId[quote.id().toHex()]!!.aboutId)
        assertEquals(quote.id().toHex(), byId[quote.id().toHex()]!!.noteId)
        assertEquals(mineId, byId[repost.id().toHex()]!!.aboutId)
        assertEquals(mineId, byId[repost.id().toHex()]!!.noteId)
        assertEquals(mineId, items.first { it.kind == NotificationKind.REACTION }.aboutId)
        assertNull(items.first { it.kind == NotificationKind.MENTION }.aboutId)
        assertEquals(mineId, byId[both.id().toHex()]!!.aboutId)
    }

    @Test
    fun `a reply carries its own NIP-10 thread root`() = runTest {
        // backlog 81: a muted conversation matches by this, even when the parent note is not known
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val root = "a".repeat(64)
        val parent = "b".repeat(64)
        e.save(EventBuilder(Kind(1u), "deep").tags(listOf(
            Tag.parse(listOf("e", root, "", "root")), Tag.parse(listOf("e", parent, "", "reply")), Tag.parse(listOf("p", me.publicKey().toHex())),
        )).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val item = repo.list().single()
        assertEquals(NotificationKind.REPLY, item.kind)
        assertEquals(parent, item.aboutId)
        assertEquals(root, item.rootId)
    }

    @Test
    fun `a NIP-22 comment on my note is a reply, and a comment parent is found`() = runTest {
        // backlog 31: Fediverse replies bridged by Mostr (ditto.pub) are kind 1111
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        fun comment(text: String, parent: rust.nostr.sdk.Event, at: Long) = EventBuilder(Kind(1111u), text).tags(
            listOf("E", mine.id().toHex()).let { scope ->
                listOf(Tag.parse(scope), Tag.parse(listOf("K", "1")), Tag.parse(listOf("e", parent.id().toHex())), Tag.parse(listOf("k", parent.kind().asU16().toString())),
                    Tag.parse(listOf("p", me.publicKey().toHex())))
            },
        ).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(alice)
        val first = comment("from the fediverse", mine, 200); e.save(first)
        val second = comment("below a comment", first, 300); e.save(second)
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val items = repo.list()
        assertEquals(listOf(NotificationKind.REPLY, NotificationKind.REPLY), items.map { it.kind })
        assertEquals(listOf(first.id().toHex(), mine.id().toHex()), items.map { it.aboutId })
        assertTrue(repo.notes(setOf(first.id().toHex()))[first.id().toHex()] is AboutNote.Found)
    }

    @Test
    fun `a kind 16 of my picture post is a repost, a comment under it a reply, and the post is found as mine`() = runTest {
        // backlog 135: the app sends kind 16 for polls and picture and video posts, other clients too; a picture post of
        // mine may come from another client with the same key
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val meHex = me.publicKey().toHex()
        val post = EventBuilder(Kind(20u), "my view").tags(listOf(Tag.parse(listOf("imeta", "url https://192.0.2.1/a.jpg", "m image/jpeg"))))
            .customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(post)
        val postId = post.id().toHex()
        val note = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(110u)).signWithKeys(me); e.save(note)
        val repost = EventBuilder(Kind(16u), "").tags(listOf(listOf("e", postId), listOf("p", meHex), listOf("k", "20")).map { Tag.parse(it) })
            .customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice); e.save(repost)
        val comment = EventBuilder(Kind(1111u), "nice").tags(listOf(
            listOf("E", postId), listOf("K", "20"), listOf("P", meHex), listOf("e", postId), listOf("k", "20"), listOf("p", meHex),
        ).map { Tag.parse(it) }).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob); e.save(comment)
        e.save(EventBuilder.reaction(note, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(alice))
        // a kind 16 naming nothing is nothing, as a kind 6 is
        e.save(EventBuilder(Kind(16u), "").tags(listOf(Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(500u)).signWithKeys(bob))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val items = repo.list()
        assertEquals(listOf(NotificationKind.REACTION, NotificationKind.REPLY, NotificationKind.REPOST), items.map { it.kind })
        val byId = items.associateBy { it.id }
        assertEquals(postId, byId[repost.id().toHex()]!!.aboutId)
        assertEquals(postId, byId[repost.id().toHex()]!!.noteId)
        assertEquals(postId, byId[comment.id().toHex()]!!.aboutId)
        assertEquals(note.id().toHex(), items.first().aboutId)
        // the post the repost and the comment are about, and the like's own kind 1 note, are read from the database
        val about = repo.notes(setOf(postId, note.id().toHex()))
        assertEquals(20, (about[postId] as AboutNote.Found).note.kind)
        assertEquals("my note", (about[note.id().toHex()] as AboutNote.Found).note.content)
        assertEquals(setOf(postId, note.id().toHex()), repo.own(setOf(postId, note.id().toHex(), repost.id().toHex())))
        assertTrue(LiveMatch.matches(com.monostr.nostr.model.NoteMapper.decoded(repost), meHex))
    }

    @Test
    fun `the notifications fetch asks for kind 16 in its one request`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }.refresh(since = null, limit = 100)
            val asked = relay.requests.filter { "\"#p\"" in it }
            assertEquals(1, asked.size, relay.requests.toString())
            val kinds = Regex("\"kinds\":\\[([^\\]]*)]").find(asked.single())!!.groupValues[1].split(",").map { it.trim().toInt() }.toSet()
            assertEquals(setOf(1, 6, 7, 16, com.monostr.tips.Kinds.TIP_RECEIPT, 1111, 1068), kinds)
            e.close()
        }
    }

    @Test
    fun `a withdrawn reply leaves the list`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        val kept = EventBuilder.textNoteReply("kept", mine, null, null).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice); e.save(kept)
        val gone = EventBuilder.textNoteReply("gone", mine, null, null).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(alice)
        // the request arrives first (a relay without NIP-09 delivers the reply afterwards), so the database keeps the reply
        e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", gone.id().toHex())), Tag.parse(listOf("k", "1")))).customCreatedAt(Timestamp.fromSecs(350u)).signWithKeys(alice))
        e.save(gone)
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertEquals(listOf("kept"), repo.list().map { it.text })
    }

    @Test
    fun `an expired reply leaves the list, an expired own note a like names is withdrawn`() = runTest {
        // backlog 136: as a withdrawn one; an expiration long past in real time, the database stores it
        val expired = Tag.parse(listOf("expiration", "1000"))
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        e.save(EventBuilder.textNoteReply("kept", mine, null, null).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice))
        e.save(EventBuilder.textNoteReply("gone", mine, null, null).tags(listOf(expired)).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(alice))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertEquals(listOf("kept"), repo.list().map { it.text })
        val mineExpired = EventBuilder.textNote("expired").tags(listOf(expired)).customCreatedAt(Timestamp.fromSecs(110u)).signWithKeys(me); e.save(mineExpired)
        e.save(EventBuilder.reaction(mineExpired, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(bob))
        assertEquals(AboutNote.Withdrawn, repo.notes(setOf(mineExpired.id().toHex()))[mineExpired.id().toHex()])
        e.close()
    }

    @Test
    fun `S1, a remembered repost whose original expires since is withdrawn, its own id is not marked expired`() = runTest {
        var t = 1000L
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val original = EventBuilder.textNote("soon gone").tags(listOf(Tag.parse(listOf("expiration", "1060")))).customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(alice)
        val repost = EventBuilder.repost(original, null).customCreatedAt(Timestamp.fromSecs(110u)).signWithKeys(me)
        e.save(repost)
        val id = repost.id().toHex()
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { t }) { t }
        assertTrue((repo.notes(setOf(id))[id] as? AboutNote.Found)?.note?.repostOf != null)
        t = 1060
        assertEquals(AboutNote.Withdrawn, repo.notes(setOf(id))[id])
        assertTrue(!e.knownExpired(id), "the repost's own id was marked by its original's expiration")
        e.close()
    }

    @Test
    fun `final review I3, a remembered note that expires since is withdrawn`() = runTest {
        // the repository's own clock decides (final review M4), not the real time
        var t = 1000L
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("soon gone").tags(listOf(Tag.parse(listOf("expiration", "1060")))).customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me)
        e.save(mine)
        val id = mine.id().toHex()
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { t }) { t }
        assertTrue(repo.notes(setOf(id))[id] is AboutNote.Found)
        t = 1060
        assertEquals(AboutNote.Withdrawn, repo.notes(setOf(id))[id])
        assertEquals(AboutNote.Withdrawn, repo.localNotes(setOf(id))[id])
        e.close()
    }

    @Test
    fun `notes(ids) reads locally, asks the relays once for the rest, and names withdrawn and missing notes`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), listOf(relay.url))
            e.connect()
            assertTrue(awaitTrue { e.connectedNormalRelayUrls().isNotEmpty() }, "loopback relay never connected")
            val local = EventBuilder.textNote("local").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(local)
            val withdrawn = EventBuilder.textNote("withdrawn").customCreatedAt(Timestamp.fromSecs(110u)).signWithKeys(me)
            e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", withdrawn.id().toHex())), Tag.parse(listOf("k", "1")))).customCreatedAt(Timestamp.fromSecs(120u)).signWithKeys(me))
            e.save(withdrawn)
            val missing = "f".repeat(64)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            val result = repo.notes(setOf(local.id().toHex(), withdrawn.id().toHex(), missing))
            assertEquals("local", (result[local.id().toHex()] as AboutNote.Found).note.content)
            assertEquals(AboutNote.Withdrawn, result[withdrawn.id().toHex()])
            assertEquals(AboutNote.Missing, result[missing])
            val idRequests = relay.requests.filter { "\"ids\"" in it }
            assertEquals(1, idRequests.size, "one request for the missing ids: ${relay.requests}")
            assertTrue(missing in idRequests.single() && local.id().toHex() !in idRequests.single())
            // a second call within ten minutes: found and withdrawn from the memo, the missing one not asked again (spec perf 3.6)
            repo.notes(setOf(local.id().toHex(), withdrawn.id().toHex(), missing))
            assertEquals(1, relay.requests.count { "\"ids\"" in it })
            e.close()
        }
    }

    @Test
    fun `localNotes reads the database only and leaves out what is not stored`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val local = EventBuilder.textNote("local").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(local)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            val result = repo.localNotes(setOf(local.id().toHex(), "f".repeat(64), "not-an-id"))
            assertEquals(setOf(local.id().toHex()), result.keys)
            assertEquals("local", (result[local.id().toHex()] as AboutNote.Found).note.content)
            withContext(Dispatchers.IO) { Thread.sleep(200) }
            assertTrue(relay.requests.none { "\"ids\"" in it }, "localNotes asked the relays: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `a parent nobody has is asked for once per ten minutes`() = runTest {
        // spec perf 3.6: a missing parent went to the relays (8 s on a silent one) on every emission
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            var clock = 10_000L
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { clock }) { clock }
            val missing = "f".repeat(64)
            fun asked() = relay.requests.count { "\"ids\"" in it && missing in it }
            assertEquals(AboutNote.Missing, repo.notes(setOf(missing))[missing])
            clock += 599
            assertEquals(AboutNote.Missing, repo.notes(setOf(missing))[missing])
            assertEquals(1, asked(), "requests: ${relay.requests}")
            clock += 2
            assertEquals(AboutNote.Missing, repo.notes(setOf(missing))[missing])
            assertEquals(2, asked())
            e.close()
        }
    }

    @Test
    fun `a refresh with since asks for newer notifications only, but for deletions of every held one`() = runTest {
        // Review Focus: an un-like comes long after the like; the store refreshes with since from now on
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
            val oldLike = EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice); e.save(oldLike)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            repo.refresh(since = 5_000, limit = 100)
            assertTrue(relay.requests.any { "\"#p\"" in it && "\"since\":5000" in it }, "no since on the notifications fetch: ${relay.requests}")
            val deletions = relay.requests.filter { "\"kinds\":[5]" in it }
            assertEquals(1, deletions.size, relay.requests.toString())
            assertTrue(oldLike.id().toHex() in deletions.single(), "the held like older than since was not asked about")
            e.close()
        }
    }

    @Test
    fun `refresh asks for the own payment info so later lists show tip rows`() = runTest {
        // ruling R4: list() reads the cached info and never waits, so the refresh has to fetch it
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            repo.refresh(since = null, limit = 100)
            assertTrue(relay.requests.any { "\"kinds\":[${com.monostr.tips.Kinds.PAYMENT_INFO}" in it && me.publicKey().toHex() in it }, "no payment info request: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `a remembered miss skips the relays but still reads the database`() = runTest {
        // another screen may have stored the parent since: the memo must not hide it for ten minutes
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            val parent = EventBuilder.textNote("parent").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me)
            val id = parent.id().toHex()
            assertEquals(AboutNote.Missing, repo.notes(setOf(id))[id])
            assertEquals(1, relay.requests.count { "\"ids\"" in it })
            e.save(parent)
            assertEquals("parent", ((repo.notes(setOf(id))[id]) as AboutNote.Found).note.content)
            assertEquals(1, relay.requests.count { "\"ids\"" in it }, "asked the relays again: ${relay.requests}")
            e.close()
        }
    }

    @Test
    fun `refresh sends the notifications request without waiting for the own payment info`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = connectedEngine(dir, relay)
            val gate = CompletableDeferred<Unit>()
            val real = NostrTipsRepository(e) { 1000 }
            val slow = object : TipsRepository by real {
                override suspend fun paymentInfo(pubkey: String, maxAgeSeconds: Long): PaymentInfo { gate.await(); return PaymentInfo.Disabled }
            }
            val repo = NostrNotificationsRepository(e, slow) { 1000 }
            val job = launch(Dispatchers.IO) { repo.refresh(since = null, limit = 100) }
            assertTrue(awaitTrue { relay.requests.any { "\"#p\"" in it } }, "notifications request waited for the payment info: ${relay.requests}")
            assertTrue(job.isActive, "refresh returned before the payment info")
            gate.complete(Unit)
            job.join()
            e.close()
        }
    }

    @Test
    fun `own(ids) names the ids that are the user's own stored notes or reposts, nothing else`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        val theirs = EventBuilder.textNote("their note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(alice); e.save(theirs)
        val myRepost = EventBuilder.repost(theirs, null).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(me); e.save(myRepost)
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val ids = setOf(mine.id().toHex(), theirs.id().toHex(), myRepost.id().toHex(), "9".repeat(64), "bad")
        assertEquals(setOf(mine.id().toHex(), myRepost.id().toHex()), repo.own(ids))
        assertEquals(emptySet<String>(), repo.own(emptySet()))
    }

    @Test
    fun `an un-like and an un-repost leave the list, whichever order the request and the event arrived in`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        val like = EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice)
        val repost = EventBuilder.repost(mine, null).customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob)
        val kept = EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(bob); e.save(kept)
        // the request before the event (a relay without NIP-09 delivers the like afterwards) …
        e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", like.id().toHex())), Tag.parse(listOf("k", "7")))).customCreatedAt(Timestamp.fromSecs(250u)).signWithKeys(alice))
        e.save(like)
        // … and the event before the request
        e.save(repost)
        e.save(EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", repost.id().toHex())), Tag.parse(listOf("k", "6")))).customCreatedAt(Timestamp.fromSecs(350u)).signWithKeys(bob))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertEquals(listOf(kept.id().toHex()), repo.list().map { it.id })
    }

    @Test
    fun `refresh asks the relays for deletion requests naming the notifications it holds`() = runTest {
        SilentWsRelay(answerEose = true).use { relay ->
            val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), listOf(relay.url))
            e.connect()
            val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
            val like = EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice); e.save(like)
            val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
            repo.refresh(null, 100)
            val deletions = relay.requests.filter { it.contains("\"kinds\":[5]") }
            assertEquals(1, deletions.size, relay.requests.toString())
            assertTrue(deletions.single().contains(like.id().toHex()))
            e.close()
        }
    }

    @Test
    fun `a dislike (NIP-25 minus) is no notification`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        e.save(EventBuilder.reaction(mine, "-").customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice))
        e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob))
        e.save(EventBuilder.reaction(mine, "🔥").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(alice))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertEquals(listOf(alice.publicKey().toHex(), bob.publicKey().toHex()), repo.list().map { it.from })
        assertEquals(listOf("🔥", "+"), repo.list().map { it.text })
    }

    @Test
    fun `a malformed e tag yields no item, and notes() answers Missing for a malformed id instead of throwing`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(me); e.save(mine)
        // a reaction whose `e` tag is not an event id (a relay would store it; the parser must not trust it)
        e.save(EventBuilder(Kind(7u), "+").tags(listOf(Tag.parse(listOf("e", "not-an-id")), Tag.publicKey(me.publicKey()))).customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(alice))
        e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(bob))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertEquals(listOf(bob.publicKey().toHex()), repo.list().map { it.from })
        val result = repo.notes(setOf("not-an-id", "G".repeat(64), mine.id().toHex()))
        assertEquals(AboutNote.Missing, result["not-an-id"])
        assertEquals(AboutNote.Missing, result["G".repeat(64)])
        assertEquals("my note", (result[mine.id().toHex()] as AboutNote.Found).note.content)
    }

    @Test
    fun `a like of my repost finds the repost, and a failing database read yields Missing instead of an exception`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val original = EventBuilder.textNote("alice wrote this").customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(alice); e.save(original)
        val myRepost = EventBuilder.repost(original, null).customCreatedAt(Timestamp.fromSecs(110u)).signWithKeys(me); e.save(myRepost)
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val found = repo.notes(setOf(myRepost.id().toHex()))[myRepost.id().toHex()] as AboutNote.Found
        assertEquals(6, found.note.kind)
        assertEquals("alice wrote this", found.note.repostOf?.content)
        e.close()
        // the engine is closed: every read throws; the lookup answers Missing for an unknown id and keeps the memo for the known one
        val after = repo.notes(setOf(myRepost.id().toHex(), "d".repeat(64)))
        assertEquals(AboutNote.Missing, after["d".repeat(64)])
        assertEquals(found, after[myRepost.id().toHex()])
    }

    @Test
    fun `noteItems leaves out likes, reposts and receipts`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val meHex = me.publicKey().toHex()
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(50u)).signWithKeys(me); e.save(mine)
        val reply = EventBuilder.textNoteReply("reply", mine, null, null).customCreatedAt(Timestamp.fromSecs(100u)).signWithKeys(alice); e.save(reply)
        val quote = EventBuilder.textNote("quote").tags(listOf(Tag.parse(listOf("q", "c".repeat(64))), Tag.publicKey(me.publicKey())))
            .customCreatedAt(Timestamp.fromSecs(200u)).signWithKeys(bob); e.save(quote)
        val mention = EventBuilder.textNote("hey nostr:$meHex").tags(listOf(Tag.publicKey(me.publicKey())))
            .customCreatedAt(Timestamp.fromSecs(300u)).signWithKeys(alice); e.save(mention)
        for (i in 0 until 120) e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs((400 + i).toULong())).signWithKeys(alice))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        assertTrue(repo.list().none { it.kind == NotificationKind.REPLY || it.kind == NotificationKind.QUOTE || it.kind == NotificationKind.MENTION })
        val items = repo.noteItems()
        assertEquals(listOf(NotificationKind.MENTION, NotificationKind.QUOTE, NotificationKind.REPLY), items.map { it.kind })
        assertEquals(listOf(300L, 200L, 100L), items.map { it.createdAt })
        // the lower bound is inclusive and leaves the older ones unread
        assertEquals(listOf(300L, 200L), repo.noteItems(since = 200).map { it.createdAt })
        assertTrue(repo.noteItems(since = 301).isEmpty())
        e.close()
    }

    @Test
    fun `a content warning or an adult hashtag marks the item sensitive`() = runTest {
        val e = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
        val mine = EventBuilder.textNote("my note").customCreatedAt(Timestamp.fromSecs(50u)).signWithKeys(me); e.save(mine)
        val p = Tag.publicKey(me.publicKey())
        fun note(text: String, at: ULong, extra: List<Tag>) =
            EventBuilder.textNote(text).tags(listOf(p) + extra).customCreatedAt(Timestamp.fromSecs(at)).signWithKeys(alice)
        e.save(note("warned", 100u, listOf(Tag.parse(listOf("content-warning", "")))))
        e.save(note("tagged", 200u, listOf(Tag.parse(listOf("t", "nsfw")))))
        e.save(note("plain", 300u, emptyList()))
        e.save(EventBuilder.reaction(mine, "+").customCreatedAt(Timestamp.fromSecs(400u)).signWithKeys(alice))
        val repo = NostrNotificationsRepository(e, NostrTipsRepository(e) { 1000 }) { 1000 }
        val byText = repo.noteItems().associate { it.text to it.sensitive }
        assertEquals(mapOf("warned" to true, "tagged" to true, "plain" to false), byText)
        assertEquals(false, repo.list().single { it.kind == NotificationKind.REACTION }.sensitive)
        e.close()
    }
}
