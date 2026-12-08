package com.monostr.nostr.model

import com.monostr.tips.Kinds

/** Backlog 135: the kinds of picture and video posts (NIP-68, NIP-71) and the sets the feed reads them by. */
object PostKinds {
    /** NIP-68 picture post. */
    const val PICTURE = 20
    /** NIP-71 video post (landscape). */
    const val VIDEO = 21
    /** NIP-71 short video post (portrait). */
    const val SHORT_VIDEO = 22
    /** NIP-18 generic repost: a repost of anything but a kind 1. */
    const val GENERIC_REPOST = 16
    /** NIP-84 highlight. */
    const val HIGHLIGHT = 9802

    /** Picture and video posts: they map like a kind 1 and carry their media in `imeta` tags. */
    val MEDIA = setOf(PICTURE, VIDEO, SHORT_VIDEO)
    /** A post the app shows by its own event, as a note card: notes, polls, picture and video posts and highlights (backlog 137). */
    val POSTS = setOf(1, Kinds.POLL, HIGHLIGHT) + MEDIA
    /** Kinds whose answers are NIP-22 comments by event id: polls, media posts and highlights. */
    val COMMENTED = MEDIA + Kinds.POLL + HIGHLIGHT
    /**
     * Backlog 139: the root kinds a comment may name by id and still be answered with a comment. A kind 1 note is among them
     * although it takes no comments itself ([COMMENTED]): replies bridged from the Fediverse arrive as comments under a note,
     * and they are answered the way they came.
     */
    val COMMENT_ROOTS = COMMENTED + 1
    /** What a generic repost may point at and still be drawn. */
    val REPOSTABLE = setOf(1, Kinds.POLL, Article.KIND, HIGHLIGHT) + MEDIA
    /** A media post's `title` is cut to this many code points: a stranger's tag must not fill the card. */
    const val TITLE_MAX = 200
}
