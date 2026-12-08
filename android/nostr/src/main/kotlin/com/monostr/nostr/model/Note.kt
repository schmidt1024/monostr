package com.monostr.nostr.model

import com.monostr.tips.Kinds
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A kind 1 note, comment, poll, picture or video post (backlog 135), highlight (backlog 137) or a repost (kind 6 or 16) as shown in feeds and threads. */
@Serializable
data class Note(
    val id: String,
    val author: String,
    val content: String,
    val createdAt: Long,
    val kind: Int,
    /** NIP-10 root of the thread this note belongs to, null for roots. */
    val rootId: String?,
    /** NIP-10 direct parent, null for roots. */
    val replyToId: String?,
    /** For a repost (kind 6 or 16): the reposted note (embedded or referenced); null for a kind 16 of an article, see [addressRef]. */
    val repostOf: Note?,
    val mentionedPubkeys: List<String>,
    /** Pictures/videos from the text and `imeta` tags (spec 3.1); at most [NoteMedia.MAX]. */
    val media: List<NoteMedia> = emptyList(),
    /** NIP-36 `content-warning` reason ("" for a bare tag), null without the tag. */
    val contentWarning: String? = null,
    /** `t` tags, lowercased. */
    val hashtags: List<String> = emptyList(),
    /** [content] without the media URLs, for display. */
    val displayContent: String = content,
    /** Spec 3: the note this one quotes (NIP-18 `q` tag, else the first `nostr:note`/`nevent` in the text); one card per note. */
    val quotedId: String? = null,
    /** Relay hints for [quotedId] from the `q` tags and the `nevent`; may be empty. */
    val quoteRelays: List<String> = emptyList(),
    /** [NoPreview]: the author put the link card away; the first link stays text. */
    val noPreview: Boolean = false,
    /** NIP-89: the name in the first `client` tag (trimmed, at most [CLIENT_MAX] characters), null without one. */
    val client: String? = null,
    /** Relay/author hint of the [rootId] `e` tag (spec 2026-10-23 §4.1), null without one. */
    val rootHint: RefHint? = null,
    /** Relay/author hint of the [replyToId] `e` tag, null without one. */
    val replyHint: RefHint? = null,
    /** Author pubkey of the quoted note from the `q` tag or `nevent`, null if unknown. */
    val quoteAuthor: String? = null,
    /**
     * Spec 2026-10-29 naddr: the addressable event (kind 30000-39999) this note points at, shown as a card; null when it quotes a
     * note or sits in a quote card. Backlog 135: for a kind 16, the reposted article.
     */
    val addressRef: AddressRef? = null,
    /** Spec 2026-10-29 article reader: a NIP-22 comment (kind 1111) written directly under a long-form article (root `A` tag `30023:…`, parent `a` the same); null for any other note. */
    val articleParent: AddressRef? = null,
    /** Spec 2026-11-01: the BOLT11 invoice shown as a card; null with a quote or an naddr (one card per note). */
    val invoice: LightningInvoice? = null,
    /**
     * Backlog 60: the id a repost (kind 6 or 16) names, also when [repostOf] could not be read (no valid embedded copy and the
     * original not stored): the card offers to open it instead of showing nothing. Null for anything but a repost.
     */
    val repostedId: String? = null,
    /** NIP-32 language label (ISO-639-1, lowercase) as a hint for language detection, null without one. */
    val language: String? = null,
    /** NIP-13 difficulty the note can claim, see [Nip13.effectiveBits]; 0 in snapshots written before it existed. */
    val powBits: Int = 0,
    /** NIP-88 poll of a kind 1068, null for anything else and for a 1068 without two usable options. */
    val poll: Poll? = null,
    /**
     * Polls task 4, backlog 135, 139: the poll, media post, highlight or note a NIP-22 comment (kind 1111) sits under, from
     * its root tags `E` and `K` in [PostKinds.COMMENT_ROOTS]; null for any other note. Stored under its old name so the feed
     * snapshot still reads it.
     */
    @SerialName("pollRootId")
    val commentRootId: String? = null,
    /** Backlog 135: a picture or video post's `title` tag, one line of at most [PostKinds.TITLE_MAX] code points; null for other kinds or a blank title. */
    val title: String? = null,
    /** Backlog 136, NIP-40: the unix second the note expires at, from its `expiration` tag; null without a usable one. */
    val expiresAt: Long? = null,
    /**
     * Backlog 135: the kind of a repost's original: its own once it is here, else (kind 16 only) the one the `k` tag names;
     * null without either or for anything but a repost.
     */
    val repostedKind: Int? = null,
    /** Backlog 135: the root kind `K` of a comment with a [commentRootId] (a poll, a media post or, backlog 139, a note, as the comment claims); null otherwise. */
    val commentRootKind: Int? = null,
    /** Backlog 135: the root author `P` (hex) of a comment with a [commentRootId]; null otherwise or for a malformed one. */
    val commentRootAuthor: String? = null,
    /** Backlog 137: the passage, comment and url source of a NIP-84 highlight (kind 9802); null for any other kind. */
    val highlight: Highlight? = null,
) {
    /**
     * Backlog 136 (final review I3): whether a note already held (a snapshot, an older page, a memo) has expired at [now]: its own
     * expiration or, for a repost, its original's. Only for the kinds [Expiration.KINDS] names, as the loading filter.
     */
    fun isExpired(now: Long): Boolean =
        (kind in Expiration.KINDS && Expiration.isExpired(expiresAt, now)) || repostOf?.isExpired(now) == true

    val isPoll: Boolean get() = poll != null
    val isHighlight: Boolean get() = highlight != null
    /** The text the card hands the translator: [Highlights.translationInput] for a highlight, else [displayContent]. */
    val translationText: String get() = highlight?.let(Highlights::translationInput) ?: displayContent
    /**
     * Backlog 137: the text a reply's preview or a muted conversation shows and «Copy text» takes, where no source check runs:
     * [Highlights.previewText] for a highlight (never the passage of a note's highlight); else [displayContent].
     */
    val previewText: String get() = highlight?.let(Highlights::previewText) ?: displayContent
    val isReply: Boolean get() = replyToId != null
    /** A repost of a note (kind 6) or, backlog 135, of anything else (kind 16, NIP-18). */
    val isRepost: Boolean get() = kind == 6 || kind == PostKinds.GENERIC_REPOST
    /**
     * Backlog 135: whether the card can draw this repost; a list leaves out one that cannot instead of showing an empty card.
     * No repost of a repost can (it has no original note). Any other kind 6 can. A kind 16 can with an article address, with
     * an original of a kind in [PostKinds.REPOSTABLE] or, while the original it names by id is not here yet, with such a kind
     * in its `k` tag (it says «not available» until the original comes); without an id there is nothing to wait for.
     */
    val drawableRepost: Boolean get() = when {
        !isRepost -> true
        repostedKind == 6 || repostedKind == PostKinds.GENERIC_REPOST -> false
        kind == 6 -> true
        else -> addressRef != null ||
            repostOf?.let { it.kind in PostKinds.REPOSTABLE } ?: (repostedId != null && repostedKind in PostKinds.REPOSTABLE)
    }
    /** Backlog 135: a kind 16 of an article: the card shows the article by [addressRef], there is no original note. */
    val isArticleRepost: Boolean get() = kind == PostKinds.GENERIC_REPOST && repostOf == null && addressRef != null
    /** Whose post a repost shows: the original's author, for an article repost the article's; null for anything else or a missing original. */
    val repostedPubkey: String? get() = repostOf?.author ?: if (isArticleRepost) addressRef?.pubkey else null
    /** Backlog 135: a picture or video post (NIP-68, NIP-71). */
    val isMediaPost: Boolean get() = kind in PostKinds.MEDIA
    /** Backlog 135: answers to it are NIP-22 comments by event id, not kind 1 replies. */
    val takesComments: Boolean get() = kind in PostKinds.COMMENTED
    /**
     * Whether Reply is offered. A comment (kind 1111) is answered with a comment of its root, which the composer builds for
     * an article it sits directly under and for a root it names by `E` of a kind in [PostKinds.COMMENT_ROOTS] (a poll, a
     * picture or video post, a highlight, and since backlog 139 a note); under anything else (an article it names only as
     * root) there is no answer yet. Any other note is answerable.
     */
    val answerable: Boolean get() = kind != Kinds.COMMENT || articleParent != null || commentRootId != null
    /** Spec 3.1: NIP-36 tag, or an adult hashtag ([NoteMedia.ADULT_TAGS], `#nsfw` among them) as `t` tag or in the text. */
    val isSensitive: Boolean get() = NoteMedia.isSensitive(contentWarning, hashtags, content) ||
        // a highlight's content is the passage: its author's own words are in the comment
        highlight?.comment?.let(NoteMedia.NSFW::containsMatchIn) == true

    companion object {
        const val CLIENT_MAX = 32
    }
}

/** Where to look for a referenced note: a relay (ws/wss, no trailing slash) and/or its author's hex pubkey. */
@Serializable
data class RefHint(val relay: String? = null, val author: String? = null)

/**
 * Pubkeys whose relays may hold the parent: the `e` tag's author hint, else the first three `p` tags
 * (hex only, lower-cased), spec 2026-10-23 §4.1.
 */
fun Note.parentCandidates(): List<String> =
    replyHint?.author?.let(::listOf)
        ?: mentionedPubkeys.map { it.lowercase() }.filter { PUBKEY_HEX.matches(it) }.take(3)

/**
 * Backlog 135, 139: the poll, picture or video post or note this comment names as its root by its own `E`, `K` and `P`
 * tags, for answering it while the post itself is not loaded. It carries only what a comment's root tags are built from (id, kind,
 * author) and is never shown. Null for anything but a comment that names all three.
 */
fun Note.namedCommentRoot(): Note? {
    val id = commentRootId ?: return null
    val rootKind = commentRootKind ?: return null
    val rootAuthor = commentRootAuthor ?: return null
    return Note(id, rootAuthor, "", 0, rootKind, null, null, null, emptyList())
}

private val PUBKEY_HEX = Regex("^[0-9a-f]{64}$") // regex

@Serializable
data class Profile(
    val pubkey: String,
    val name: String?,
    val displayName: String?,
    val picture: String?,
    val about: String?,
    val nip05: String?,
    /** kind 0 `banner` URL (spec 5), shown 16:9 above the avatar. */
    val banner: String? = null,
    /** kind 0 `website`, shown as a link under the bio. */
    val website: String? = null,
) {
    /** Display name, then name, then a shortened npub-like fallback. */
    val shownName: String get() = displayName?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() } ?: shortPubkey(pubkey)

    companion object {
        fun empty(pubkey: String) = Profile(pubkey, null, null, null, null, null)
        fun shortPubkey(pubkey: String): String = if (pubkey.length >= 16) pubkey.take(8) + "…" + pubkey.takeLast(4) else pubkey
    }
}

enum class RelayState { CONNECTING, CONNECTED, DISCONNECTED }

/**
 * A relay of the list as the settings show it. [everConnected]: it connected at least once in this session; [resting]: it
 * never did and failed its attempts, so the engine tries it only once every ten minutes (0.24.3).
 */
data class RelayInfo(val url: String, val state: RelayState, val everConnected: Boolean = false, val resting: Boolean = false)
