package com.monostr.nostr.model

/** What the editor holds of an article. [pictures] are the uploads of this editing session (cover included). */
data class ArticleInput(
    val identifier: String,
    val title: String,
    val summary: String,
    val image: String?,
    val hashtags: List<String>,
    val body: String,
    val pictures: List<NoteAttachment> = emptyList(),
)

/** The published version an edit starts from. */
data class ArticleBase(val tags: List<List<String>>, val createdAt: Long)

/** Tags of a new or an edited NIP-23 article (kind 30023). */
object ArticleTags {
    const val WARN_BYTES = 65_536

    // Tags the editor sets itself; an edit replaces them and leaves every other tag alone.
    private val OWNED = setOf("title", "summary", "image", "t", "client", "nonce")

    fun newIdentifier(random: java.util.Random = java.security.SecureRandom()): String =
        buildString { repeat(16) { append("0123456789abcdef"[random.nextInt(16)]) } }

    fun hashtags(raw: String): List<String> =
        raw.split(' ', '\t', '\n', '\r', ',').map { it.trimStart('#').lowercase() }.filter { it.isNotEmpty() }.distinct()

    /** Tags without client tag and nonce (the repository adds those). [now] is used as published_at of a new article only. */
    fun build(input: ArticleInput, base: ArticleBase?, now: Long): List<List<String>> {
        // An imeta stays only while the text or the cover names its url, else it would describe nothing.
        fun named(url: String) = input.body.contains(url) || input.image == url
        val fresh = input.pictures.filter { named(it.url) }
        val cover = buildList {
            if (input.summary.isNotBlank()) add(listOf("summary", input.summary))
            input.image?.let { add(listOf("image", it)) }
        }
        val topics = input.hashtags.filter { it.isNotBlank() }.distinct().map { listOf("t", it) }
        val title = listOf("title", input.title)

        if (base == null) {
            return listOf(listOf("d", input.identifier), title) + cover + listOf(listOf("published_at", now.toString())) +
                topics + NoteAttachment.tags(fresh, sensitive = false)
        }

        val kept = mutableListOf<List<String>>()
        var titleAt = -1
        for (tag in base.tags) {
            val name = tag.firstOrNull() ?: continue
            when {
                name == "title" -> if (titleAt < 0) {
                    titleAt = kept.size
                    kept.add(title)
                }
                name in OWNED -> Unit
                name == "imeta" -> if (imetaUrl(tag)?.let(::named) == true) kept.add(tag)
                else -> kept.add(tag)
            }
        }
        if (kept.none { it[0] == "d" }) kept.add(0, listOf("d", input.identifier))
        if (titleAt < 0) {
            titleAt = kept.indexOfFirst { it[0] == "d" } + 1
            kept.add(titleAt, title)
        }
        var publishedAt = kept.indexOfFirst { it[0] == "published_at" }
        if (publishedAt < 0) {
            publishedAt = titleAt + 1
            kept.add(publishedAt, listOf("published_at", base.createdAt.toString()))
        }
        // The owned tags are re-added right after published_at so the fixed order holds for them.
        kept.addAll(publishedAt + 1, cover + topics)
        val have = kept.mapNotNull { if (it[0] == "imeta") imetaUrl(it) else null }.toSet()
        kept.addAll(NoteAttachment.tags(fresh.filter { it.url !in have }, sensitive = false))
        return kept
    }

    fun deletion(coordinate: String, eventId: String): List<List<String>> =
        listOf(listOf("a", coordinate), listOf("e", eventId), listOf("k", Article.KIND.toString()))

    private fun imetaUrl(tag: List<String>): String? =
        tag.drop(1).firstOrNull { it.startsWith("url ") }?.removePrefix("url ")
}
