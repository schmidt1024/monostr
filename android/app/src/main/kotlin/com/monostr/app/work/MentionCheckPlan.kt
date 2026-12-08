package com.monostr.app.work

import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.ui.common.PowFilter
import com.monostr.app.ui.common.WordMute
import com.monostr.app.ui.notifications.NotificationFilter
import com.monostr.nostr.repo.AboutNote
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind
import kotlinx.coroutines.flow.MutableStateFlow

/** Backlog 138: which stored replies, mentions and quotes the background check notifies; pure, no I/O. */
object MentionCheckPlan {
    const val MAX_AGE_S = 86_400L
    const val NOTIFIED_CAP = 500

    /** Clock skew allowed for a note dated ahead of now. */
    private const val SKEW_S = 900L

    private val KINDS = setOf(NotificationKind.REPLY, NotificationKind.MENTION, NotificationKind.QUOTE)

    /** What this session knows for sure; null means «not known yet». */
    data class Known(
        val follows: Set<String>?,
        val muteLoaded: Boolean,
        val muted: Set<String>,
        val mutedThreads: Set<String>,
        val mutedWords: List<String>,
        val powBits: Int,
    )

    sealed interface Outcome {
        /** Nothing is posted and nothing is stored: the next run decides. */
        data object NotReady : Outcome

        /** [fresh] newest first; [floor] and [notified] are what to store. */
        data class Selected(val fresh: List<NotificationItem>, val floor: Long, val notified: List<String>) : Outcome
    }

    fun select(
        mode: MentionNotifyMode, items: List<NotificationItem>, about: Map<String, AboutNote>,
        known: Known, me: String, floor: Long, readAt: Long, notified: List<String>, now: Long,
    ): Outcome {
        if (mode == MentionNotifyMode.OFF) return Outcome.Selected(emptyList(), now, notified)
        if (floor == 0L) return Outcome.Selected(emptyList(), now, notified)
        // the proof of work filter and the muted words exempt follows, so every mode needs both lists
        val follows = known.follows
        if (follows == null || !known.muteLoaded) return Outcome.NotReady

        val after = maxOf(floor, readAt)
        val seen = notified.toHashSet()
        val candidates = items.filter {
            it.kind in KINDS && it.from != me && it.createdAt > after && it.createdAt > now - MAX_AGE_S &&
                it.createdAt <= now + SKEW_S && it.id !in seen && !(known.mutedThreads.isNotEmpty() && needsParent(it, about))
        }
        val pow = if (known.powBits <= 0) PowFilter.OFF else PowFilter(known.powBits, follows + me)
        val words = WordMute(MutableStateFlow(known.mutedWords), MutableStateFlow<Set<String>?>(follows), me)
        var kept = NotificationFilter.visible(candidates, known.muted, pow, known.mutedThreads, about, words)
        if (mode == MentionNotifyMode.FOLLOWS) kept = kept.filter { it.from in follows }
        val fresh = kept.sortedByDescending { it.createdAt }
        return Outcome.Selected(fresh, floor, (notified + fresh.map { it.id }).takeLast(NOTIFIED_CAP))
    }

    /**
     * Whether a muted conversation can only be judged through the parent note, which the database does not hold (the bell asks the
     * relays for it, the check never does): a comment or a quote of an unstored note. Such an item is held back, neither selected
     * nor marked; a later run decides once the parent is stored, the age bound ends it. A reply with a NIP-10 root of its own is
     * judged by that root.
     */
    private fun needsParent(item: NotificationItem, about: Map<String, AboutNote>): Boolean {
        val parent = item.aboutId ?: return false
        if (about[parent] is AboutNote.Found) return false
        return !(item.kind == NotificationKind.REPLY && item.rootId != null && item.rootId != parent)
    }
}
