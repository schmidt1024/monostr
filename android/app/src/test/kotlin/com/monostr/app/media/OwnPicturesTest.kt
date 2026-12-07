package com.monostr.app.media

import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.FileArticleDraftStore
import com.monostr.app.data.uploadHashes
import com.monostr.app.ui.note
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.Article
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OwnPicturesTest {
    @TempDir lateinit var root: File

    private val server = "https://media.monostr.com"
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    /** The own picture post's author. */
    private val reposter = "b".repeat(64)
    private fun url(hash: String, host: String = server) = "$host/$hash.jpg"
    private fun withPictures(id: Char, vararg urls: String): Note =
        note(id, content = "text\n" + urls.joinToString("\n")).copy(media = urls.map { NoteMedia(it, NoteMedia.Kind.IMAGE) })

    private fun article(content: String = "text", vararg tags: List<String>): Article =
        Article.parse(AddressableEvent("e".repeat(64), 30023, reposter, "d", 10, listOf(listOf("d", "d")) + tags, content))!!

    private class Rig(
        notes: suspend () -> List<Note> = { emptyList() },
        profile: suspend () -> Map<String, String>? = { emptyMap() },
        val fail: Set<String> = emptySet(),
        drafts: suspend () -> Collection<String> = { emptyList() },
        stored: suspend () -> Collection<String> = { emptyList() },
        articles: suspend () -> List<Article> = { emptyList() },
        articleDrafts: suspend () -> Collection<String> = { emptyList() },
    ) {
        val deleted = ArrayList<Pair<String, String>>()
        val pictures = OwnPictures(
            MutableStateFlow("https://media.monostr.com"), notes, profile,
            delete = { s, h -> if (h in fail) throw UploadException.Unavailable() else deleted += s to h },
            draftPictures = drafts, storedProfile = stored, ownArticles = articles, articleDraftPictures = articleDrafts,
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

    @Test
    fun `a picture an own article names is not removed with a note that shows it too`() = runTest {
        val n = withPictures('1', url(a), url(b), url("c".repeat(64)))
        val r = Rig(articles = { listOf(article("see ![x]($server/$a.png)", listOf("image", url(b)))) })
        assertEquals(0, r.pictures.remove(r.pictures.candidates(n), exceptNoteId = n.id))
        assertEquals(listOf(server to "c".repeat(64)), r.deleted)
        val viaImeta = Rig(articles = { listOf(article("x", listOf("imeta", "url ${url(a)}", "m image/jpeg"))) })
        viaImeta.pictures.remove(listOf(url(a)))
        assertEquals(emptyList<Pair<String, String>>(), viaImeta.deleted)
    }

    @Test
    fun `a picture an article draft names is not removed`() = runTest {
        val r = Rig(drafts = { listOf(b) })
        assertEquals(0, r.pictures.remove(listOf(url(a), url(b))))
        assertEquals(listOf(server to a), r.deleted)
    }

    @Test
    fun `published is true for a hash an own article names`() = runTest {
        val r = Rig(articles = { listOf(article("![x]($server/$a)")) })
        assertTrue(r.pictures.published(a))
        assertFalse(r.pictures.published(b))
        assertTrue(Rig(articles = { throw IllegalStateException("db") }).pictures.published(b))
    }

    @Test
    fun `candidates of an article are its body, cover and imeta urls on the own server only`() {
        val other = url("d".repeat(64), "https://blossom.primal.net")
        val art = article(
            "a ![x]($server/$a.png) and <img src=\"${url(b)}\"> $other\n$server/$a.png",
            listOf("image", url("c".repeat(64))), listOf("imeta", "url ${url("f".repeat(64))}", "m image/jpeg"), listOf("imeta", "url $other"),
        )
        assertEquals(
            listOf("$server/$a.png", url(b), url("c".repeat(64)), url("f".repeat(64))),
            Rig().pictures.candidates(art),
        )
    }

    @Test
    fun `when the own articles cannot be read nothing is deleted`() = runTest {
        val r = Rig(articles = { throw java.io.IOException("db") })
        assertEquals(2, r.pictures.remove(listOf(url(a), url(b))))
        assertEquals(emptyList<Pair<String, String>>(), r.deleted)
    }

    @Test
    fun `held is true for a hash an article draft names, false after that draft is removed, true when the drafts cannot be read`() = runTest {
        val me = "e".repeat(64)
        val store = FileArticleDraftStore(root, Dispatchers.Unconfined)
        fun media(hash: String) = UploadedMedia(server, url(hash), "image/jpeg", hash, 1, 1, 1, null, true)
        store.save(me, ArticleDraft("one", title = "T", body = "![](${url(a)})", cover = media(b), pictures = listOf(media(a)), updatedAt = 1))
        // the session's mapping: the cover and the body's uploads of every article draft of the account
        val r = Rig(articleDrafts = { store.uploadHashes(me) })
        assertTrue(r.pictures.held(a))
        assertTrue(r.pictures.held(b.uppercase()))
        assertFalse(r.pictures.held("c".repeat(64)))
        store.remove(me, "one")
        assertFalse(r.pictures.held(a))
        assertFalse(r.pictures.held(b))
        assertTrue(Rig(articleDrafts = { throw java.io.IOException("disk") }).pictures.held("c".repeat(64)))
        // what a published note shows stays held, as before
        assertTrue(Rig(notes = { listOf(withPictures('1', url(a))) }).pictures.held(a))
    }
}
