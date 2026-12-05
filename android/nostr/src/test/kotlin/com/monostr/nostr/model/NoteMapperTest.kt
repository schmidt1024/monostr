package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag

/**
 * Backlog 135: picture posts (kind 20, NIP-68) and video posts (kinds 21 and 22, NIP-71) map to notes like kind 1; generic
 * reposts (kind 16, NIP-18) map to repost notes, drawn only when they point at a kind the app can draw.
 */
class NoteMapperTest {
    private val keys = Keys.generate()

    private fun event(kind: Int, content: String, tags: List<List<String>>) =
        EventBuilder(Kind(kind.toUShort()), content).tags(tags.map { Tag.parse(it) }).signWithKeys(keys)

    private fun picture(url: String) = listOf("imeta", "url $url", "m image/jpeg", "dim 1200x800")
    private fun video(url: String) = listOf("imeta", "url $url", "m video/mp4")

    @Test
    fun `a picture post maps with its title and its pictures in tag order`() {
        val n = NoteMapper.note(event(20, "two views", listOf(
            listOf("title", "Harbour"), picture("https://m.example/1.jpg"), picture("https://m.example/2.jpg"),
        )))!!
        assertEquals(20, n.kind)
        assertEquals("Harbour", n.title)
        assertEquals(listOf("https://m.example/1.jpg", "https://m.example/2.jpg"), n.media.map { it.url })
        assertTrue(n.media.all { it.kind == NoteMedia.Kind.IMAGE })
        assertEquals(1200 to 800, n.media[0].dim)
        assertEquals("two views", n.displayContent)
        assertNull(n.rootId)
        assertTrue(n.isMediaPost)
        assertTrue(n.takesComments)
    }

    @Test
    fun `a video post with empty content has its video from imeta`() {
        for (kind in listOf(21, 22)) {
            val n = NoteMapper.note(event(kind, "", listOf(video("https://m.example/a.mp4"))))!!
            assertEquals(kind, n.kind)
            assertEquals(1, n.media.size)
            assertEquals("https://m.example/a.mp4", n.media[0].url)
            assertEquals(NoteMedia.Kind.VIDEO, n.media[0].kind)
            assertEquals("", n.displayContent)
        }
    }

    @Test
    fun `a picture post without imeta or a url keeps its text and no media`() {
        val n = NoteMapper.note(event(20, "only words", emptyList()))!!
        assertEquals(20, n.kind)
        assertTrue(n.media.isEmpty())
        assertEquals("only words", n.displayContent)
        assertNull(n.title)
    }

    @Test
    fun `a long title with a line break becomes one line cut to the limit`() {
        val long = "a".repeat(100) + "\n  " + "b".repeat(4899)
        val n = NoteMapper.note(event(20, "", listOf(listOf("title", long))))!!
        assertEquals(PostKinds.TITLE_MAX, n.title!!.codePointCount(0, n.title!!.length))
        assertFalse('\n' in n.title!!)
        assertEquals("a".repeat(100) + " " + "b".repeat(99), n.title)
    }

    @Test
    fun `a title is cut without splitting a surrogate pair`() {
        val title = "x" + "😀".repeat(300)
        val n = NoteMapper.note(event(21, "", listOf(listOf("title", title))))!!
        assertEquals(PostKinds.TITLE_MAX, n.title!!.codePointCount(0, n.title!!.length))
        assertTrue(n.title!!.last().isLowSurrogate())
    }

    @Test
    fun `unicode line and space separators become one space`() {
        assertEquals("Harbour at dawn", NoteMapper.note(event(20, "", listOf(listOf("title", "Harbour\u2028at\u00A0\u00A0dawn"))))!!.title)
    }

    @Test
    fun `a blank title is none`() {
        assertNull(NoteMapper.note(event(22, "", listOf(listOf("title", " \n\t "))))!!.title)
    }

    @Test
    fun `a kind 1 has no title even with the tag`() {
        assertNull(NoteMapper.note(event(1, "hi", listOf(listOf("title", "Harbour"))))!!.title)
    }

    @Test
    fun `content warning, hashtags and client are read as for kind 1`() {
        val n = NoteMapper.note(event(20, "", listOf(
            listOf("content-warning", "spoiler"), listOf("t", "Harbour"), listOf("client", "Olas"), picture("https://m.example/1.jpg"),
        )))!!
        assertEquals("spoiler", n.contentWarning)
        assertEquals(listOf("harbour"), n.hashtags)
        assertEquals("Olas", n.client)
    }

    @Test
    fun `a comment under a picture post has it as comment root, under a note none`() {
        val root = "e".repeat(64)
        val onPicture = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("e", root), listOf("k", "20"))))!!
        assertEquals(root, onPicture.commentRootId)
        val onNote = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "1"), listOf("e", root), listOf("k", "1"))))!!
        assertNull(onNote.commentRootId)
    }

    @Test
    fun `a comment under a picture post names its root author by P, a malformed or missing one is none`() {
        val root = "e".repeat(64)
        val writer = "a".repeat(64)
        val named = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("P", writer), listOf("e", root))))!!
        assertEquals(writer, named.commentRootAuthor)
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("P", "A".repeat(64)))))!!.commentRootAuthor)
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"))))!!.commentRootAuthor)
        // under a note no root is read, so no author either
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "1"), listOf("P", writer))))!!.commentRootAuthor)
    }

    @Test
    fun `a kind 1 note neither is a media post nor takes comments`() {
        val n = NoteMapper.note(event(1, "hi", emptyList()))!!
        assertFalse(n.isMediaPost)
        assertFalse(n.takesComments)
    }

    private val reposter = Keys.generate()

    private fun repost(content: String, tags: List<List<String>>) =
        EventBuilder(Kind(16u), content).tags(tags.map { Tag.parse(it) }).signWithKeys(reposter)

    private fun resolving(vararg events: rust.nostr.sdk.Event): (String) -> rust.nostr.sdk.Event? =
        { id -> events.firstOrNull { it.id().toHex() == id } }

    @Test
    fun `a generic repost of a poll in the store has the poll as original`() {
        val poll = event(1068, "lunch?", listOf(listOf("option", "a", "pizza"), listOf("option", "b", "soup")))
        val n = NoteMapper.note(repost("", listOf(listOf("e", poll.id().toHex()), listOf("k", "1068"), listOf("p", keys.publicKey().toHex()))), resolveRepost = resolving(poll))!!
        assertEquals(16, n.kind)
        assertTrue(n.isRepost)
        assertEquals("", n.content)
        assertEquals(1068, n.repostOf?.kind)
        assertEquals(poll.id().toHex(), n.repostedId)
        assertEquals(1068, n.repostedKind)
        assertNull(n.addressRef)
        assertTrue(n.drawableRepost)
    }

    @Test
    fun `a generic repost of an article carries its address and no original, also beside an e tag`() {
        val pk = keys.publicKey().toHex()
        val article = event(30023, "long read", listOf(listOf("d", "post")))
        val n = NoteMapper.note(
            repost("", listOf(listOf("e", article.id().toHex()), listOf("a", "30023:$pk:post"), listOf("k", "30023"))),
            resolveRepost = resolving(article),
        )!!
        assertEquals(AddressRef(30023, pk, "post"), n.addressRef)
        assertNull(n.repostOf)
        assertTrue(n.drawableRepost)
        // the address alone is enough
        val bare = NoteMapper.note(repost("", listOf(listOf("a", "30023:$pk:post"), listOf("k", "30023"))))!!
        assertEquals(AddressRef(30023, pk, "post"), bare.addressRef)
        assertTrue(bare.drawableRepost)
        // without the `a` tag the article found by id gives the address
        val byId = NoteMapper.note(repost("", listOf(listOf("e", article.id().toHex()), listOf("k", "30023"))), resolveRepost = resolving(article))!!
        assertEquals(AddressRef(30023, pk, "post"), byId.addressRef)
        assertNull(byId.repostOf)
    }

    @Test
    fun `a generic repost of a kind the app cannot draw is mapped but not drawable`() {
        val n = NoteMapper.note(repost("", listOf(listOf("e", "a".repeat(64)), listOf("k", "30311"))))!!
        assertEquals(30311, n.repostedKind)
        assertNull(n.repostOf)
        assertFalse(n.drawableRepost)
    }

    @Test
    fun `without a k tag the original's own kind decides`() {
        val zap = event(9735, "", emptyList())
        val zapRepost = NoteMapper.note(repost("", listOf(listOf("e", zap.id().toHex()))), resolveRepost = resolving(zap))!!
        assertEquals(9735, zapRepost.repostedKind)
        assertFalse(zapRepost.drawableRepost)
        val picture = event(20, "view", listOf(picture("https://m.example/1.jpg")))
        val pictureRepost = NoteMapper.note(repost("", listOf(listOf("e", picture.id().toHex()))), resolveRepost = resolving(picture))!!
        assertEquals(20, pictureRepost.repostOf?.kind)
        assertTrue(pictureRepost.drawableRepost)
    }

    @Test
    fun `a k tag that the original contradicts does not keep the repost`() {
        val reaction = event(7, "+", emptyList())
        val n = NoteMapper.note(repost("", listOf(listOf("e", reaction.id().toHex()), listOf("k", "1"))), resolveRepost = resolving(reaction))!!
        assertEquals(7, n.repostedKind)
        assertFalse(n.drawableRepost)
    }

    @Test
    fun `a drawable k whose original has not arrived stays drawable`() {
        val n = NoteMapper.note(repost("", listOf(listOf("e", "b".repeat(64)), listOf("k", "20"))))!!
        assertNull(n.repostOf)
        assertEquals("b".repeat(64), n.repostedId)
        assertTrue(n.drawableRepost)
    }

    @Test
    fun `a verified embedded original counts, one whose id differs from the e tag is ignored`() {
        val picture = event(20, "view", listOf(picture("https://m.example/1.jpg")))
        val other = event(20, "other", listOf(picture("https://m.example/2.jpg")))
        val embedded = NoteMapper.note(repost(picture.asJson(), listOf(listOf("e", picture.id().toHex()), listOf("k", "20"))))!!
        assertEquals("view", embedded.repostOf?.content)
        val mismatched = repost(picture.asJson(), listOf(listOf("e", other.id().toHex()), listOf("k", "20")))
        assertNull(NoteMapper.note(mismatched)!!.repostOf)
        assertEquals("other", NoteMapper.note(mismatched, resolveRepost = resolving(other))!!.repostOf?.content)
    }

    @Test
    fun `a generic repost without a usable e or a tag is not drawable`() {
        val none = NoteMapper.note(repost("", listOf(listOf("k", "1"))))!!
        assertFalse(none.drawableRepost)
        val malformed = NoteMapper.note(repost("", listOf(listOf("e", "not-an-id"), listOf("a", "30023:nokey:post"), listOf("k", "1"))))!!
        assertNull(malformed.repostedId)
        assertNull(malformed.addressRef)
        assertFalse(malformed.drawableRepost)
    }

    @Test
    fun `a kind 6 is always drawable, its k-less original whatever it is`() {
        val n = NoteMapper.note(EventBuilder(Kind(6u), "").tags(listOf(Tag.parse(listOf("e", "c".repeat(64))))).signWithKeys(reposter))!!
        assertTrue(n.isRepost)
        assertNull(n.repostedKind)
        assertTrue(n.drawableRepost)
    }

    private val lenient = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test
    fun `a snapshot note written before generic reposts reads without the new field`() {
        val json = """{"id":"x","author":"y","content":"","createdAt":1,"kind":6,"rootId":null,"replyToId":null,"repostOf":null,"mentionedPubkeys":[]}"""
        val n = lenient.decodeFromString(Note.serializer(), json)
        assertNull(n.repostedKind)
    }

    @Test
    fun `a repost of a repost has no original and is not drawable, both ways`() {
        val note = event(1, "orig", emptyList())
        val generic = repost("", listOf(listOf("e", note.id().toHex()), listOf("k", "1")))
        val plain = EventBuilder(Kind(6u), note.asJson()).tags(listOf(Tag.parse(listOf("e", note.id().toHex())))).signWithKeys(reposter)
        val sixOfSixteen = NoteMapper.note(
            EventBuilder(Kind(6u), "").tags(listOf(Tag.parse(listOf("e", generic.id().toHex())))).signWithKeys(reposter), resolveRepost = resolving(generic),
        )!!
        assertNull(sixOfSixteen.repostOf)
        assertFalse(sixOfSixteen.drawableRepost)
        val sixteenOfSix = NoteMapper.note(repost(plain.asJson(), listOf(listOf("e", plain.id().toHex()))))!!
        assertNull(sixteenOfSix.repostOf)
        assertFalse(sixteenOfSix.drawableRepost)
        // a plain repost of a note is still drawn
        assertTrue(NoteMapper.note(plain)!!.drawableRepost)
    }
}
