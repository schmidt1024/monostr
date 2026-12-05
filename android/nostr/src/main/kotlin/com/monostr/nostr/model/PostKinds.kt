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

    /** Picture and video posts: they map like a kind 1 and carry their media in `imeta` tags. */
    val MEDIA = setOf(PICTURE, VIDEO, SHORT_VIDEO)
    /** A post the app shows by its own event, as a note card: notes, polls and picture and video posts. */
    val POSTS = setOf(1, Kinds.POLL) + MEDIA
    /** Kinds whose answers are NIP-22 comments by event id: polls and media posts. */
    val COMMENTED = MEDIA + Kinds.POLL
    /** What a generic repost may point at and still be drawn. */
    val REPOSTABLE = setOf(1, Kinds.POLL, Article.KIND) + MEDIA
    /** A media post's `title` is cut to this many code points: a stranger's tag must not fill the card. */
    const val TITLE_MAX = 200
}
