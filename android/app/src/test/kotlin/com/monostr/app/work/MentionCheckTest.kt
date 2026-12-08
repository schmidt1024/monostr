package com.monostr.app.work

import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.data.MentionSettingsStore
import com.monostr.app.ui.FakeFollows
import com.monostr.app.ui.FakeMute
import com.monostr.app.ui.FakeNotifications
import com.monostr.app.ui.FakeProfiles
import com.monostr.app.ui.common.UiText
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.FollowState
import com.monostr.nostr.repo.MuteRepository
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind
import com.monostr.nostr.repo.AboutNote
import com.monostr.nostr.repo.NotificationsRepository
import com.monostr.nostr.repo.ProfileRepository
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class MentionCheckTest {
    private val now = 1_800_000_000L
    private val floor = now - 3600
    private val me = "e".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private class FakeMentionSettings(mode: MentionNotifyMode, floor: Long, showSender: Boolean = false, showText: Boolean = false) : MentionSettingsStore {
        override val mode = MutableStateFlow(mode)
        override val showSender = MutableStateFlow(showSender)
        override val showText = MutableStateFlow(showText)
        var floorValue = floor
        var notified: List<String> = emptyList()
        var writes = 0
        override suspend fun setMode(mode: MentionNotifyMode) { this.mode.value = mode }
        override suspend fun setShowSender(on: Boolean) { showSender.value = on }
        override suspend fun setShowText(on: Boolean) { showText.value = on }
        override suspend fun floor() = floorValue
        override suspend fun setFloor(at: Long) { writes++; floorValue = at }
        override suspend fun notifiedIds() = notified
        override suspend fun setMarks(floor: Long, notifiedIds: List<String>) { writes++; floorValue = floor; notified = notifiedIds }
    }

    /** Counts the database reads of the note items; [onRefresh] runs inside each refresh. */
    private class CountingNotifications(val fake: FakeNotifications, val onRefresh: () -> Unit = {}) : NotificationsRepository by fake {
        var noteItemsCalls = 0
        var noteItemsSince = -1L
        override suspend fun noteItems(limit: Int, since: Long): List<NotificationItem> { noteItemsCalls++; noteItemsSince = since; return fake.noteItems(limit, since) }
        override suspend fun refresh(since: Long?, limit: Int) { onRefresh(); fake.refresh(since, limit) }
    }

    private fun reply(id: Char, from: String = a, at: Long = now - 100, text: String = "hello", sensitive: Boolean = false) =
        NotificationItem(id.toString().repeat(64), NotificationKind.REPLY, from, at, id.toString().repeat(64), null, text, null, sensitive = sensitive)

    private inner class Rig(
        mode: MentionNotifyMode = MentionNotifyMode.FOLLOWS,
        floor: Long = this.floor,
        items: List<NotificationItem> = listOf(reply('1')),
        showSender: Boolean = false,
        showText: Boolean = false,
    ) {
        val settings = FakeMentionSettings(mode, floor, showSender, showText)
        var ended = false
        var endOnRefresh = false
        val notifications = CountingNotifications(FakeNotifications(items)) { if (endOnRefresh) ended = true }
        var mute: MuteRepository = FakeMute()
        val follows = FakeFollows(mapOf(a to FollowState.Following))
        val profiles = FakeProfiles(mapOf(a to Profile.empty(a).copy(name = "alice")))
        /** What the run asks; [profiles] unless a test wraps it. */
        var profileRepo: ProfileRepository = profiles
        val posted = ArrayList<MentionNotification>()
        var canPost = true
        /** Every note the preview step was asked to read. */
        val parsed = ArrayList<String>()
        var parse: (NotificationItem) -> String = ::previewSource

        suspend fun run(refreshed: Boolean = true) = runMentionCheck(
            me = me, notifications = notifications, mute = mute, follows = follows, profiles = profileRepo, settings = settings,
            readAt = { 0L }, powBits = { 0 }, refreshed = refreshed, gone = { ended }, noteLabel = "note", now = { now },
            canPost = { canPost }, parse = { parsed += it.id; parse(it) }, post = { posted += it },
        )
    }

    @Test
    fun offReadsNothingAndMovesTheFloor() = runTest {
        val rig = Rig(mode = MentionNotifyMode.OFF)
        val mute = FakeMute().also { rig.mute = it }
        val out = rig.run(refreshed = false)
        assertTrue(out.ok)
        assertEquals(0, rig.notifications.noteItemsCalls)
        assertTrue(rig.notifications.fake.refreshCalls.isEmpty())
        assertTrue(mute.loadCalls.isEmpty())
        assertEquals(now, rig.settings.floorValue)
        assertTrue(rig.posted.isEmpty())
    }

    @Test
    fun aRunThatDidNotRefreshRefreshesOnce() = runTest {
        val rig = Rig()
        rig.run(refreshed = false)
        assertEquals(listOf<Long?>(floor - 1), rig.notifications.fake.refreshCalls)
    }

    @Test
    fun aRunAfterTheTipRefreshDoesNotRefreshAgain() = runTest {
        val rig = Rig()
        rig.run(refreshed = true)
        assertTrue(rig.notifications.fake.refreshCalls.isEmpty())
    }

    @Test
    fun theFirstRunDoesNotRefreshAndOnlySetsTheFloor() = runTest {
        val rig = Rig(floor = 0L)
        val out = rig.run(refreshed = false)
        assertTrue(out.ok)
        assertTrue(rig.notifications.fake.refreshCalls.isEmpty())
        assertTrue(rig.posted.isEmpty())
        assertEquals(now, rig.settings.floorValue)
    }

    @Test
    fun anOldFloorRefreshesNoFurtherBackThanADay() = runTest {
        val rig = Rig(floor = now - 10 * 86_400)
        rig.run(refreshed = false)
        assertEquals(listOf<Long?>(now - MentionCheckPlan.MAX_AGE_S - 1), rig.notifications.fake.refreshCalls)
    }

    @Test
    fun aFailedMuteLoadPostsNothingAndStoresNothing() = runTest {
        // a stranger's note with a word the user muted: the load fails, so the run has only the empty set at hand, by which the
        // note would pass. It must post nothing and store nothing; the list, once loaded, mutes «spam» and hides the note for good.
        val rig = Rig(mode = MentionNotifyMode.EVERYONE, items = listOf(reply('1', from = b, text = "buy spam now")))
        val mute = FakeMute().apply {
            loadGate = CompletableDeferred<Unit>().apply { completeExceptionally(IOException("relay")) }
            mutedWords.value = emptyList()
        }
        rig.mute = mute
        val out = rig.run()
        assertTrue(out.ok)
        assertTrue(rig.posted.isEmpty())
        assertEquals(0, rig.settings.writes)
        assertEquals(floor, rig.settings.floorValue)
        // the later state: the list loads and holds the muted word; the next run hides the note (it was never on the lock screen)
        mute.loadGate = null
        mute.mutedWords.value = listOf("spam")
        val later = rig.run()
        assertTrue(later.ok)
        assertEquals(0, later.selected)
        assertTrue(rig.posted.isEmpty())
    }

    @Test
    fun aMuteLoadThatEndsUnloadedPostsNothingAndStoresNothing() = runTest {
        val rig = Rig(mode = MentionNotifyMode.EVERYONE, items = listOf(reply('1', from = b)))
        // the real list does not throw when its silent load reaches no relay: it stays unloaded
        val fake = FakeMute()
        rig.mute = object : MuteRepository by fake { override suspend fun ensureLoaded(interactive: Boolean) {} }
        val out = rig.run()
        assertTrue(out.ok)
        assertTrue(rig.posted.isEmpty())
        assertEquals(0, rig.settings.writes)
    }

    @Test
    fun noStoredFollowListPostsNothingAndStoresNothing() = runTest {
        for (mode in listOf(MentionNotifyMode.FOLLOWS, MentionNotifyMode.EVERYONE)) {
            val rig = Rig(mode = mode)
            rig.follows.known = false
            val out = rig.run()
            assertTrue(out.ok)
            assertTrue(rig.posted.isEmpty())
            assertEquals(0, rig.settings.writes)
        }
    }

    @Test
    fun aFollowedReplyIsPostedAndRemembered() = runTest {
        val rig = Rig()
        val out = rig.run()
        assertTrue(out.ok)
        assertEquals(1, out.selected)
        assertEquals(1, out.posted)
        assertEquals(listOf("1".repeat(64)), rig.posted.map { it.noteId })
        assertEquals(listOf("1".repeat(64)), rig.settings.notified)
        assertEquals(listOf(false), (rig.mute as FakeMute).loadCalls)
    }

    @Test
    fun theSecondRunPostsNothingNew() = runTest {
        val rig = Rig()
        rig.run()
        rig.posted.clear()
        val out = rig.run()
        assertTrue(out.ok)
        assertTrue(rig.posted.isEmpty())
        assertEquals(listOf("1".repeat(64)), rig.settings.notified)
    }

    @Test
    fun withoutShowSenderNoProfileIsAsked() = runTest {
        val rig = Rig(showSender = false, showText = true, items = listOf(reply('1', text = "hi nostr:npub1sg6plzptd64u62a878hep2kev88swjh3tw00gjsfl8f237lmu63q0uf63m")))
        rig.run()
        assertEquals(1, rig.posted.size)
        assertTrue(rig.profiles.fetchedCalls.isEmpty())
        assertTrue(rig.profiles.getAllCalls.isEmpty())
        assertTrue(rig.profiles.prefetched.isEmpty())
    }

    @Test
    fun withShowSenderTheNameIsShown() = runTest {
        val rig = Rig(showSender = true)
        rig.run()
        assertEquals(listOf(a), rig.profiles.fetchedCalls)
        val title = rig.posted.single().title as UiText.Res
        assertEquals(listOf<Any>("alice"), title.args.toList())
    }

    @Test
    fun aPreviewIsOneTrimmedLineOfAtMost140Characters() = runTest {
        val long = "  first line\n\nsecond " + "x".repeat(300) + "  "
        val rig = Rig(showText = true, items = listOf(reply('1', text = long), reply('2', at = now - 200, text = "  \n "), reply('3', at = now - 300, text = "secret", sensitive = true)))
        rig.run()
        val texts = rig.posted.associate { it.noteId!!.first() to it.text }
        val first = (texts['1'] as UiText.Plain).text
        assertTrue(first.startsWith("first line second x"), first)
        assertTrue(first.length <= 140, "${first.length}")
        assertTrue(texts['2'] !is UiText.Plain, "a blank preview shows no text")
        assertTrue(texts['3'] !is UiText.Plain, "a sensitive note never shows its text")
    }

    @Test
    fun withoutShowTextNoTextIsShown() = runTest {
        val rig = Rig(showText = false)
        rig.run()
        assertTrue(rig.posted.single().text !is UiText.Plain)
    }

    @Test
    fun aSessionThatEndedMeanwhilePostsNothing() = runTest {
        val rig = Rig()
        rig.endOnRefresh = true
        val out = rig.run(refreshed = false)
        assertTrue(out.ok)
        assertTrue(rig.posted.isEmpty())
        assertEquals(0, rig.settings.writes)
    }

    @Test
    fun offInASessionThatEndedStoresNothing() = runTest {
        val rig = Rig(mode = MentionNotifyMode.OFF)
        rig.ended = true
        val out = rig.run()
        assertTrue(out.ok)
        assertEquals(0, rig.settings.writes)
    }

    @Test
    fun aFailedStoreAsksForARetry() = runTest {
        val rig = Rig()
        val failing = object : MentionSettingsStore by rig.settings {
            override suspend fun setMarks(floor: Long, notifiedIds: List<String>) = throw IOException("disk")
        }
        val out = runMentionCheck(
            me = me, notifications = rig.notifications, mute = rig.mute, follows = rig.follows, profiles = rig.profiles, settings = failing,
            readAt = { 0L }, powBits = { 0 }, refreshed = true, gone = { false }, noteLabel = "note", now = { now }, post = { rig.posted += it },
        )
        assertTrue(!out.ok)
    }

    @Test
    fun aPreviewThatThrowsFallsBackToTheTapHint() = runTest {
        val rig = Rig(showText = true, items = listOf(reply('1', text = "breaks the parser"), reply('2', at = now - 200, text = "fine")))
        rig.parse = { if (it.id.first() == '1') throw IllegalStateException("parser") else previewSource(it) }
        val out = rig.run()
        assertTrue(out.ok)
        val texts = rig.posted.associate { it.noteId!!.first() to it.text }
        assertEquals(setOf('1', '2'), texts.keys)
        assertTrue(texts['1'] !is UiText.Plain, "the broken note shows the tap hint")
        assertEquals(UiText.Plain("fine"), texts['2'])
        assertEquals(setOf("1".repeat(64), "2".repeat(64)), rig.settings.notified.toSet())
    }

    @Test
    fun withoutThePermissionNoProfileIsAskedAndTheIdsStillCount() = runTest {
        val rig = Rig(showSender = true, showText = true, items = listOf(reply('1', text = "hi nostr:npub1sg6plzptd64u62a878hep2kev88swjh3tw00gjsfl8f237lmu63q0uf63m")))
        rig.canPost = false
        val out = rig.run()
        assertTrue(out.ok)
        assertTrue(rig.posted.isEmpty())
        assertTrue(rig.profiles.fetchedCalls.isEmpty())
        assertTrue(rig.parsed.isEmpty(), "no preview is built")
        assertEquals(listOf("1".repeat(64)), rig.settings.notified)
    }

    @Test
    fun aRunWithNothingNewWritesNothing() = runTest {
        val rig = Rig()
        rig.run()
        assertEquals(1, rig.settings.writes)
        val out = rig.run()
        assertTrue(out.ok)
        assertEquals(1, rig.settings.writes)
        // and a run that finds nothing at all
        val empty = Rig(items = emptyList())
        assertTrue(empty.run().ok)
        assertEquals(0, empty.settings.writes)
    }

    @Test
    fun theDatabaseIsReadOnlyFromTheFloorOrADayAgo() = runTest {
        // a recent floor bounds the read
        val recent = Rig(floor = now - 500)
        recent.run()
        assertEquals(now - 500, recent.notifications.noteItemsSince)
        // an old floor: a day ago bounds it
        val old = Rig(floor = now - 10 * 86_400)
        old.run()
        assertEquals(now - 86_400, old.notifications.noteItemsSince)
        // a reply right after the floor is still found and posted
        val edge = Rig(floor = now - 101, items = listOf(reply('1', at = now - 100)))
        edge.run()
        assertEquals(1, edge.posted.size)
    }

    @Test
    fun noParentIsLookedUpForANoteAlreadyNotified() = runTest {
        val parent = "9".repeat(64)
        val rig = Rig(items = listOf(reply('1').copy(aboutId = parent)))
        val asked = ArrayList<Set<String>>()
        val counting = rig.notifications
        val watched = object : NotificationsRepository by counting {
            override suspend fun localNotes(ids: Set<String>): Map<String, AboutNote> { asked += ids; return counting.localNotes(ids) }
        }
        suspend fun run() = runMentionCheck(
            me = me, notifications = watched, mute = rig.mute, follows = rig.follows, profiles = rig.profiles, settings = rig.settings,
            readAt = { 0L }, powBits = { 0 }, refreshed = true, gone = { false }, noteLabel = "note", now = { now }, post = { rig.posted += it },
        )
        run()
        assertEquals(1, rig.posted.size)
        assertEquals(setOf(parent), asked.last())
        run()
        assertTrue(asked.last().isEmpty())
        assertEquals(1, rig.posted.size)
    }

    @Test
    fun aSessionThatEndsDuringTheNameLookupsPostsNothing() = runTest {
        val rig = Rig(showSender = true)
        rig.profileRepo = object : ProfileRepository by rig.profiles {
            override suspend fun fetched(pubkey: String, timeout: Duration): Profile {
                rig.ended = true
                return rig.profiles.fetched(pubkey, timeout)
            }
        }
        val out = rig.run()
        assertTrue(out.ok)
        assertEquals(listOf(a), rig.profiles.fetchedCalls)
        assertTrue(rig.posted.isEmpty())
        assertEquals(0, rig.settings.writes)
    }
}
