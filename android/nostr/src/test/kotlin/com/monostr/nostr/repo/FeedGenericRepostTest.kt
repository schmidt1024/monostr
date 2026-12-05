package com.monostr.nostr.repo

import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.nio.file.Path

/** Backlog 135: generic reposts (kind 16, NIP-18) load like kind 6; one pointing at a kind the app cannot draw is left out. */
class FeedGenericRepostTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val bob = Keys.generate()

    private suspend fun engine(): NostrEngine = NostrEngine.create(dir.resolve("lmdb").toString(), LocalSigner(me.secretKey().toHex()), emptyList())

    private fun event(keys: Keys, kind: Int, content: String, tags: List<List<String>> = emptyList()): Event =
        EventBuilder(Kind(kind.toUShort()), content).tags(tags.map { Tag.parse(it) }).signWithKeys(keys)

    private fun repost(content: String = "", tags: List<List<String>>) = event(bob, 16, content, tags)

    @Test
    fun `a generic repost of a stored poll shows the poll`() = runTest {
        val e = engine()
        val poll = event(alice, 1068, "lunch?", listOf(listOf("option", "a", "pizza"), listOf("option", "b", "soup")))
        e.save(poll)
        val r = repost(tags = listOf(listOf("e", poll.id().toHex()), listOf("k", "1068"), listOf("p", alice.publicKey().toHex())))
        val notes = NoteLoader.notes(e, listOf(r))
        assertEquals(1068, notes.single().repostOf?.kind)
    }

    @Test
    fun `a generic repost of an article carries its address`() = runTest {
        val e = engine()
        val pk = alice.publicKey().toHex()
        val r = repost(tags = listOf(listOf("a", "30023:$pk:post"), listOf("k", "30023"), listOf("p", pk)))
        val n = NoteLoader.notes(e, listOf(r)).single()
        assertEquals("30023:$pk:post", n.addressRef?.coordinate)
        assertNull(n.repostOf)
    }

    @Test
    fun `reposts of kinds the app cannot draw are left out, a picture post stays`() = runTest {
        val e = engine()
        val zap = event(alice, 9735, ""); e.save(zap)
        val picture = event(alice, 20, "view", listOf(listOf("imeta", "url https://m.example/1.jpg", "m image/jpeg"))); e.save(picture)
        val live = repost(tags = listOf(listOf("e", "a".repeat(64)), listOf("k", "30311")))
        val zapRepost = repost(tags = listOf(listOf("e", zap.id().toHex())))
        val pictureRepost = repost(tags = listOf(listOf("e", picture.id().toHex())))
        val nothing = repost(tags = listOf(listOf("k", "1")))
        val notes = NoteLoader.notes(e, listOf(live, zapRepost, pictureRepost, nothing))
        assertEquals(listOf(pictureRepost.id().toHex()), notes.map { it.id })
        assertEquals(20, notes.single().repostOf?.kind)
    }

    @Test
    fun `an embedded original whose id differs from the e tag is ignored`() = runTest {
        val e = engine()
        val embedded = event(alice, 1, "embedded")
        val other = event(alice, 1, "other")
        val r = repost(embedded.asJson(), listOf(listOf("e", other.id().toHex()), listOf("k", "1")))
        val n = NoteLoader.notes(e, listOf(r)).single()
        assertNull(n.repostOf)
        assertNull(e.eventById(embedded.id().toHex()), "a copy that does not match its tag is never stored")
        e.save(other)
        assertEquals("other", NoteLoader.notes(e, listOf(r)).single().repostOf?.content)
    }

    @Test
    fun `a verified embedded picture post is stored and shown`() = runTest {
        val e = engine()
        val picture = event(alice, 20, "view", listOf(listOf("imeta", "url https://m.example/1.jpg", "m image/jpeg")))
        val r = repost(picture.asJson(), listOf(listOf("e", picture.id().toHex()), listOf("k", "20")))
        assertEquals("view", NoteLoader.notes(e, listOf(r)).single().repostOf?.content)
        assertNotNull(e.eventById(picture.id().toHex()))
    }

    @Test
    fun `a generic repost whose original arrives later shows it on the next read`() = runTest {
        val e = engine()
        val original = event(alice, 1, "orig")
        val r = repost(tags = listOf(listOf("e", original.id().toHex()), listOf("k", "1")))
        e.save(r)
        val first = NoteLoader.notes(e, listOf(r)).single()
        assertNull(first.repostOf, "kept while its original is missing: the card says it is not available")
        assertEquals(original.id().toHex(), first.repostedId)
        val repo = NostrFeedRepository(e)
        assertNull(repo.reloaded(first))
        e.save(original)
        assertEquals("orig", NoteLoader.notes(e, listOf(r)).single().repostOf?.content)
        assertEquals("orig", repo.reloaded(first)?.repostOf?.content)
        assertTrue(repo.reloaded(first)!!.isRepost)
    }

    @Test
    fun `a repost of a repost is left out, both ways`() = runTest {
        val e = engine()
        val note = event(alice, 1, "orig"); e.save(note)
        val generic = repost(tags = listOf(listOf("e", note.id().toHex()), listOf("k", "1"))); e.save(generic)
        val plain = event(bob, 6, "", listOf(listOf("e", note.id().toHex()))); e.save(plain)
        val sixOfSixteen = event(alice, 6, "", listOf(listOf("e", generic.id().toHex())))
        val sixteenOfSix = repost(tags = listOf(listOf("e", plain.id().toHex())))
        val embeddedSixOfSixteen = event(alice, 6, generic.asJson(), listOf(listOf("e", generic.id().toHex())))
        assertTrue(NoteLoader.notes(e, listOf(sixOfSixteen, sixteenOfSix, embeddedSixOfSixteen)).isEmpty())
    }

    @Test
    fun `an article repost without an a tag is swapped in when the article arrives late`() = runTest {
        val e = engine()
        val article = event(alice, 30023, "long read", listOf(listOf("d", "post")))
        val r = repost(tags = listOf(listOf("e", article.id().toHex()), listOf("k", "30023")))
        e.save(r)
        val first = NoteLoader.notes(e, listOf(r)).single()
        assertNull(first.addressRef)
        val repo = NostrFeedRepository(e)
        assertNull(repo.reloaded(first))
        e.save(article)
        assertEquals("30023:${alice.publicKey().toHex()}:post", repo.reloaded(first)?.addressRef?.coordinate)
    }
}
