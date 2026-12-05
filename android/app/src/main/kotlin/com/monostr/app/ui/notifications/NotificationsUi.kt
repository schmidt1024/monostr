package com.monostr.app.ui.notifications

import com.monostr.app.ui.common.PowFilter
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.WordMute
import com.monostr.nostr.repo.AboutNote
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind

/** One row ready to draw: the actors' or sender's names and pictures, and the note it is about (null until looked up, or when there is none). */
data class NotificationRowUi(val row: NotificationRow, val names: Map<String, String>, val pictures: Map<String, String?>, val about: AboutNote?)

/** The note a row is about: the group's note, or the single event's [NotificationItem.aboutId]. */
val NotificationRow.aboutId: String?
    get() = when (this) { is NotificationRow.Group -> aboutId; is NotificationRow.Single -> item.aboutId }

/** Whose names and pictures a row shows: the group's actors, or the single event's sender. */
val NotificationRow.pubkeys: List<String>
    get() = when (this) { is NotificationRow.Group -> actors; is NotificationRow.Single -> listOfNotNull(item.from) }

/** What a tap on a notification opens. */
sealed interface NotificationTarget {
    data class Thread(val noteId: String) : NotificationTarget
    data class Profile(val pubkey: String) : NotificationTarget
    /** An anonymous tip to the profile: there is nothing to open. */
    data object None : NotificationTarget
}

/** The note when there is one, else the sender's profile, else nothing. */
val NotificationItem.target: NotificationTarget
    get() {
        val note = noteId
        val sender = from
        return when {
            note != null -> NotificationTarget.Thread(note)
            sender != null -> NotificationTarget.Profile(sender)
            else -> NotificationTarget.None
        }
    }

data class NotificationsUiState(
    val rows: List<NotificationRowUi> = emptyList(),
    /** The visible events behind [rows]; the badge counts these, not rows (spec 11-C §3). */
    val items: List<NotificationItem> = emptyList(),
    val loading: Boolean = true,
    /** A pull-to-refresh is waiting for the relays. */
    val refreshing: Boolean = false,
    /** A background or pulled refresh is asking the relays (spec perf 3.6: the empty state says so). */
    val syncing: Boolean = false,
    /** The session's first refresh is done and no parent note is still looked up (the "notifications complete" mark). */
    val complete: Boolean = false,
    val readAt: Long = 0,
    val message: UiText? = null,
) {
    val unread: Int get() = Unread.count(items, readAt)
}

/** Spec 9.3 and backlog 81: replies, mentions and reactions of muted accounts are gone from the list and the badge; money is not noise, their tips stay (also in a muted conversation). Replies, mentions and quotes below the proof of work minimum go too. */
object NotificationFilter {
    fun visible(
        items: List<NotificationItem>,
        muted: Set<String>,
        pow: PowFilter = PowFilter.OFF,
        threads: Set<String> = emptySet(),
        about: Map<String, AboutNote> = emptyMap(),
        words: WordMute = WordMute.OFF,
    ): List<NotificationItem> =
        if (muted.isEmpty() && !pow.on && threads.isEmpty() && words.words.value.isEmpty()) items else items.filter { i ->
            // a tip stays whatever its message says; a like's text is a sign (+ or an emoji), not a note, so only notes of others are judged
            i.kind == NotificationKind.TIP || (i.from !in muted && !(i.kind in NOTE_KINDS && pow.hides(i.from, i.powBits)) && (threads.isEmpty() || !inThread(i, threads, about)) && !(i.kind in NOTE_KINDS && words.hitText(i.id, i.from, i.text) != null))
        }

    /** Backlog 81: the event, the note it is about or that note's thread root is a muted conversation; no allocation. */
    private fun inThread(i: NotificationItem, threads: Set<String>, about: Map<String, AboutNote>): Boolean {
        val a = i.aboutId
        return (i.noteId?.let { it in threads } == true) || (i.rootId?.let { it in threads } == true) || (a != null && (a in threads || ((about[a] as? AboutNote.Found)?.note?.rootId?.let { it in threads } == true)))
    }

    /** What is a note of someone: proof of work and muted words judge these; a like or repost has no text or work of its own. */
    private val NOTE_KINDS = setOf(NotificationKind.REPLY, NotificationKind.MENTION, NotificationKind.QUOTE)
}

object Unread {
    fun count(items: List<NotificationItem>, readAt: Long, muted: Set<String> = emptySet(), threads: Set<String> = emptySet(), about: Map<String, AboutNote> = emptyMap()): Int =
        NotificationFilter.visible(items, muted, PowFilter.OFF, threads, about).count { it.createdAt > readAt }
}
