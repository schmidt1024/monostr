package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.awaitTrue
import com.monostr.nostr.untilFirst
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import rust.nostr.sdk.Timestamp
import java.nio.file.Path
import java.util.Collections

/** Backlog 135: a picture or video post opens as a thread with its NIP-22 comments, as a poll does. */
class MediaPostThreadTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()
    private suspend fun engine() = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())
    private fun Event.hex() = id().toHex()

    private fun post(kind: Int = 20) = EventBuilder(Kind(kind.toUShort()), "view")
        .tags(listOf(Tag.parse(listOf("imeta", "url https://m.example/a.jpg", "m image/jpeg"))))
        .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(alice)

    private fun comment(text: String, root: Event, parent: Event, at: Long, keys: Keys = bob) = EventBuilder(Kind(1111u), text).tags(listOf(
        listOf("E", root.hex()), listOf("K", root.kind().asU16().toString()), listOf("P", root.author().toHex()),
        listOf("e", parent.hex()), listOf("k", parent.kind().asU16().toString()), listOf("p", parent.author().toHex()),
    ).map { Tag.parse(it) }).customCreatedAt(Timestamp.fromSecs(at.toULong())).signWithKeys(keys)

    @Test
    fun `a picture post's thread holds its comments and an answer to a comment, oldest first`() = runTest {
        val e = engine()
        val root = post().also { e.save(it) }
        val first = comment("first", root, root, 1100)
        val second = comment("second", root, root, 1200, me)
        val answer = comment("answer", root, first, 1300, me)
        // stored out of order: the view sorts by time
        e.save(answer); e.save(second); e.save(first)
        val view = NostrThreadRepository(e).observe(root.hex()).untilFirst { it.replies.size == 3 }.last()
        assertEquals(root.hex(), view.root?.id)
        assertEquals(20, view.root?.kind)
        assertEquals(listOf(first.hex(), second.hex(), answer.hex()), view.replies.map { it.id })
        e.close()
    }

    /** Records the authors whose read relays the thread asks. */
    private class RecordingLocator : EventLocator {
        val authors: MutableList<String> = Collections.synchronizedList(ArrayList())
        override suspend fun searchable(id: String) = false
        override suspend fun find(wanted: Collection<Wanted>): Set<String> = emptySet()
        override suspend fun repliesFrom(author: String, tagIds: List<String>): Boolean { authors += author; return true }
        override fun forget(notify: Boolean) {}
        override val retries = MutableSharedFlow<Unit>()
    }

    @Test
    fun `a thread opened on a comment under a video post asks the post author's read relays`() = runTest {
        val e = engine()
        val root = post(21).also { e.save(it) }
        // no author hint on the comment's e tag: the stored post must give the author
        val top = comment("nice", root, root, 1100).also { e.save(it) }
        val locator = RecordingLocator()
        val job = launch(Dispatchers.IO) { NostrThreadRepository(e, locator = locator).observe(top.hex()).collect {} }
        assertTrue(awaitTrue { locator.authors.isNotEmpty() }, "the read relays of no author were asked")
        job.cancel()
        assertEquals(listOf(alice.publicKey().toHex()), locator.authors.toList())
        e.close()
    }

    @Test
    fun `a reply whose root is a repost of a repost shows no empty root card`() = runTest {
        val e = engine()
        val note = EventBuilder.textNote("original").customCreatedAt(Timestamp.fromSecs(900u)).signWithKeys(alice).also { e.save(it) }
        val repost = EventBuilder.repost(note, null).customCreatedAt(Timestamp.fromSecs(950u)).signWithKeys(bob).also { e.save(it) }
        // the inner repost embedded: its kind is known, and a repost of a repost has no note to draw
        val repostOfRepost = EventBuilder(Kind(6u), repost.asJson()).tags(listOf(Tag.parse(listOf("e", repost.hex())), Tag.parse(listOf("p", bob.publicKey().toHex()))))
            .customCreatedAt(Timestamp.fromSecs(960u)).signWithKeys(alice).also { e.save(it) }
        val reply = EventBuilder(Kind(1u), "odd").tags(listOf(Tag.parse(listOf("e", repostOfRepost.hex(), "", "root"))))
            .customCreatedAt(Timestamp.fromSecs(1000u)).signWithKeys(me).also { e.save(it) }
        val view = NostrThreadRepository(e).observe(reply.hex()).untilFirst { true }.last()
        assertEquals(reply.hex(), view.focused.id)
        assertNull(view.root)
        e.close()
    }
}
