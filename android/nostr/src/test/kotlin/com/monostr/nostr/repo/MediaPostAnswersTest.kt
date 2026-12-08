package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.SilentWsRelay
import com.monostr.nostr.connectedEngine
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.model.namedCommentRoot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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

/**
 * Backlog 135: an answer to a picture or video post (kinds 20, 21, 22) is a NIP-22 comment, a repost of one a kind 16 with
 * `k`, a quote of one a kind 1 whose `nevent` names the post's kind. Every event is pinned tag by tag as it goes out.
 */
class MediaPostAnswersTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private val author = alice.publicKey().toHex()
    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
    private suspend fun tags(e: NostrEngine, id: String) = e.eventById(id)!!.tags().toVec().map { it.asVec() }
    private fun Event.kindInt() = kind().asU16().toInt()

    private suspend fun mine(e: NostrEngine, kind: Int): Int =
        e.query(Filter().kind(Kind(kind.toUShort())).author(me.publicKey())).size

    private fun mediaEvent(kind: Int): Event =
        EventBuilder(Kind(kind.toUShort()), "view").tags(listOf(Tag.parse(listOf("imeta", "url https://m.example/a.jpg", "m image/jpeg")))).signWithKeys(alice)

    private suspend fun savedMedia(e: NostrEngine, kind: Int): Note = mediaEvent(kind).also { e.save(it) }.let { NoteMapper.note(it)!! }

    /** Bob's comment directly under [post], as another client writes it (NIP-22, root and parent the post). */
    private fun commentUnder(post: Note): Event = EventBuilder(Kind(1111u), "nice").tags(listOf(
        listOf("E", post.id), listOf("K", post.kind.toString()), listOf("P", post.author),
        listOf("e", post.id), listOf("k", post.kind.toString()), listOf("p", post.author),
    ).map { Tag.parse(it) }).signWithKeys(bob)

    @Test
    fun `the library's repost of a picture post embeds it and names no relay, so the app builds its own`() {
        // pinned before eventRepostTags replaced it: rust-nostr 0.44 sends kind 16 with e, p, k but the whole post as content
        val post = mediaEvent(20)
        val rp = EventBuilder.repost(post, null).signWithKeys(me)
        assertEquals(16, rp.kindInt())
        assertEquals(listOf(listOf("e", post.id().toHex()), listOf("p", author), listOf("k", "20")), rp.tags().toVec().map { it.asVec() })
        assertTrue(rp.content().isNotEmpty())
    }

    @Test
    fun `an answer to a picture or video post is a comment with the post as root and parent`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        for (kind in listOf(20, 21, 22)) {
            val post = savedMedia(e, kind)
            val r = repo.comment("lovely", post)
            val ev = e.eventById(r.eventId)!!
            assertEquals(1111, ev.kindInt())
            assertEquals("lovely", ev.content())
            assertEquals(
                listOf(listOf("E", post.id), listOf("K", "$kind"), listOf("P", author), listOf("e", post.id), listOf("k", "$kind"), listOf("p", author)),
                tags(e, r.eventId),
            )
        }
        assertEquals(0, mine(e, 1))
        e.close()
    }

    @Test
    fun `an answer to a comment under a picture post keeps the post as root and names the comment as parent`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val post = savedMedia(e, 20)
        val theirs = commentUnder(post).also { e.save(it) }
        val parent = NoteMapper.note(theirs)!!
        val r = repo.comment("thanks", post, parent)
        assertEquals(1111, e.eventById(r.eventId)!!.kindInt())
        assertEquals(
            listOf(listOf("E", post.id), listOf("K", "20"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
            tags(e, r.eventId),
        )
        e.close()
    }

    @Test
    fun `with the post not stored the comment's own E K and P name the root, the same tags go out`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        // the post is never saved: only the comment is here
        val post = NoteMapper.note(mediaEvent(22))!!
        val parent = NoteMapper.note(commentUnder(post).also { e.save(it) })!!
        val root = parent.namedCommentRoot()!!
        assertEquals(Triple(post.id, 22, author), Triple(root.id, root.kind, root.author))
        val r = repo.comment("thanks", root, parent)
        assertEquals(
            listOf(listOf("E", post.id), listOf("K", "22"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
            tags(e, r.eventId),
        )
        e.close()
    }

    @Test
    fun `a comment that names no root author gives no root to answer under`() {
        val post = NoteMapper.note(mediaEvent(21))!!
        val noAuthor = EventBuilder(Kind(1111u), "c").tags(listOf(listOf("E", post.id), listOf("K", "21"), listOf("e", post.id), listOf("k", "21")).map { Tag.parse(it) }).signWithKeys(bob)
        val badAuthor = EventBuilder(Kind(1111u), "c").tags(listOf(listOf("E", post.id), listOf("K", "21"), listOf("P", "not-a-key")).map { Tag.parse(it) }).signWithKeys(bob)
        val underArticle = EventBuilder(Kind(1111u), "c").tags(listOf(listOf("E", post.id), listOf("K", "30023"), listOf("P", author)).map { Tag.parse(it) }).signWithKeys(bob)
        for (ev in listOf(noAuthor, badAuthor, underArticle)) assertNull(NoteMapper.note(ev)!!.namedCommentRoot(), ev.asJson())
        // a post is no comment: it names no root of its own
        assertNull(post.namedCommentRoot())
    }

    /** Bob's comment under Alice's kind 1 [note], as the Fediverse bridge writes it (root and parent the note). */
    private fun bridged(note: Note): Event = commentUnder(note)

    @Test
    fun `backlog 139 - an answer to a comment under a note is a comment with the note as root and the comment as parent`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val note = NoteMapper.note(EventBuilder.textNote("plain").signWithKeys(alice).also { e.save(it) })!!
        val parent = NoteMapper.note(bridged(note).also { e.save(it) })!!
        val r = repo.comment("thanks", note, parent)
        assertEquals(1111, e.eventById(r.eventId)!!.kindInt())
        assertEquals(
            listOf(listOf("E", note.id), listOf("K", "1"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
            tags(e, r.eventId),
        )
        // one level down: the answer to the own answer names it as parent, the note stays the root
        val mine = NoteMapper.note(e.eventById(r.eventId)!!)!!
        assertEquals(Triple(note.id, 1, author), Triple(mine.commentRootId, mine.commentRootKind, mine.commentRootAuthor))
        val again = repo.comment("and more", note, mine)
        assertEquals(
            // no p for the own key: the library leaves the signer out of its own event's p tags, as for every comment
            listOf(listOf("E", note.id), listOf("K", "1"), listOf("P", author), listOf("e", mine.id), listOf("k", "1111")),
            tags(e, again.eventId),
        )
        e.close()
    }

    @Test
    fun `backlog 139 - under the user's own note the answer still names the own key as root author`() = runTest {
        // the common case: someone answers the user's note from the Fediverse. The library leaves the signer out of the
        // lowercase p tags; the root author P must stay, and the commenter is still told by p
        val e = engine()
        val own = NoteMapper.note(EventBuilder.textNote("mine").signWithKeys(me).also { e.save(it) })!!
        val parent = NoteMapper.note(bridged(own).also { e.save(it) })!!
        val r = NostrPublishRepository(e).comment("thanks", own, parent)
        assertEquals(
            listOf(listOf("E", own.id), listOf("K", "1"), listOf("P", me.publicKey().toHex()), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
            tags(e, r.eventId),
        )
        val back = NoteMapper.note(e.eventById(r.eventId)!!)!!
        assertEquals(me.publicKey().toHex(), back.commentRootAuthor)
        e.close()
    }

    @Test
    fun `backlog 139 - with the note not stored the comment's own E K and P name the root`() = runTest {
        val e = engine()
        val note = NoteMapper.note(EventBuilder.textNote("plain").signWithKeys(alice))!!
        val parent = NoteMapper.note(bridged(note).also { e.save(it) })!!
        val root = parent.namedCommentRoot()!!
        assertEquals(Triple(note.id, 1, author), Triple(root.id, root.kind, root.author))
        val r = NostrPublishRepository(e).comment("thanks", root, parent)
        assertEquals(
            listOf(listOf("E", note.id), listOf("K", "1"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
            tags(e, r.eventId),
        )
        e.close()
    }

    @Test
    fun `backlog 139 - a note as root is refused when the parent is not a comment`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val note = NoteMapper.note(EventBuilder.textNote("plain").signWithKeys(alice).also { e.save(it) })!!
        val reply = NoteMapper.note(EventBuilder.textNote("a reply").signWithKeys(bob).also { e.save(it) })!!
        assertTrue(runCatching { repo.comment("x", note, reply) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { repo.comment("x", note, note) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, mine(e, 1111))
        e.close()
    }

    @Test
    fun `a comment on a kind 1 note is still refused`() = runTest {
        val e = engine()
        val plain = EventBuilder.textNote("plain").signWithKeys(alice).also { e.save(it) }
        assertTrue(runCatching { NostrPublishRepository(e).comment("x", NoteMapper.note(plain)!!) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, mine(e, 1111))
        e.close()
    }

    @Test
    fun `a repost of a picture or video post is a kind 16 with e and its relay hint, p and k, and no content`() = runTest {
        SilentWsRelay(acceptEvents = true).use { relay ->
            val e = connectedEngine(dir, relay, me.secretKey().toHex())
            val repo = NostrPublishRepository(e, hintAllowed = { true })
            for (kind in listOf(20, 21, 22)) {
                val post = savedMedia(e, kind)
                val r = repo.repost(post)
                val ev = e.eventById(r.eventId)!!
                assertEquals(16, ev.kindInt())
                assertEquals("", ev.content())
                assertEquals(listOf(listOf("e", post.id, relay.url), listOf("p", author), listOf("k", "$kind")), tags(e, r.eventId))
            }
            assertEquals(0, mine(e, 6))
            e.close()
        }
    }

    @Test
    fun `without a relay to name the repost's e tag carries the id alone`() = runTest {
        val e = engine()
        val post = savedMedia(e, 21)
        val r = NostrPublishRepository(e).repost(post)
        assertEquals(listOf(listOf("e", post.id), listOf("p", author), listOf("k", "21")), tags(e, r.eventId))
        assertEquals(listOf(listOf("e", post.id, "wss://r.example"), listOf("p", author), listOf("k", "21")), eventRepostTags(post, "wss://r.example"))
        e.close()
    }

    @Test
    fun `undoing an own repost of a picture post withdraws its kind 16`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val post = savedMedia(e, 20)
        val r = repo.repost(post)
        assertEquals(listOf(listOf("e", r.eventId), listOf("k", "16")), repo.withdrawTags(post.id, 16))
        // and the own repost marks the icon
        val own = NostrOwnReactions(e)
        own.load(fetch = false)
        assertEquals(setOf(post.id), own.reposted.value)
        e.close()
    }

    @Test
    fun `reply, repost and quote of a kind 1 go out as before`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val ev = EventBuilder.textNote("plain").signWithKeys(alice)
        e.save(ev)
        val note = NoteMapper.note(ev)!!
        assertTrue(note.answerable)
        repo.reply("hi", note); repo.repost(note); repo.quote("look", note)
        assertEquals(2, mine(e, 1)); assertEquals(1, mine(e, 6)); assertEquals(0, mine(e, 16))
        e.close()
    }

    @Test
    fun `a quote of a picture or video post is a kind 1 with q and p whose nevent names the post's kind`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        for (kind in listOf(20, 21, 22)) {
            val post = savedMedia(e, kind)
            val sent = e.eventById(repo.quote("look", post).eventId)!!
            assertEquals(1, sent.kindInt(), "quote of kind $kind")
            assertEquals(listOf(listOf("q", post.id, "", author), listOf("p", author)), sent.tags().toVec().map { it.asVec() }, "quote of kind $kind")
            val nevent = rust.nostr.sdk.Nip19Event.fromNostrUri(sent.content().substringAfterLast("\n"))
            assertEquals(Triple(post.id, author, kind), Triple(nevent.eventId().toHex(), nevent.author()?.toHex(), nevent.kind()?.asU16()?.toInt()))
            assertTrue(sent.content().startsWith("look\n\nnostr:nevent1"))
        }
        assertEquals(3, mine(e, 1))
        e.close()
    }

    @Test
    fun `a kind 1 reply to a picture post is refused`() = runTest {
        val e = engine()
        val post = savedMedia(e, 20)
        assertTrue(runCatching { NostrPublishRepository(e).reply("hi", post) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, mine(e, 1))
        e.close()
    }

    @Test
    fun `a kind 1 reply to a comment is refused, whatever it sits under`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        for (kind in listOf(20, 1068, 1)) {
            val ev = comment(kind)
            e.save(ev)
            assertTrue(runCatching { repo.reply("hi", NoteMapper.note(ev)!!) }.exceptionOrNull() is IllegalArgumentException, "reply to a comment under kind $kind")
        }
        assertEquals(0, mine(e, 1))
        e.close()
    }

    @Test
    fun `withdrawn tells a root its author withdrew from one still up or unknown, without a relay`() = runTest {
        val e = engine()
        val threads = NostrThreadRepository(e)
        fun deletion(of: Event, by: Keys) = EventBuilder(Kind(5u), "").tags(listOf(Tag.parse(listOf("e", of.id().toHex())))).signWithKeys(by)
        // stored first, then deleted: the database drops it, only the request is left
        val dropped = mediaEvent(20).also { e.save(it) }
        e.save(deletion(dropped, alice))
        assertNull(e.eventById(dropped.id().toHex()))
        // the request first, the post after it (a relay without NIP-09): stored, and withdrawn
        val late = mediaEvent(21)
        e.save(deletion(late, alice)); e.save(late)
        // someone else's request does not withdraw a stored post
        val up = mediaEvent(22).also { e.save(it) }
        e.save(deletion(up, bob))
        assertTrue(threads.withdrawn(dropped.id().toHex()))
        assertTrue(threads.withdrawn(late.id().toHex()))
        assertFalse(threads.withdrawn(up.id().toHex()))
        assertFalse(threads.withdrawn("9".repeat(64)))
        e.close()
    }

    private fun comment(rootKind: Int, root: String = "a".repeat(64)) =
        EventBuilder(Kind(1111u), "c").tags(listOf(listOf("E", root), listOf("K", rootKind.toString()), listOf("e", root), listOf("k", rootKind.toString())).map { Tag.parse(it) }).signWithKeys(alice)

    @Test
    fun `Reply is offered on a picture post and on a comment under one, a poll, an article or (backlog 139) a note`() {
        for (kind in listOf(20, 21, 22)) assertTrue(NoteMapper.note(mediaEvent(kind))!!.answerable, "kind $kind")
        val underArticle = NoteMapper.note(
            EventBuilder(Kind(1111u), "c").tags(listOf(listOf("A", "30023:$author:post"), listOf("K", "30023"), listOf("a", "30023:$author:post"), listOf("k", "30023")).map { Tag.parse(it) }).signWithKeys(alice),
        )!!
        for (kind in listOf(20, 21, 22, 1068)) assertTrue(NoteMapper.note(comment(kind))!!.answerable, "comment under kind $kind")
        assertTrue(underArticle.answerable)
        assertTrue(NoteMapper.note(comment(1))!!.answerable)
        // a comment that names a root of a kind nothing answers by id (a profile) has no Reply
        assertFalse(NoteMapper.note(comment(0))!!.answerable)
    }

    @Test
    fun `a kind 1 reply goes to a kind 1 note only`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val poll = EventBuilder(Kind(1068u), "Lunch?").tags(listOf(listOf("option", "a", "Yes"), listOf("option", "b", "No")).map { Tag.parse(it) }).signWithKeys(alice)
        val article = EventBuilder(Kind(30023u), "body").tags(listOf(Tag.parse(listOf("d", "post")))).signWithKeys(alice)
        val label = EventBuilder(Kind(9802u), "a highlight").signWithKeys(alice)
        for (ev in listOf(poll, article, label)) {
            e.save(ev)
            val failed = runCatching { repo.reply("hi", NoteMapper.note(ev) ?: Note(ev.id().toHex(), author, ev.content(), 1, ev.kindInt(), null, null, null, emptyList())) }.exceptionOrNull()
            assertTrue(failed is IllegalArgumentException, "reply to kind ${ev.kind().asU16()}: $failed")
        }
        assertEquals(0, mine(e, 1))
        val note = EventBuilder.textNote("plain").signWithKeys(alice).also { e.save(it) }
        repo.reply("hi", NoteMapper.note(note)!!)
        assertEquals(1, mine(e, 1))
        e.close()
    }

    @Test
    fun `a like of a picture post or a poll is a kind 7 with e, p and k as it goes out`() = runTest {
        val e = engine()
        val repo = NostrPublishRepository(e)
        val poll = EventBuilder(Kind(1068u), "Lunch?").tags(listOf(listOf("option", "a", "Yes"), listOf("option", "b", "No")).map { Tag.parse(it) }).signWithKeys(alice)
        e.save(poll)
        for (target in listOf(savedMedia(e, 20), NoteMapper.note(poll)!!)) {
            val r = repo.like(target)
            val ev = e.eventById(r.eventId)!!
            assertEquals(7, ev.kindInt())
            assertEquals("+", ev.content())
            // the library's reaction: e with an empty relay slot and the author, p, and k with the liked event's own kind
            assertEquals(
                listOf(listOf("e", target.id, "", author), listOf("p", author), listOf("k", "${target.kind}")),
                tags(e, r.eventId),
                "kind ${target.kind}",
            )
        }
        e.close()
    }
}
