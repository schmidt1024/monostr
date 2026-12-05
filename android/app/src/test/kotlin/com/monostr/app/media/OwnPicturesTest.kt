package com.monostr.app.media

import com.monostr.app.ui.note
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMedia
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OwnPicturesTest {
    private val server = "https://media.monostr.com"
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    /** The own picture post's author. */
    private val reposter = "b".repeat(64)
    private fun url(hash: String, host: String = server) = "$host/$hash.jpg"
    private fun withPictures(id: Char, vararg urls: String): Note =
        note(id, content = "text\n" + urls.joinToString("\n")).copy(media = urls.map { NoteMedia(it, NoteMedia.Kind.IMAGE) })

    private class Rig(
        notes: suspend () -> List<Note> = { emptyList() },
        profile: suspend () -> Map<String, String>? = { emptyMap() },
        val fail: Set<String> = emptySet(),
        drafts: suspend () -> Collection<String> = { emptyList() },
        stored: suspend () -> Collection<String> = { emptyList() },
    ) {
        val deleted = ArrayList<Pair<String, String>>()
        val pictures = OwnPictures(
            MutableStateFlow("https://media.monostr.com"), notes, profile,
            delete = { s, h -> if (h in fail) throw UploadException.Unavailable() else deleted += s to h },
            draftPictures = drafts, storedProfile = stored,
        )
    }

    @Test
    fun `the hash is read only from addresses on the configured server`() {
        assertEquals(a, OwnPictures.sha256Of(url(a), server))
        assertEquals(a, OwnPictures.sha256Of("$server/$a", "$server/"))
        assertNull(OwnPictures.sha256Of(url(a, "https://blossom.primal.net"), server))
        assertNull(OwnPictures.sha256Of("$server/thumbs/$a.jpg", server))
        assertNull(OwnPictures.sha256Of("$server/${"a".repeat(63)}.jpg", server))
        assertNull(OwnPictures.sha256Of("$server/$a.jpg?x=1", server))
        assertNull(OwnPictures.sha256Of("https://media.monostr.com.evil.example/$a.jpg", server))
    }

    @Test
    fun `the pictures of a deleted note are removed from the own server only`() = runTest {
        val n = withPictures('1', url(a), url(b, "https://blossom.primal.net"), "$server/not-a-hash.jpg")
        val r = Rig()
        assertEquals(listOf(url(a)), r.pictures.candidates(n))
        assertEquals(0, r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(listOf(server to a), r.deleted)
    }

    @Test
    fun `a picture another own note still shows stays`() = runTest {
        val n = withPictures('1', url(a), url(b))
        val r = Rig(notes = { listOf(n, withPictures('2', "$server/$a.png")) })
        r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id)
        assertEquals(listOf(server to b), r.deleted) // the note itself does not protect its pictures
    }

    @Test
    fun `a picture that is the profile picture or banner stays`() = runTest {
        val n = withPictures('1', url(a), url(b))
        val r = Rig(profile = { mapOf("picture" to url(a), "banner" to "$server/$b.png") })
        r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id)
        assertEquals(emptyList<Pair<String, String>>(), r.deleted)
    }

    @Test
    fun `failures are counted, the other pictures are still removed`() = runTest {
        val n = withPictures('1', url(a), url(b))
        val r = Rig(fail = setOf(a))
        assertEquals(1, r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(listOf(server to b), r.deleted)
    }

    @Test
    fun `a lookup that cannot answer protects every picture`() = runTest {
        val n = withPictures('1', url(a), url(b))
        val unknownProfile = Rig(profile = { null })
        assertEquals(2, unknownProfile.pictures.remove(unknownProfile.pictures.candidates(n), exceptNoteId = n.id))
        val brokenProfile = Rig(profile = { throw UploadException.Unavailable() })
        assertEquals(2, brokenProfile.pictures.remove(brokenProfile.pictures.candidates(n), exceptNoteId = n.id))
        val brokenNotes = Rig(notes = { throw IllegalStateException("db") })
        assertEquals(2, brokenNotes.pictures.remove(brokenNotes.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(emptyList<Pair<String, String>>(), unknownProfile.deleted + brokenProfile.deleted + brokenNotes.deleted)
    }

    @Test
    fun `a note naming the blob in upper case still protects it`() = runTest {
        val n = withPictures('1', url(a))
        val r = Rig(notes = { listOf(withPictures('2', "$server/${a.uppercase()}.png")) })
        r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id)
        assertEquals(emptyList<Pair<String, String>>(), r.deleted)
    }

    @Test
    fun `a picture a stored draft still shows stays, and unreadable drafts protect every picture`() = runTest {
        val n = withPictures('1', url(a), url(b))
        val r = Rig(drafts = { listOf(a) })
        assertEquals(0, r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(listOf(server to b), r.deleted)
        val broken = Rig(drafts = { throw java.io.IOException("disk") })
        assertEquals(2, broken.pictures.remove(broken.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(emptyList<Pair<String, String>>(), broken.deleted)
    }

    @Test
    fun `published asks the own notes and the stored profile, and a failed lookup counts as shown`() = runTest {
        val r = Rig(notes = { listOf(withPictures('2', url(a))) }, profile = { error("no network lookup before a discard") }, stored = { listOf(url(b).uppercase()) })
        assertTrue(r.pictures.published(a))
        assertTrue(r.pictures.published(b))
        assertFalse(r.pictures.published("c".repeat(64)))
        assertFalse(Rig(profile = { null }).pictures.published("c".repeat(64)), "no stored kind 0: no profile pictures")
        assertTrue(Rig(notes = { throw IllegalStateException("db") }).pictures.published("c".repeat(64)))
        assertTrue(Rig(stored = { throw IllegalStateException("db") }).pictures.published("c".repeat(64)))
    }

    @Test
    fun `an own picture post whose address is only in its imeta tag keeps the picture on the server`() = runTest {
        val hash = "d".repeat(64)
        val url = "https://media.monostr.com/$hash.jpg"
        val picturePost = Note("4".repeat(64), reposter, "a view", 1000, 20, null, null, null, emptyList(), media = listOf(NoteMedia(url, NoteMedia.Kind.IMAGE)))
        val deleted = ArrayList<String>()
        val pictures = OwnPictures(MutableStateFlow("https://media.monostr.com"), { listOf(picturePost) }, { emptyMap() }, delete = { _, h -> deleted += h })
        assertTrue(pictures.published(hash))
        pictures.remove(listOf(url), exceptNoteId = "5".repeat(64))
        assertEquals(emptyList<String>(), deleted)
    }
}
