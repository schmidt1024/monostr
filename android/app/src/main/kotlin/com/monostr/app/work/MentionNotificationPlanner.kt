package com.monostr.app.work

import com.monostr.app.R
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.pluralText
import com.monostr.app.ui.common.uiText
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind

/** [noteId] null: the summary, which opens the Notifications tab. */
data class MentionNotification(val noteId: String?, val title: UiText, val text: UiText, val id: Int)

/** Pure part of the reply and mention background check: which notifications to post and with which texts. */
object MentionNotificationPlanner {
    const val MAX_SINGLE = 5
    val SUMMARY_ID = "mentions-more".hashCode()

    /**
     * The first [MAX_SINGLE] of [fresh] (newest first) become single notifications, the rest one summary with their count.
     * [names] maps a sender to the shown name, [previews] a note id to one line of text (absent: none).
     * A sensitive note never shows its text, whatever [showText] says.
     */
    fun plan(fresh: List<NotificationItem>, names: Map<String, String>, previews: Map<String, String>, showSender: Boolean, showText: Boolean): List<MentionNotification> {
        val singles = fresh.take(MAX_SINGLE).map { item ->
            val noteId = item.noteId
            val title = if (showSender) {
                val from = item.from.orEmpty()
                uiText(senderTitle(item.kind), names[from] ?: Profile.shortPubkey(from))
            } else {
                uiText(anonymousTitle(item.kind))
            }
            val preview = noteId?.let { previews[it] }.orEmpty()
            val text = if (showText && !item.sensitive && preview.isNotEmpty()) UiText.Plain(preview) else uiText(R.string.notif_dm_tap)
            MentionNotification(noteId, title, text, (noteId ?: item.id).hashCode())
        }
        val rest = fresh.size - singles.size
        val summary = if (rest > 0) listOf(MentionNotification(null, pluralText(R.plurals.notif_mention_more, rest, rest), uiText(R.string.notif_dm_tap), SUMMARY_ID)) else emptyList()
        return singles + summary
    }

    private fun senderTitle(kind: NotificationKind): Int = when (kind) {
        NotificationKind.MENTION -> R.string.notif_mention_mentioned
        NotificationKind.QUOTE -> R.string.notif_mention_quoted
        else -> R.string.notif_mention_replied
    }

    private fun anonymousTitle(kind: NotificationKind): Int = when (kind) {
        NotificationKind.MENTION -> R.string.notif_mention_new_mention
        NotificationKind.QUOTE -> R.string.notif_mention_new_quote
        else -> R.string.notif_mention_new_reply
    }
}
