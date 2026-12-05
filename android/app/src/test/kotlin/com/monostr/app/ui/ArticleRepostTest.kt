package com.monostr.app.ui

import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.common.NoteDeletions
import com.monostr.app.ui.common.NoteVisibility
import com.monostr.app.ui.common.WordMute
import com.monostr.app.ui.feed.FeedController
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.feed.actionTarget
import com.monostr.app.ui.tips.TipDecorations
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Backlog 135: a kind 16 of an article has no original note here, only the article's address. Nothing may like, repost or
 * count the kind 16 itself, and it goes with the article's author when that author is muted; muted words do not judge it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArticleRepostTest {
    private val reposter = "b".repeat(64)
    private val writer = "c".repeat(64)
    private val articleRepost = Note("1".repeat(64), reposter, "", 1000, 16, null, null, null, emptyList(), addressRef = AddressRef(30023, writer, "post"))
    private val waitingRepost = Note("2".repeat(64), reposter, "", 1001, 16, null, null, null, emptyList(), repostedId = "9".repeat(64), repostedKind = 20)
    private val plain = note('a', createdAt = 900)
    private fun ui(n: Note) = NoteUi(n, Profile.empty(n.author), Profile.empty(n.author))
    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `a kind 16 without its original has no target for actions, a note and a kind 6 keep theirs`() {
        assertNull(ui(articleRepost).actionTarget)
        assertNull(ui(waitingRepost).actionTarget)
        assertEquals(plain, ui(plain).actionTarget)
        assertEquals(plain, ui(repostOf(plain, reposter, 1100)).actionTarget)
        val generic = Note("3".repeat(64), reposter, "", 1002, 16, null, null, plain, emptyList())
        assertEquals(plain, ui(generic).actionTarget)
    }

    @Test
    fun `no counts are asked for an article repost and a like or repost of it publishes nothing`() = runTest {
        val feed = FakeFeed().apply { current = listOf(articleRepost, plain) }
        val counts = FakeCounts()
        val publish = FakePublish()
        val profiles = FakeProfiles()
        val decorations = TipDecorations(FakeTips(), FakePendingTips(), profiles, FakePublish(), eager()) { 5_000 }
        val c = FeedController(feed, profiles, publish, decorations, BookmarkActions(FakeBookmarks(), eager()), counts, eager())
        c.start(); advanceUntilIdle()
        c.visible(listOf(articleRepost.id, plain.id))
        assertEquals(listOf(listOf(plain.id)), counts.requested)
        val shown = c.state.value.notes.first { it.note.id == articleRepost.id }
        c.like(shown); c.repost(shown); c.like(articleRepost); c.repost(articleRepost)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), publish.calls)
    }

    @Test
    fun `an article repost goes with the article's muted author, not with a muted word`() {
        val words = WordMute(MutableStateFlow(listOf("post")), MutableStateFlow(emptySet()), "e".repeat(64))
        val open = NoteVisibility(NoteDeletions(), MutableStateFlow(emptySet()), words = words)
        assertEquals(listOf(articleRepost.id), open.visible(listOf(ui(articleRepost))).map { it.note.id })
        assertTrue(open.wordHidden(listOf(ui(articleRepost))).isEmpty())
        val muted = NoteVisibility(NoteDeletions(), MutableStateFlow(setOf(writer)), words = words)
        assertTrue(muted.visible(listOf(ui(articleRepost))).isEmpty())
        assertEquals(listOf(articleRepost.id), muted.mutedOnly(listOf(ui(articleRepost))).map { it.note.id })
        // a kind 1 that only links the article is the linker's note: the article's author being muted does not hide it
        val linking = plain.copy(addressRef = AddressRef(30023, writer, "post"))
        assertEquals(listOf(linking.id), muted.visible(listOf(ui(linking))).map { it.note.id })
    }
}
