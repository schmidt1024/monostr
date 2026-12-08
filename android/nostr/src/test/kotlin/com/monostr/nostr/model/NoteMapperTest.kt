package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rust.nostr.sdk.Coordinate
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.EventId
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Nip19Coordinate
import rust.nostr.sdk.Nip19Event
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
    fun `a comment under a picture post has it as comment root, under an article by address none`() {
        val root = "e".repeat(64)
        val onPicture = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("e", root), listOf("k", "20"))))!!
        assertEquals(root, onPicture.commentRootId)
        val onOther = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "30023"), listOf("e", root), listOf("k", "30023"))))!!
        assertNull(onOther.commentRootId)
    }

    @Test
    fun `backlog 139 - a comment under a note names its root and is answerable`() {
        val root = "e".repeat(64)
        val writer = "a".repeat(64)
        val top = NoteMapper.note(event(1111, "from afar", listOf(listOf("E", root), listOf("K", "1"), listOf("P", writer), listOf("e", root), listOf("k", "1"), listOf("p", writer))))!!
        assertEquals(Triple(root, 1, writer), Triple(top.commentRootId, top.commentRootKind, top.commentRootAuthor))
        assertTrue(top.answerable)
        // one level down: the parent is a comment, the root still the note
        val deeper = NoteMapper.note(event(1111, "and back", listOf(listOf("E", root), listOf("K", "1"), listOf("P", writer), listOf("e", "c".repeat(64)), listOf("k", "1111"))))!!
        assertEquals(root, deeper.commentRootId)
        assertTrue(deeper.answerable)
    }

    @Test
    fun `backlog 139 - a comment under a note with a malformed or missing root id is not answerable`() {
        for (tags in listOf(listOf(listOf("E", "nope"), listOf("K", "1")), listOf(listOf("K", "1")), listOf(listOf("E", "E".repeat(64)), listOf("K", "1")))) {
            val n = NoteMapper.note(event(1111, "x", tags))!!
            assertNull(n.commentRootId, tags.toString())
            assertFalse(n.answerable, tags.toString())
        }
    }

    @Test
    fun `backlog 139 - a note itself still takes no comments`() {
        val note = NoteMapper.note(event(1, "hello", emptyList()))!!
        assertFalse(note.takesComments)
        assertFalse(1 in PostKinds.COMMENTED)
        assertTrue(note.answerable)
    }

    @Test
    fun `a comment under a picture post names its root author by P, a malformed or missing one is none`() {
        val root = "e".repeat(64)
        val writer = "a".repeat(64)
        val named = NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("P", writer), listOf("e", root))))!!
        assertEquals(writer, named.commentRootAuthor)
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"), listOf("P", "A".repeat(64)))))!!.commentRootAuthor)
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "20"))))!!.commentRootAuthor)
        // under a root of a kind that is never answered by id no root is read, so no author either
        assertNull(NoteMapper.note(event(1111, "nice", listOf(listOf("E", root), listOf("K", "30023"), listOf("P", writer))))!!.commentRootAuthor)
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

    // backlog 137: NIP-84 highlights (kind 9802) map from their tags; the content is the passage and is never parsed

    private fun highlight(content: String, tags: List<List<String>>, withQuote: Boolean = true) =
        NoteMapper.note(event(9802, content, tags), withQuote)

    @Test
    fun `a highlight maps passage, comment and article source`() {
        val pk = keys.publicKey().toHex()
        val n = highlight("The passage", listOf(listOf("comment", "Mine"), listOf("a", "30023:$pk:d1", "wss://r.example"), listOf("p", pk)))!!
        assertEquals(9802, n.kind)
        assertEquals("The passage", n.highlight!!.passage)
        assertEquals("The passage", n.content)
        assertEquals("Mine", n.displayContent)
        assertEquals("Mine", n.highlight!!.comment)
        assertEquals(AddressRef(30023, pk, "d1", listOf("wss://r.example")), n.addressRef)
        assertNull(n.quotedId)
        assertNull(n.highlight!!.url)
        assertEquals(listOf(pk), n.highlight!!.sourceAuthors)
        assertTrue(n.isHighlight)
        assertTrue(n.noPreview)
    }

    @Test
    fun `an a tag of another kind is skipped for the e`() {
        val pk = keys.publicKey().toHex()
        val id = "d".repeat(64)
        val n = highlight("p", listOf(listOf("a", "30311:$pk:x"), listOf("e", id)))!!
        assertNull(n.addressRef)
        assertEquals(id, n.quotedId)
    }

    @Test
    fun `the e source comes before the r`() {
        val id = "d".repeat(64)
        val n = highlight("p", listOf(listOf("e", id), listOf("r", "https://ex.com/p")))!!
        assertEquals(id, n.quotedId)
        assertNull(n.highlight!!.url)
    }

    @Test
    fun `a mention r is not the source`() {
        val n = highlight("p", listOf(listOf("r", "https://a.com", "mention"), listOf("r", "https://b.com/x")))!!
        assertEquals("https://b.com/x", n.highlight!!.url)
        assertNull(highlight("p", listOf(listOf("r", "http://c.com")))!!.highlight!!.url)
    }

    @Test
    fun `a highlight without a source keeps its passage`() {
        val n = highlight("Only words", emptyList())!!
        assertEquals("Only words", n.highlight!!.passage)
        assertNull(n.addressRef)
        assertNull(n.quotedId)
        assertNull(n.highlight!!.url)
        assertEquals("", n.displayContent)
        assertNull(n.highlight!!.comment)
    }

    @Test
    fun `a blank highlight is dropped`() {
        assertNull(highlight("  \n ", listOf(listOf("r", "https://b.com/x"))))
    }

    @Test
    fun `a highlight is no reply`() {
        val pk = keys.publicKey().toHex()
        val n = highlight("p", listOf(listOf("e", "d".repeat(64), "", "reply"), listOf("p", pk)))!!
        assertNull(n.rootId)
        assertNull(n.replyToId)
        assertTrue(n.mentionedPubkeys.isEmpty())
        assertFalse(n.isReply)
    }

    @Test
    fun `a comment's nevent, naddr and picture make no card`() {
        val pk = keys.publicKey().toHex()
        val nevent = Nip19Event(EventId.parse("d".repeat(64)), null, null, emptyList()).toBech32()
        val naddr = Nip19Coordinate(Coordinate(Kind(30023u), keys.publicKey(), "other"), emptyList()).toBech32()
        val n = highlight("p", listOf(
            listOf("comment", "see nostr:$nevent nostr:$naddr https://x.org/a.jpg"), listOf("a", "30023:$pk:d1"),
        ))!!
        assertNull(n.quotedId)
        assertEquals(AddressRef(30023, pk, "d1"), n.addressRef)
        assertTrue(n.media.isEmpty())
        assertTrue(n.noPreview)
    }

    @Test
    fun `the passage is never parsed`() {
        val nevent = Nip19Event(EventId.parse("d".repeat(64)), null, null, emptyList()).toBech32()
        val invoice = "lnbc210u1p4wwjrypp5kgphh5lvzpptnsxay3rclz803akay574hxz64qv2cpe5qyx66p9qhp54k6ularuecp7avwy2fy0sywvse0gjrxf34ws4tcuyalpukl87pzqcqzysxqrrssrzjqv3dpepm8kfdxrk3sl6wzqdf49s9c0h9ljtjrek6c08r6aejlwcnur0dwyqqvusqqqqqqqlgqqqq86qqjqsp5vxyxnphtncx2scesrfrhmygqz2s4etxsjvzyz8nqwhh0qz75eg8q9qxpqysgqf6uk2y0rqql8re7pyrp9d8cthrlzhdnftx4dahu6jeusvvn0emj88q4280k6f8pmpkpczhvnwx4tm5p6098yuvzxky928ktmyfw7mmgp33s5vq"
        val passage = "nostr:$nevent\nhttps://x.org/a.jpg\n$invoice"
        val n = highlight(passage, emptyList())!!
        assertTrue(n.media.isEmpty())
        assertNull(n.invoice)
        assertNull(n.quotedId)
        assertNull(n.addressRef)
        assertEquals(passage, n.highlight!!.passage)
    }

    @Test
    fun `a quote card's highlight has no inner quote`() {
        val n = highlight("p", listOf(listOf("e", "d".repeat(64))), withQuote = false)!!
        assertNull(n.quotedId)
        assertEquals("p", n.highlight!!.passage)
    }

    @Test
    fun `the e source id is kept on the highlight whatever withQuote says`() {
        val id = "d".repeat(64)
        // a quote card decodes without the inner quote, yet has to resolve the source to judge the passage
        assertEquals(id, highlight("p", listOf(listOf("e", id)), withQuote = false)!!.highlight!!.sourceEvent)
        assertEquals(id, highlight("p", listOf(listOf("e", id)))!!.highlight!!.sourceEvent)
        // an article or a url source names no event
        val pk = keys.publicKey().toHex()
        assertNull(highlight("p", listOf(listOf("a", "30023:$pk:d1"), listOf("e", id)), withQuote = false)!!.highlight!!.sourceEvent)
        assertNull(highlight("p", listOf(listOf("r", "https://b.com/x")), withQuote = false)!!.highlight!!.sourceEvent)
    }

    @Test
    fun `a p tag marked mention names someone in the comment, not a source author`() {
        val source = "c".repeat(64)
        val named = "b".repeat(64)
        val n = highlight("p", listOf(listOf("e", "d".repeat(64)), listOf("p", named, "", "mention"), listOf("p", source)))!!
        assertEquals(listOf(source), n.highlight!!.sourceAuthors)
        // nor is it the relays' author guess
        assertEquals(source, n.quoteAuthor)
        val onlyMention = highlight("p", listOf(listOf("e", "d".repeat(64)), listOf("p", named, "wss://r.example", "mention")))!!
        assertTrue(onlyMention.highlight!!.sourceAuthors.isEmpty())
        assertNull(onlyMention.quoteAuthor)
    }

    @Test
    fun `content-warning and nsfw in the comment make it sensitive`() {
        assertTrue(highlight("p", listOf(listOf("comment", "#nsfw here")))!!.isSensitive)
        assertTrue(highlight("p", listOf(listOf("content-warning", "spoiler")))!!.isSensitive)
        assertFalse(highlight("p", listOf(listOf("comment", "fine")))!!.isSensitive)
    }

    @Test
    fun `a snapshot note written before highlights reads without the new field`() {
        val json = """{"id":"x","author":"y","content":"hi","createdAt":1,"kind":1,"rootId":null,"replyToId":null,"repostOf":null,"mentionedPubkeys":[]}"""
        val n = lenient.decodeFromString(Note.serializer(), json)
        assertNull(n.highlight)
        assertFalse(n.isHighlight)
        assertEquals("hi", n.translationText)
    }

    private fun urlOf(vararg r: String): String? = highlight("p", r.map { listOf("r", it) })!!.highlight!!.url

    @Test
    fun `a look-alike host is stored and shown in punycode, as in a note`() {
        val url = urlOf("https://pаypal.com/login")
        assertEquals("https://xn--pypal-4ve.com/login", url)
        assertEquals("xn--pypal-4ve.com/login", Highlights.shownUrl(url!!))
    }

    @Test
    fun `a bidi override or a zero-width character makes an r no source, the next r may be`() {
        assertNull(urlOf("https://ex.com/‮gnp.exe"))
        assertNull(urlOf("https://ex​.com/a"))
        assertNull(urlOf("https://ex.com/a​b"))
        assertEquals("https://b.com/x", urlOf("https://ex.com/‮x", "https://b.com/x"))
    }

    @Test
    fun `a user part is dropped from the source, the host shown is where it opens`() {
        val url = urlOf("https://good.example@evil.example/")
        assertEquals("https://evil.example/", url)
        assertEquals("evil.example", Highlights.shownUrl(url!!))
    }

    @Test
    fun `an upper-case host is stored and shown in lower case`() {
        val url = urlOf("https://EX.com/A")
        assertEquals("https://ex.com/A", url)
        assertEquals("ex.com/A", Highlights.shownUrl(url!!))
    }

    @Test
    fun `an unparsable https string is no source`() {
        assertNull(urlOf("https://ex.com/a b"))
        assertNull(urlOf("https://"))
        assertNull(urlOf("https://[bad/x"))
    }

    @Test
    fun `an e source keeps a public wss hint only`() {
        val id = "d".repeat(64)
        assertEquals(listOf("wss://relay.example.com"), highlight("p", listOf(listOf("e", id, "wss://relay.example.com/")))!!.quoteRelays)
        assertTrue(highlight("p", listOf(listOf("e", id, "wss://abcdef.onion")))!!.quoteRelays.isEmpty())
        assertTrue(highlight("p", listOf(listOf("e", id, "ws://relay.example.com")))!!.quoteRelays.isEmpty())
    }

    @Test
    fun `an e source's author is its fifth element, else the first hex p`() {
        val id = "d".repeat(64)
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        assertEquals(a, highlight("p", listOf(listOf("e", id, "", "", a), listOf("p", b)))!!.quoteAuthor)
        assertEquals(b, highlight("p", listOf(listOf("e", id), listOf("p", "nothex"), listOf("p", b)))!!.quoteAuthor)
    }

    @Test
    fun `an e source's authors come from hex p tags alone`() {
        val b = "b".repeat(64)
        val n = highlight("p", listOf(listOf("e", "d".repeat(64)), listOf("p", b), listOf("p", "nothex"), listOf("p", "C".repeat(64)), listOf("p", b)))!!
        assertEquals(listOf(b), n.highlight!!.sourceAuthors)
    }

    @Test
    fun `the e source's author hint joins the source authors, also in a quote card`() {
        val id = "d".repeat(64)
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val tags = listOf(listOf("e", id, "", "", a), listOf("p", b), listOf("p", a))
        assertEquals(listOf(a, b), highlight("p", tags)!!.highlight!!.sourceAuthors)
        // the inner note of a quote card has no quoteAuthor: the hint must still hide it
        val inner = highlight("p", tags, withQuote = false)!!
        assertNull(inner.quoteAuthor)
        assertEquals(listOf(a, b), inner.highlight!!.sourceAuthors)
    }

    @Test
    fun `an invalid or upper-case e author hint is dropped`() {
        val id = "d".repeat(64)
        assertEquals(emptyList<String>(), highlight("p", listOf(listOf("e", id, "", "", "nothex")))!!.highlight!!.sourceAuthors)
        assertEquals(emptyList<String>(), highlight("p", listOf(listOf("e", id, "", "", "A".repeat(64))), withQuote = false)!!.highlight!!.sourceAuthors)
    }

    @Test
    fun `an e that did not become the source adds no author`() {
        val pk = keys.publicKey().toHex()
        val n = highlight("p", listOf(listOf("a", "30023:$pk:d1"), listOf("e", "d".repeat(64), "", "", "a".repeat(64))))!!
        assertEquals(listOf(pk), n.highlight!!.sourceAuthors)
    }
}
