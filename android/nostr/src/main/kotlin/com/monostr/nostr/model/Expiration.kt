package com.monostr.nostr.model

import com.monostr.tips.Kinds

/** Backlog 136, NIP-40: a note's `expiration` tag, a unix time in seconds after which it should no longer be shown. */
object Expiration {
    const val TAG = "expiration"

    /** What the composer offers: an hour, a day, a week, 30 days (seconds). */
    val LIFETIMES: List<Long> = listOf(3600, 86_400, 604_800, 2_592_000)

    /**
     * Final review I2: the kinds whose expiration hides and deletes them: notes, reposts, reactions, comments, polls, picture and
     * video posts, highlights (backlog 137). Any other kind keeps its tag's own meaning (a tip intent's is its payment window) and is never judged here.
     */
    val KINDS: Set<Int> = setOf(1, 6, 7, PostKinds.GENERIC_REPOST, Kinds.COMMENT, Kinds.POLL) + PostKinds.MEDIA + PostKinds.HIGHLIGHT

    /**
     * The first `expiration` tag's value when it is a decimal whole number above 0 that fits a Long; null for no tag or anything
     * else. No regex: the digits are checked by hand (an Android-only regex failure once crashed a build the JVM tests passed).
     */
    fun of(tags: List<List<String>>): Long? {
        val raw = tags.firstOrNull { it.isNotEmpty() && it[0] == TAG }?.getOrNull(1) ?: return null
        if (raw.isEmpty() || !raw.all { it in '0'..'9' }) return null
        return raw.toLongOrNull()?.takeIf { it > 0 }
    }

    fun tag(now: Long, lifetime: Long): List<String> = listOf(TAG, (now + lifetime).toString())

    /** True from the second [expiresAt] itself; a note without one never expires. */
    fun isExpired(expiresAt: Long?, now: Long): Boolean = expiresAt != null && now >= expiresAt
}
