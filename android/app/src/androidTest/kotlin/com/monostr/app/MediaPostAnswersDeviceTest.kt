package com.monostr.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.model.namedCommentRoot
import com.monostr.nostr.repo.NostrPublishRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.io.File

/**
 * Backlog 135: what the JVM tests check, once on the device, through the real mapper, the real rust-nostr build and a real
 * database: a comment's root read from its own `E`/`K`/`P` tags, the comment answering it and the kind 16 reposting the post.
 * The JVM's libraries are not Android's (a regex flag the desktop accepted crashed this branch at start).
 */
@RunWith(AndroidJUnit4::class)
class MediaPostAnswersDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun anAnswerToACommentUnderAnUnloadedVideoPostAndARepostOfThePostAreBuiltOnTheDevice() = runBlocking {
        val me = Keys.generate()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val author = alice.publicKey().toHex()
        val dir = File(ctx.cacheDir, "media-answers-${System.nanoTime()}").apply { mkdirs() }
        val e = NostrEngine.create(dir.absolutePath, LocalSigner(me.secretKey().toHex()), emptyList())
        try {
            val post = EventBuilder(Kind(22u), "short").tags(listOf(Tag.parse(listOf("imeta", "url https://192.0.2.1/v.mp4", "m video/mp4")))).signWithKeys(alice)
            val postId = post.id().toHex()
            val comment = EventBuilder(Kind(1111u), "nice").tags(listOf(
                listOf("E", postId), listOf("K", "22"), listOf("P", author), listOf("e", postId), listOf("k", "22"), listOf("p", author),
            ).map { Tag.parse(it) }).signWithKeys(bob)
            // only the comment is stored: the root comes from its tags
            e.save(comment)
            val parent = NoteMapper.note(comment)!!
            val root = parent.namedCommentRoot()!!
            val repo = NostrPublishRepository(e)
            val answer = repo.comment("thanks", root, parent)
            val sent = e.eventById(answer.eventId)!!
            assertEquals(1111, sent.kind().asU16().toInt())
            assertEquals(
                listOf(listOf("E", postId), listOf("K", "22"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex())),
                sent.tags().toVec().map { it.asVec() },
            )
            // the post arrives: its repost is a kind 16 naming it, empty
            e.save(post)
            val repost = e.eventById(repo.repost(NoteMapper.note(post)!!).eventId)!!
            assertEquals(16, repost.kind().asU16().toInt())
            assertEquals("", repost.content())
            assertEquals(listOf(listOf("e", postId), listOf("p", author), listOf("k", "22")), repost.tags().toVec().map { it.asVec() })
        } finally {
            e.close()
            dir.deleteRecursively()
        }
    }

    /** Backlog 139: a reply bridged from the Fediverse (a 1111 under a kind 1 note) is answered with a comment of that note. */
    @Test
    fun anAnswerToACommentUnderANoteIsBuiltOnTheDevice() = runBlocking {
        val me = Keys.generate()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val author = alice.publicKey().toHex()
        val dir = File(ctx.cacheDir, "note-answers-${System.nanoTime()}").apply { mkdirs() }
        val e = NostrEngine.create(dir.absolutePath, LocalSigner(me.secretKey().toHex()), emptyList())
        try {
            val note = EventBuilder.textNote("plain").signWithKeys(alice)
            val noteId = note.id().toHex()
            val comment = EventBuilder(Kind(1111u), "from afar").tags(listOf(
                listOf("E", noteId), listOf("K", "1"), listOf("P", author), listOf("e", noteId), listOf("k", "1"), listOf("p", author),
            ).map { Tag.parse(it) }).signWithKeys(bob)
            e.save(comment)
            val parent = NoteMapper.note(comment)!!
            assertEquals(true, parent.answerable)
            val expected = listOf(listOf("E", noteId), listOf("K", "1"), listOf("P", author), listOf("e", parent.id), listOf("k", "1111"), listOf("p", bob.publicKey().toHex()))
            val repo = NostrPublishRepository(e)
            // the note not stored: the root from the comment's own tags
            val named = e.eventById(repo.comment("thanks", parent.namedCommentRoot()!!, parent).eventId)!!
            assertEquals(1111, named.kind().asU16().toInt())
            assertEquals(expected, named.tags().toVec().map { it.asVec() })
            // the note stored: the root as it loaded
            e.save(note)
            val loaded = e.eventById(repo.comment("thanks again", NoteMapper.note(note)!!, parent).eventId)!!
            assertEquals(expected, loaded.tags().toVec().map { it.asVec() })
            // the answer reads back as a comment under the same note, answerable in turn
            val back = NoteMapper.note(loaded)!!
            assertEquals(noteId, back.commentRootId)
            assertEquals(parent.id, back.replyToId)
            assertEquals(true, back.answerable)
        } finally {
            e.close()
            dir.deleteRecursively()
        }
    }
}
