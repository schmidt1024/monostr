package com.monostr.app.work

import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.work.MentionCheckPlan.Known
import com.monostr.app.work.MentionCheckPlan.Outcome
import com.monostr.nostr.model.Note
import com.monostr.nostr.repo.AboutNote
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MentionCheckPlanTest {
    private val now = 1_800_000_000L
    private val floor = now - 3600
    private val me = "e".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private fun item(
        id: String, kind: NotificationKind = NotificationKind.REPLY, from: String? = a, at: Long = now - 100,
        text: String = "", powBits: Int = 0, aboutId: String? = null, rootId: String? = null,
    ) = NotificationItem(id, kind, from, at, id, aboutId, text, null, powBits, rootId)

    private fun note(id: String, rootId: String?) = Note(id, b, "parent", now - 500, 1, rootId, rootId, null, emptyList())

    private fun known(
        follows: Set<String>? = setOf(a), muteLoaded: Boolean = true, muted: Set<String> = emptySet(),
        mutedThreads: Set<String> = emptySet(), mutedWords: List<String> = emptyList(), powBits: Int = 0,
    ) = Known(follows, muteLoaded, muted, mutedThreads, mutedWords, powBits)

    private fun select(
        mode: MentionNotifyMode = MentionNotifyMode.EVERYONE, items: List<NotificationItem>, known: Known = known(),
        floor: Long = this.floor, readAt: Long = 0, notified: List<String> = emptyList(), about: Map<String, AboutNote> = emptyMap(),
    ) = MentionCheckPlan.select(mode, items, about, known, me, floor, readAt, notified, now)

    private fun ids(o: Outcome) = (o as Outcome.Selected).fresh.map { it.id }

    @Test
    fun offSelectsNothingAndMovesTheFloor() {
        assertEquals(Outcome.Selected(emptyList(), now, listOf("x")), select(MentionNotifyMode.OFF, listOf(item("1")), notified = listOf("x")))
    }

    @Test
    fun theFirstRunSelectsNothingAndSetsTheFloor() {
        assertEquals(Outcome.Selected(emptyList(), now, emptyList()), select(items = listOf(item("1")), floor = 0L))
    }

    @Test
    fun notReadyWithoutTheFollowList() {
        for (m in listOf(MentionNotifyMode.FOLLOWS, MentionNotifyMode.EVERYONE)) {
            assertEquals(Outcome.NotReady, select(m, listOf(item("1")), known(follows = null)))
        }
    }

    @Test
    fun notReadyWithoutTheMuteList() {
        for (m in listOf(MentionNotifyMode.FOLLOWS, MentionNotifyMode.EVERYONE)) {
            assertEquals(Outcome.NotReady, select(m, listOf(item("1")), known(muteLoaded = false)))
        }
    }

    @Test
    fun followsOnlyKeepsFollowedSenders() {
        assertEquals(listOf("1"), ids(select(MentionNotifyMode.FOLLOWS, listOf(item("1", from = a), item("2", from = b)))))
    }

    @Test
    fun everyoneKeepsStrangers() {
        assertEquals(setOf("1", "2"), ids(select(MentionNotifyMode.EVERYONE, listOf(item("1", from = a), item("2", from = b)))).toSet())
    }

    @Test
    fun likesRepostsAndTipsAreNeverSelected() {
        val items = listOf(NotificationKind.REACTION, NotificationKind.REPOST, NotificationKind.TIP).map { item(it.name, it) }
        assertEquals(emptyList<String>(), ids(select(items = items)))
    }

    @Test
    fun ownNotesAreNeverSelected() {
        assertEquals(emptyList<String>(), ids(select(items = listOf(item("1", from = me)))))
    }

    @Test
    fun whatWasReadUnderTheBellIsNotSelected() {
        val items = listOf(item("old", at = now - 120), item("new", at = now - 30))
        assertEquals(listOf("new"), ids(select(items = items, readAt = now - 60)))
    }

    @Test
    fun aReplyWrittenBeforeTheLastRunButStoredLaterIsSelected() {
        // an earlier run selected "newer"; "late" was written after the floor but stored afterwards
        assertEquals(listOf("late"), ids(select(items = listOf(item("late", at = floor + 10)), notified = listOf("newer"))))
    }

    @Test
    fun olderThanADayIsNeverSelected() {
        val items = listOf(item("old", at = now - 86_401), item("ok", at = now - 86_399))
        assertEquals(listOf("ok"), ids(select(items = items, floor = now - 3 * 86_400)))
    }

    @Test
    fun aNotifiedIdIsNotSelectedAgain() {
        assertEquals(emptyList<String>(), ids(select(items = listOf(item("1")), notified = listOf("1"))))
    }

    @Test
    fun theNotifiedListIsCappedAt500OldestOut() {
        val old = (1..499).map { "old$it" }
        val items = listOf(item("n1", at = now - 30), item("n2", at = now - 20), item("n3", at = now - 10))
        val out = select(items = items, notified = old) as Outcome.Selected
        assertEquals(500, out.notified.size)
        // 502 entries cut to 500: the two oldest go
        assertEquals("old3", out.notified.first())
        assertEquals(false, "old1" in out.notified || "old2" in out.notified)
        assertEquals(listOf("n3", "n2", "n1"), out.fresh.map { it.id })
        assertEquals(out.fresh.map { it.id }.toSet(), out.notified.takeLast(3).toSet())
        assertEquals(floor, out.floor)
    }

    @Test
    fun aMutedAccountAMutedConversationAMutedWordAndLowWorkAreDropped() {
        val thread = "c".repeat(64)
        val mutedAccount = "d".repeat(64)
        val items = listOf(
            item("acct", from = mutedAccount, powBits = 30),
            item("thread", from = b, aboutId = thread, powBits = 30),
            item("word", from = b, text = "buy spam now", powBits = 30),
            item("pow", from = b, powBits = 5),
        )
        val k = known(muted = setOf(mutedAccount), mutedThreads = setOf(thread), mutedWords = listOf("spam"), powBits = 20)
        assertEquals(emptyList<String>(), ids(select(items = items, known = k)))
        // the same filters keep a plain note of a stranger, so each drop above is the filter's doing
        assertEquals(listOf("plain"), ids(select(items = listOf(item("plain", from = b, powBits = 30)), known = k)))
    }

    @Test
    fun aMutedWordDoesNotHideAFollowedSender() {
        val k = known(mutedWords = listOf("spam"))
        assertEquals(listOf("1"), ids(select(items = listOf(item("1", from = a, text = "buy spam now")), known = k)))
    }

    @Test
    fun datedInTheFutureBeyondTheSkewIsDropped() {
        val items = listOf(item("late", at = now + 901), item("ok", at = now + 900))
        assertEquals(listOf("ok"), ids(select(items = items)))
    }

    // a muted conversation cannot be judged without the parent note, so such an item waits for a later run

    private val thread = "c".repeat(64)
    private val parent = "f".repeat(64)

    @Test
    fun aCommentWithAnUnknownParentIsHeldBackWhileAConversationIsMuted() {
        // a NIP-22 comment: Nip10 sets rootId = aboutId = the parent, which the database does not hold
        val items = listOf(item("comment", from = b, aboutId = parent, rootId = parent))
        val out = select(items = items, known = known(mutedThreads = setOf(thread))) as Outcome.Selected
        assertEquals(emptyList<String>(), out.fresh.map { it.id })
        assertEquals(emptyList<String>(), out.notified)
    }

    @Test
    fun aQuoteOfAnUnknownNoteIsHeldBackWhileAConversationIsMuted() {
        val items = listOf(item("quote", NotificationKind.QUOTE, from = b, aboutId = parent))
        for (about in listOf<Map<String, AboutNote>>(emptyMap(), mapOf(parent to AboutNote.Missing))) {
            val out = select(items = items, known = known(mutedThreads = setOf(thread)), about = about) as Outcome.Selected
            assertEquals(emptyList<String>(), out.fresh.map { it.id })
            assertEquals(emptyList<String>(), out.notified)
        }
    }

    @Test
    fun aReplyWithItsOwnRootIsJudgedWithoutItsParent() {
        val other = "9".repeat(64)
        val reply = item("reply", from = b, aboutId = parent, rootId = other)
        assertEquals(listOf("reply"), ids(select(items = listOf(reply), known = known(mutedThreads = setOf(thread)))))
        val dropped = select(items = listOf(reply), known = known(mutedThreads = setOf(other))) as Outcome.Selected
        assertEquals(emptyList<String>(), dropped.fresh.map { it.id })
        assertEquals(emptyList<String>(), dropped.notified)
    }

    @Test
    fun withNoMutedConversationAnUnknownParentChangesNothing() {
        val items = listOf(
            item("comment", from = b, aboutId = parent, rootId = parent),
            item("quote", NotificationKind.QUOTE, from = b, at = now - 200, aboutId = parent),
        )
        val out = select(items = items) as Outcome.Selected
        assertEquals(listOf("comment", "quote"), out.fresh.map { it.id })
        assertEquals(listOf("comment", "quote"), out.notified)
    }

    @Test
    fun aKnownParentInAMutedConversationIsDropped() {
        val items = listOf(item("comment", from = b, aboutId = parent, rootId = parent))
        val inThread = mapOf(parent to AboutNote.Found(note(parent, rootId = thread)))
        assertEquals(emptyList<String>(), ids(select(items = items, known = known(mutedThreads = setOf(thread)), about = inThread)))
        // the same comment under a parent outside the muted conversation is notified: the drop above is the filter's doing
        val elsewhere = mapOf(parent to AboutNote.Found(note(parent, rootId = "9".repeat(64))))
        assertEquals(listOf("comment"), ids(select(items = items, known = known(mutedThreads = setOf(thread)), about = elsewhere)))
    }

    @Test
    fun aFollowedSenderWithLowWorkIsKept() {
        assertEquals(listOf("1"), ids(select(items = listOf(item("1", from = a, powBits = 5)), known = known(powBits = 20))))
    }

    @Test
    fun offOrAFirstRunWithoutTheFollowListIsSelectedNotNotReady() {
        assertEquals(Outcome.Selected(emptyList(), now, emptyList()), select(MentionNotifyMode.OFF, listOf(item("1")), known(follows = null)))
        assertEquals(Outcome.Selected(emptyList(), now, emptyList()), select(MentionNotifyMode.FOLLOWS, listOf(item("1")), known(follows = null), floor = 0L))
    }
}
