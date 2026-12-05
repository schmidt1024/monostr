package com.monostr.nostr.model

import com.monostr.tips.Kinds
import com.monostr.tips.event.EventJson
import rust.nostr.sdk.Event
import rust.nostr.sdk.Metadata
import com.monostr.tips.event.Event as JsonEvent

/** Maps rust-nostr events to the app's [Note] / [Profile] models. */
object NoteMapper {
    /**
     * The event crosses the FFI once, as JSON, and is read in Kotlin: reading kind, tags (one call per tag), content,
     * id and author one by one cost about 20 ms per note on a phone, a second per page.
     */
    fun note(event: Event, withQuote: Boolean = true, resolveRepost: (String) -> Event? = { null }): Note? =
        note(EventJson.decode(event.asJson()), withQuote, resolveRepost)

    internal fun note(event: JsonEvent, withQuote: Boolean = true, resolveRepost: (String) -> Event? = { null }): Note? {
        val tags = event.tags
        return when (event.kind) {
            // a NIP-22 comment reads like a note: its lowercase `e` is the parent; directly under an article that `e` (when there is one)
            // names the article's version, so [articleParent] marks the comment and the walks stop there instead of loading it
            // backlog 135: picture and video posts read like a note, their media sit in `imeta` tags
            1, Kinds.COMMENT, Kinds.POLL, in PostKinds.MEDIA -> {
                val refs = Nip10.parse(tags)
                val parsed = NoteMedia.parse(event.content, tags, withQuote)
                val commentRootId = if (event.kind == Kinds.COMMENT) commentRoot(tags) else null
                Note(
                    id = event.id, author = event.pubkey, content = event.content,
                    createdAt = event.createdAt, kind = event.kind, powBits = Nip13.effectiveBits(event.id, tags),
                    rootId = refs.rootId, replyToId = refs.replyToId, repostOf = null,
                    mentionedPubkeys = tags.filter { it.size >= 2 && it[0] == "p" && Hex64.isValid(it[1]) }.map { it[1] },
                    media = parsed.media,
                    noPreview = NoPreview.of(tags),
                    contentWarning = tags.firstOrNull { it.isNotEmpty() && it[0] == "content-warning" }?.let { it.getOrNull(1) ?: "" },
                    hashtags = tags.filter { it.size >= 2 && it[0] == "t" }.map { it[1].lowercase() }.distinct(),
                    displayContent = parsed.displayContent,
                    quotedId = parsed.quote?.id,
                    quoteRelays = parsed.quote?.relays.orEmpty(),
                    client = client(tags),
                    rootHint = refs.rootHint, replyHint = refs.replyHint,
                    quoteAuthor = parsed.quote?.author,
                    addressRef = parsed.address,
                    invoice = parsed.invoice,
                    articleParent = if (event.kind == Kinds.COMMENT) articleParent(tags) else null,
                    language = LanguageLabel.of(tags),
                    poll = if (event.kind == Kinds.POLL) Polls.parse(tags) else null,
                    commentRootId = commentRootId,
                    commentRootKind = if (commentRootId != null) rootKind(tags) else null,
                    commentRootAuthor = if (commentRootId != null) rootAuthor(tags) else null,
                    title = if (event.kind in PostKinds.MEDIA) title(tags) else null,
                    expiresAt = Expiration.of(tags),
                )
            }
            // backlog 135: a generic repost (kind 16) reads like a kind 6, but an article it names by address stays an address
            6, PostKinds.GENERIC_REPOST -> {
                // a stranger's tag: anything but an id would end in a route or a lookup that cannot take it
                val referencedId = tags.firstOrNull { it.size >= 2 && it[0] == "e" }?.get(1)?.takeIf(Hex64::isValid)
                val generic = event.kind == PostKinds.GENERIC_REPOST
                val named = if (generic) repostedArticle(tags) else null
                // the article's card reads the newest version by address: the version the `e` names is not looked up
                val original = if (named != null) null else {
                    (verifiedEmbedded(event.content, referencedId) ?: referencedId?.let(resolveRepost))?.let(::decoded)
                }
                // a repost of an article without its `a` tag: the original found by id gives the address
                val address = named ?: original?.takeIf { generic && it.kind == Article.KIND }
                    ?.let { Article.refOfCoordinate("${it.kind}:${it.pubkey}:${it.firstTagValue("d").orEmpty()}") }
                Note(
                    id = event.id, author = event.pubkey, content = "", powBits = Nip13.effectiveBits(event.id, tags),
                    createdAt = event.createdAt, kind = event.kind,
                    rootId = null, replyToId = null,
                    // a repost of a repost would draw an empty card: it has no original note, see [Note.drawableRepost]
                    repostOf = original?.takeUnless { it.kind in REPOSTS }?.let { note(it) },
                    mentionedPubkeys = emptyList(),
                    client = client(tags),
                    expiresAt = Expiration.of(tags),
                    repostedId = referencedId ?: original?.id,
                    addressRef = address,
                    // the original's own kind, once it is here, beats a stranger's `k`: a false one would wait for it forever
                    repostedKind = original?.kind ?: if (generic) repostedKind(tags) else null,
                )
            }
            else -> null
        }
    }

    /**
     * The article a kind 1111 sits directly under: its root `A` tag is a `30023:<pubkey>:<d>` coordinate and the parent is that
     * same coordinate (lowercase `a`) or, from clients that only name the shown version, the parent kind `k` is 30023.
     * A comment below another comment names the article only as root, so it has none.
     */
    internal fun articleParent(tags: List<List<String>>): AddressRef? {
        val root = tags.firstOrNull { it.size >= 2 && it[0] == "A" }?.get(1) ?: return null
        val ref = Article.refOfCoordinate(root) ?: return null
        val parentCoordinate = tags.firstOrNull { it.size >= 2 && it[0] == "a" }?.get(1)
        val parentKind = tags.firstOrNull { it.size >= 2 && it[0] == "k" }?.get(1)
        return ref.takeIf { parentCoordinate == root || (parentCoordinate == null && parentKind == Article.KIND.toString()) }
    }

    /** The id in the root tag `E` of a NIP-22 comment whose root kind `K` is in [PostKinds.COMMENTED]; null otherwise or for a malformed id. */
    internal fun commentRoot(tags: List<List<String>>): String? {
        if (rootKind(tags) !in PostKinds.COMMENTED) return null
        return tags.firstOrNull { it.size >= 2 && it[0] == "E" }?.get(1)?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /** A NIP-22 comment's root author, from its first `P` tag; null for anything but a lowercase hex key. */
    private fun rootAuthor(tags: List<List<String>>): String? = tags.firstOrNull { it.size >= 2 && it[0] == "P" }?.get(1)?.takeIf(Hex64::isValid)

    /** A NIP-22 comment's root kind, from its first `K` tag. */
    private fun rootKind(tags: List<List<String>>): Int? = tags.firstOrNull { it.size >= 2 && it[0] == "K" }?.get(1)?.toIntOrNull()

    /**
     * [raw] trimmed with every run of whitespace one space. A stranger's title may break its line with U+2028 or pad it with
     * no-break spaces, so Unicode whitespace counts, read by [Char.isWhitespace] (plus NEL, which it leaves out): not a regex,
     * Android's engine refuses the `(?U)` flag and the class would not load there (the release crashed at start).
     */
    private fun collapsed(raw: String): String {
        val out = StringBuilder(raw.length)
        var gap = false
        for (c in raw) {
            if (c.isWhitespace() || c == '\u0085') {
                gap = true
                continue
            }
            if (gap && out.isNotEmpty()) out.append(' ')
            gap = false
            out.append(c)
        }
        return out.toString()
    }

    /**
     * The first `title` tag as one line: trimmed, every run of whitespace (line breaks too) one space, cut to [PostKinds.TITLE_MAX]
     * code points so a pair of surrogates is never split; null without a tag or for a blank one.
     */
    internal fun title(tags: List<List<String>>): String? {
        val raw = tags.firstOrNull { it.size >= 2 && it[0] == "title" }?.get(1) ?: return null
        val line = collapsed(raw).takeIf { it.isNotEmpty() } ?: return null
        if (line.codePointCount(0, line.length) <= PostKinds.TITLE_MAX) return line
        return line.substring(0, line.offsetByCodePoints(0, PostKinds.TITLE_MAX)).trimEnd()
    }

    /** The repost kinds: a repost of one of them is not drawn. */
    private val REPOSTS = setOf(6, PostKinds.GENERIC_REPOST)

    /** Backlog 135: the article a generic repost names in its first `a` tag (a `30023:<pubkey>:<d>` coordinate); null for any other tag. */
    internal fun repostedArticle(tags: List<List<String>>): AddressRef? =
        tags.firstOrNull { it.size >= 2 && it[0] == "a" }?.get(1)?.let(Article::refOfCoordinate)

    /** Backlog 135: the kind a generic repost names in its first `k` tag; null without one or for a tag that is no number. */
    internal fun repostedKind(tags: List<List<String>>): Int? =
        tags.firstOrNull { it.size >= 2 && it[0] == "k" }?.get(1)?.toIntOrNull()

    /** The first `client` tag's name, trimmed and cut to [Note.CLIENT_MAX]; null for no tag, a bare tag or a blank name. */
    fun client(tags: List<List<String>>): String? =
        tags.firstOrNull { it.firstOrNull() == "client" }?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.take(Note.CLIENT_MAX)

    /**
     * The note embedded in a repost (kind 6 or 16), only if its id and signature verify and, when the repost
     * has an `e` tag, the tag points at that same id. Anything else could be forged by the
     * reposter and is ignored.
     */
    fun verifiedEmbedded(repost: Event): Event? =
        verifiedEmbedded(repost.content(), repost.tags().toVec().map { it.asVec() }.firstOrNull { it.size >= 2 && it[0] == "e" }?.get(1))

    /** [verifiedEmbedded] for an event already read in Kotlin. */
    internal fun verifiedEmbedded(repost: JsonEvent): Event? = verifiedEmbedded(repost.content, repost.firstTagValue("e"))

    /** [event] read in Kotlin: one FFI call instead of one per field and tag. */
    fun decoded(event: Event): JsonEvent = EventJson.decode(event.asJson())

    /** [verifiedEmbedded] for a repost's [content] and the id its first `e` tag names ([referencedId]). */
    internal fun verifiedEmbedded(content: String, referencedId: String?): Event? {
        val embedded = content.takeIf { it.isNotBlank() }?.let { runCatching { Event.fromJson(it) }.getOrNull() } ?: return null
        if (!runCatching { embedded.verify() }.getOrDefault(false)) return null
        if (referencedId != null && referencedId != embedded.id().toHex()) return null
        return embedded
    }

    fun profile(pubkey: String, metadata: Metadata?): Profile {
        val r = metadata?.asRecord() ?: return Profile.empty(pubkey)
        return Profile(pubkey, r.name, r.displayName, r.picture, r.about, r.nip05?.let(ProfileJson::plainNip05), banner = r.banner, website = r.website)
    }
}
