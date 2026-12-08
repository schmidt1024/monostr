package com.monostr.app.work

import com.monostr.app.R
import com.monostr.app.ui.common.UiText
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MentionNotificationPlannerTest {
    private val alice = "a".repeat(64)

    private fun item(id: String, kind: NotificationKind = NotificationKind.REPLY, from: String = alice, sensitive: Boolean = false) =
        NotificationItem(id, kind, from, 100, id, null, "", null, sensitive = sensitive)

    private fun single(item: NotificationItem, names: Map<String, String> = emptyMap(), previews: Map<String, String> = emptyMap(), showSender: Boolean = false, showText: Boolean = false) =
        MentionNotificationPlanner.plan(listOf(item), names, previews, showSender, showText).single()

    @Test
    fun `titles per kind with and without the sender`() {
        val names = mapOf(alice to "Alice")
        assertEquals(UiText.Res(R.string.notif_mention_replied, listOf("Alice")), single(item("1", NotificationKind.REPLY), names, showSender = true).title)
        assertEquals(UiText.Res(R.string.notif_mention_mentioned, listOf("Alice")), single(item("1", NotificationKind.MENTION), names, showSender = true).title)
        assertEquals(UiText.Res(R.string.notif_mention_quoted, listOf("Alice")), single(item("1", NotificationKind.QUOTE), names, showSender = true).title)
        assertEquals(UiText.Res(R.string.notif_mention_new_reply), single(item("1", NotificationKind.REPLY), names).title)
        assertEquals(UiText.Res(R.string.notif_mention_new_mention), single(item("1", NotificationKind.MENTION), names).title)
        assertEquals(UiText.Res(R.string.notif_mention_new_quote), single(item("1", NotificationKind.QUOTE), names).title)
    }

    @Test
    fun `a missing name shows the short key`() {
        val n = single(item("1"), showSender = true)
        assertEquals(UiText.Res(R.string.notif_mention_replied, listOf(Profile.shortPubkey(alice))), n.title)
    }

    @Test
    fun `the text shows only with the switch on`() {
        val previews = mapOf("1" to "hello there")
        assertEquals(UiText.Plain("hello there"), single(item("1"), previews = previews, showText = true).text)
        assertEquals(UiText.Res(R.string.notif_dm_tap), single(item("1"), previews = previews, showText = false).text)
    }

    @Test
    fun `a sensitive note never shows its text`() {
        val n = single(item("1", sensitive = true), previews = mapOf("1" to "secret"), showText = true)
        assertEquals(UiText.Res(R.string.notif_dm_tap), n.text)
    }

    @Test
    fun `an empty preview falls back to the tap hint`() {
        assertEquals(UiText.Res(R.string.notif_dm_tap), single(item("1"), previews = mapOf("1" to ""), showText = true).text)
        assertEquals(UiText.Res(R.string.notif_dm_tap), single(item("1"), previews = emptyMap(), showText = true).text)
    }

    @Test
    fun `seven items give five singles and a summary of two`() {
        val items = (1..7).map { item("n$it") }
        val plan = MentionNotificationPlanner.plan(items, emptyMap(), emptyMap(), showSender = false, showText = false)
        assertEquals(6, plan.size)
        assertEquals((1..5).map { "n$it" }, plan.take(5).map { it.noteId })
        assertEquals((1..5).map { "n$it".hashCode() }, plan.take(5).map { it.id })
        val summary = plan.last()
        assertNull(summary.noteId)
        assertEquals(MentionNotificationPlanner.SUMMARY_ID, summary.id)
        assertEquals(UiText.Plural(R.plurals.notif_mention_more, 2, listOf(2)), summary.title)
        assertEquals(UiText.Res(R.string.notif_dm_tap), summary.text)
    }

    @Test
    fun sixItemsGiveFiveSinglesAndASummaryOfOne() {
        val plan = MentionNotificationPlanner.plan((1..6).map { item("n$it") }, emptyMap(), emptyMap(), showSender = false, showText = false)
        assertEquals(6, plan.size)
        assertEquals((1..5).map { "n$it" }, plan.take(5).map { it.noteId })
        // the singular form of the plural: «+ 1 more»
        assertEquals(UiText.Plural(R.plurals.notif_mention_more, 1, listOf(1)), plan.last().title)
    }

    @Test
    fun `five items give no summary`() {
        val plan = MentionNotificationPlanner.plan((1..5).map { item("n$it") }, emptyMap(), emptyMap(), showSender = false, showText = false)
        assertEquals(5, plan.size)
        assertEquals(5, plan.count { it.noteId != null })
    }
}
