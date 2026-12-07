package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArticleTagsTest {
    private fun pic(name: String) = NoteAttachment(
        url = "https://m/$name.jpg", mime = "image/jpeg", sha256 = name.padEnd(64, '0'), size = 10, width = 4, height = 3,
    )

    private fun input(
        image: String? = "https://m/x.jpg", summary: String = "S", tags: List<String> = listOf("a", "b"),
        body: String = "text", pictures: List<NoteAttachment> = emptyList(), d: String = "0123456789abcdef",
    ) = ArticleInput(d, "T", summary, image, tags, body, pictures)

    @Test
    fun `a new article has its tags in the fixed order`() {
        val tags = ArticleTags.build(input(), null, 1000)
        assertEquals(
            listOf(
                listOf("d", "0123456789abcdef"), listOf("title", "T"), listOf("summary", "S"),
                listOf("image", "https://m/x.jpg"), listOf("published_at", "1000"), listOf("t", "a"), listOf("t", "b"),
            ),
            tags,
        )
    }

    @Test
    fun `blank summary and no cover leave their tags out`() {
        val tags = ArticleTags.build(input(image = null, summary = "  "), null, 1000)
        assertEquals(listOf("d", "title", "published_at", "t", "t"), tags.map { it[0] })
    }

    @Test
    fun `an imeta is written for each picture the body or the cover names and for no other`() {
        val a = pic("a")
        val b = pic("b")
        val tags = ArticleTags.build(input(image = null, body = "see ${a.url} here", pictures = listOf(a, b)), null, 1)
        val imeta = tags.filter { it[0] == "imeta" }
        assertEquals(1, imeta.size)
        assertEquals("url ${a.url}", imeta[0][1])
        val cover = ArticleTags.build(input(image = b.url, body = "x", pictures = listOf(a, b)), null, 1)
        assertEquals(listOf("url ${b.url}"), cover.filter { it[0] == "imeta" }.map { it[1] })
    }

    @Test
    fun `an edit keeps d, published_at and unknown tags in place`() {
        val base = ArticleBase(
            listOf(
                listOf("d", "x"), listOf("title", "Old"), listOf("zap", "pk", "relay", "1"), listOf("published_at", "500"),
                listOf("t", "old"), listOf("L", "ISO-639-1"), listOf("l", "de", "ISO-639-1"), listOf("client", "Other"),
                listOf("alt", "x"),
            ),
            700,
        )
        val tags = ArticleTags.build(input(d = "ignored"), base, 9999)
        assertEquals(listOf("d", "x"), tags[0])
        assertEquals(listOf("title", "T"), tags[1])
        assertEquals(listOf("published_at", "500"), tags.first { it[0] == "published_at" })
        assertTrue(tags.none { it[0] == "client" })
        assertEquals(listOf("a", "b"), tags.filter { it[0] == "t" }.map { it[1] })
        assertTrue(tags.none { it == listOf("t", "old") })
        assertEquals(listOf("zap", "L", "l", "alt"), tags.filter { it[0] in setOf("zap", "L", "l", "alt") }.map { it[0] })
        assertTrue(tags.indexOf(listOf("zap", "pk", "relay", "1")) < tags.indexOf(listOf("published_at", "500")))
        assertTrue(tags.indexOf(listOf("l", "de", "ISO-639-1")) < tags.indexOf(listOf("alt", "x")))
    }

    @Test
    fun `an edit without published_at takes the old created_at`() {
        val base = ArticleBase(listOf(listOf("d", "x"), listOf("title", "Old")), 700)
        val tags = ArticleTags.build(input(), base, 9999)
        assertEquals(listOf("published_at", "700"), tags.first { it[0] == "published_at" })
        assertEquals(1, tags.count { it[0] == "published_at" })
    }

    @Test
    fun `an edit keeps an old imeta while its url is named and drops it when not`() {
        val a = pic("a")
        val b = pic("b")
        val old = NoteAttachment.tags(listOf(a, b), false)
        val base = ArticleBase(listOf(listOf("d", "x"), listOf("title", "Old"), old[0], old[1]), 700)
        val tags = ArticleTags.build(input(image = null, body = "only ${b.url}"), base, 9999)
        assertEquals(listOf(old[1]), tags.filter { it[0] == "imeta" })
    }

    @Test
    fun `an edit adds an imeta for a picture of this session`() {
        val a = pic("a")
        val b = pic("b")
        val old = NoteAttachment.tags(listOf(a), false)
        val base = ArticleBase(listOf(listOf("d", "x"), old[0]), 700)
        val tags = ArticleTags.build(input(image = null, body = "${a.url} ${b.url}", pictures = listOf(a, b)), base, 1)
        assertEquals(listOf(old[0], NoteAttachment.tags(listOf(b), false)[0]), tags.filter { it[0] == "imeta" })
    }

    @Test
    fun `a cover that is only a url stays`() {
        val base = ArticleBase(listOf(listOf("d", "x"), listOf("image", "https://other/c.png")), 700)
        val tags = ArticleTags.build(input(image = "https://other/c.png"), base, 1)
        assertEquals(listOf(listOf("image", "https://other/c.png")), tags.filter { it[0] == "image" })
        assertTrue(tags.none { it[0] == "imeta" })
    }

    @Test
    fun `hashtags are cleaned`() {
        assertEquals(listOf("monero", "nostr"), ArticleTags.hashtags("#Monero, nostr  #monero\n"))
        assertEquals(emptyList<String>(), ArticleTags.hashtags(" , # "))
    }

    @Test
    fun `newIdentifier is 16 lower-case hex`() {
        val id = ArticleTags.newIdentifier()
        assertEquals(16, id.length)
        assertTrue(id.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `deletion names coordinate, id and kind`() {
        assertEquals(
            listOf(listOf("a", "30023:pk:d"), listOf("e", "abc"), listOf("k", "30023")),
            ArticleTags.deletion("30023:pk:d", "abc"),
        )
    }
}
