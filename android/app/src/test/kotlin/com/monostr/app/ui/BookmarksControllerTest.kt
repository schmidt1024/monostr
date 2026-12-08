package com.monostr.app.ui

import kotlinx.coroutines.flow.update
import com.monostr.app.data.PendingTip
import com.monostr.app.R
import com.monostr.app.ui.bookmarks.BookmarksController
import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.common.NoteDeletions
import com.monostr.app.ui.common.NoteVisibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.tips.TipDecorations
import com.monostr.nostr.model.Profile
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.MemoryOwnReactions
import com.monostr.nostr.repo.BookmarkOutcome
import com.monostr.nostr.repo.ListOutcome
import com.monostr.nostr.repo.MuteRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import com.monostr.nostr.PerfTrace
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarksControllerTest {
    private val alice = "a".repeat(64)
    private val profiles = FakeProfiles(mapOf(alice to Profile(alice, "alice", "Alice", null, null, null)))
    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    /** What the database answers for an article address; a missing key answers Missing. */
    private val articleAnswers = HashMap<AddressRef, AddressResult>()
    /** Every address the controller read an article text for, in order. */
    private val articleCalls = ArrayList<AddressRef>()
    /** When set, every article read throws it (a database error). */
    private var articleFailure: Exception? = null
    /** The own-reactions store that records every check (one REQ to the relays each in the app). */
    class CheckedOwnReactions : MemoryOwnReactions() {
        val checked = ArrayList<List<String>>()
        override fun check(noteIds: Collection<String>) { checked += noteIds.toList() }
    }
    /** When set, an article read suspends here first (a slow database). */
    private var articleGate: CompletableDeferred<Unit>? = null

    private fun TestScope.controller(repo: FakeBookmarks, counts: FakeCounts = FakeCounts(), muted: StateFlow<Set<String>> = MutableStateFlow(emptySet()), mute: MuteRepository? = null, pending: FakePendingTips = FakePendingTips(), profiles: FakeProfiles = this@BookmarksControllerTest.profiles, publish: FakePublish = FakePublish(), own: CheckedOwnReactions = CheckedOwnReactions()): BookmarksController {
        val scope = eager()
        val deletions = NoteDeletions()
        return BookmarksController(
            repo, BookmarkActions(repo, scope), profiles, publish, TipDecorations(FakeTips(), pending, profiles, publish, scope) { 5_000 }, counts, scope,
            deletions = deletions, visibility = NoteVisibility(deletions, muted), mute = mute, own = own,
            articleText = { ref -> articleCalls += ref; articleGate?.await(); articleFailure?.let { throw it }; articleAnswers[ref] ?: AddressResult.Missing },
        )
    }

    private val bob = "b".repeat(64)
    private val carol = "c".repeat(64)
    private val dave = "d".repeat(64)
    /** Everyone known, carol and dave with a NIP-05. */
    private fun everyone() = FakeProfiles(mapOf(
        alice to Profile(alice, "alice", "Alice", null, null, null),
        bob to Profile(bob, "bob", "Bob", null, null, null),
        carol to Profile(carol, "carol", "Carol", null, null, "carol@example.com"),
        dave to Profile(dave, "dave", "Dave", null, null, "dave@example.com"),
    ))
    private fun shown(c: BookmarksController) = c.state.value.shown.map { it.id }
    private fun article(ref: AddressRef, title: String, summary: String) = AddressResult.Found(
        AddressableEvent("e".repeat(64), ref.kind, ref.pubkey, ref.identifier, 1000, listOf(listOf("title", title), listOf("summary", summary), listOf("t", "hidden")), "body text"),
    )

    @Test
    fun aQueryFiltersByTextAndAuthor() = runTest {
        val n1 = note('1', alice, content = "Monero is private"); val n2 = note('2', bob, content = "Nostr relays"); val n3 = note('3', carol, content = "private relays")
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id, n3.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2, n3.id to n3) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        c.onQueryChange("private"); advanceUntilIdle()
        assertEquals(listOf(n1.id, n3.id), shown(c))
        c.onQueryChange("private carol"); advanceUntilIdle()
        assertEquals(listOf(n3.id), shown(c))
        c.onQueryChange("ALICE"); advanceUntilIdle()
        assertEquals(listOf(n1.id), shown(c))
        c.onQueryChange("example.com"); advanceUntilIdle()
        assertEquals(listOf(n3.id), shown(c), "the NIP-05 is searched")
        c.onQueryChange(""); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id, n3.id), shown(c))
        assertEquals(c.state.value.entries, c.state.value.shown)
    }

    @Test
    fun aBlankQueryShowsEverything() = runTest {
        val n1 = note('1', alice); val unknown = "9".repeat(64)
        val repo = FakeBookmarks(initial = listOf(n1.id, unknown)).apply { notes = mapOf(n1.id to n1) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("   "); advanceUntilIdle()
        assertEquals("   ", c.state.value.query)
        assertEquals(2, c.state.value.shown.size)
        assertEquals(c.state.value.entries, c.state.value.shown)
    }

    @Test
    fun aRepostIsFoundByTheRepostedTextAndBothAuthors() = runTest {
        val original = note('1', carol, content = "Cold wallets")
        val repost = repostOf(original, by = bob, createdAt = 2000)
        val other = note('2', alice, content = "Hello")
        val repo = FakeBookmarks(initial = listOf(repost.id, other.id)).apply { notes = mapOf(repost.id to repost, other.id to other) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        for (q in listOf("wallets", "carol", "bob", "COLD bob carol")) {
            c.onQueryChange(q); advanceUntilIdle()
            assertEquals(listOf(repost.id), shown(c), q)
        }
        c.onQueryChange("hello"); advanceUntilIdle()
        assertEquals(listOf(other.id), shown(c))
    }

    @Test
    fun anUnloadedBookmarkIsHiddenOnlyWhileSearching() = runTest {
        val unknown = "9".repeat(64)
        val repo = FakeBookmarks(initial = listOf(unknown))
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        assertEquals(listOf(unknown), shown(c))
        c.onQueryChange("a"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c))
        assertEquals(listOf(unknown), c.state.value.entries.map { it.id })
    }

    @Test
    fun aHiddenNoteIsNotFoundByItsText() = runTest {
        val n1 = note('1', alice, content = "Monero is private")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1) }
        val c = controller(repo, muted = MutableStateFlow(setOf(alice)))
        c.start(); advanceUntilIdle()
        assertNull(c.state.value.entries.single().note)
        c.onQueryChange("private"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c), "a muted author's text never shows through the search")
    }

    @Test
    fun anArticleIsFoundByTitleSummaryAndAuthor() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        articleAnswers[ref] = article(ref, "Cold storage", "Keys offline")
        val n1 = note('1', alice, content = "Hello")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1); articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        assertEquals(listOf(n1.id, ref.coordinate), shown(c))
        for (q in listOf("cold", "offline", "dave", "Dave@Example")) {
            c.onQueryChange(q); advanceUntilIdle()
            assertEquals(listOf(ref.coordinate), shown(c), q)
        }
        c.onQueryChange("hidden body"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c), "tags other than title and summary and the text are not searched")
    }

    @Test
    fun anArticleStoredLaterIsFoundAfterTypingAgain() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        val repo = FakeBookmarks().apply { articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        assertEquals("", c.state.value.entries.single().search)
        val before = articleCalls.size
        articleAnswers[ref] = article(ref, "Cold storage", "Keys offline")
        c.onQueryChange("cold"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        c.onQueryChange("cold s"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref), articleCalls.drop(before), "one read, for that row")
        c.onQueryChange("dave"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c), "the author found locally at the rebuild is searched too")
    }

    @Test
    fun aRefreshNeverBringsBackARemovedRowAndRunsOnce() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        val n1 = note('1', alice, content = "cold coffee")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1); articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        val before = articleCalls.size
        articleAnswers[ref] = article(ref, "Cold storage", "Keys offline")
        articleGate = CompletableDeferred()
        c.onQueryChange("cold"); advanceUntilIdle(); advanceUntilIdle()
        c.onQueryChange(""); c.onQueryChange("c"); c.onQueryChange("co"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref), articleCalls.drop(before), "a second empty-to-text change while the first read runs reads nothing")
        c.removeArticle(ref.coordinate); advanceUntilIdle()
        assertEquals(listOf(n1.id), c.state.value.entries.map { it.id })
        articleGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(n1.id), c.state.value.entries.map { it.id }, "the late answer does not bring the row back")
        assertEquals(listOf(n1.id), shown(c))
    }

    private fun liveStream(ref: AddressRef, title: String, host: String) = AddressResult.Found(
        AddressableEvent("e".repeat(64), ref.kind, ref.pubkey, ref.identifier, 1000, listOf(listOf("title", title), listOf("p", host, "", "host")), ""),
    )

    @Test
    fun aMutedAuthorsArticleIsNotFound() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        articleAnswers[ref] = article(ref, "Cold storage", "Keys offline")
        val repo = FakeBookmarks().apply { articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val muted = MutableStateFlow(emptySet<String>())
        val c = controller(repo, muted = muted, profiles = everyone())
        c.start(); advanceUntilIdle()
        val rebuilds = repo.localEntriesCalls
        c.onQueryChange("cold"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        muted.value = setOf(dave); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c), "the card shows the muted placeholder: the search must not reveal a match")
        assertEquals(listOf(ref.coordinate), c.state.value.entries.map { it.id })
        c.onQueryChange(""); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c), "without a query the row shows as today")
        c.onQueryChange("cold"); muted.value = emptySet(); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        assertEquals(rebuilds, repo.localEntriesCalls, "mute and unmute need no rebuild")
    }

    @Test
    fun aMutedHostsLiveStreamIsNotFound() = runTest {
        val ref = AddressRef(30311, dave, "live1")
        articleAnswers[ref] = liveStream(ref, "Cold storage live", carol)
        val repo = FakeBookmarks().apply { articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val muted = MutableStateFlow(emptySet<String>())
        val c = controller(repo, muted = muted, profiles = everyone())
        c.start(); advanceUntilIdle()
        c.onQueryChange("cold"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        muted.value = setOf(carol); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c))
        muted.value = emptySet(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
    }

    @Test
    fun aMutedAuthorsNoteIsNotFound() = runTest {
        val n1 = note('1', alice, content = "Monero is private")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1) }
        val mute = FakeMute()
        val c = controller(repo, muted = mute.muted, mute = mute)
        c.start(); advanceUntilIdle()
        val rebuilds = repo.localEntriesCalls
        c.onQueryChange("private"); advanceUntilIdle()
        assertEquals(listOf(n1.id), shown(c))
        c.mute(n1); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c))
        assertEquals(rebuilds, repo.localEntriesCalls, "the mute hides it without a rebuild")
        c.unmute(alice); advanceUntilIdle()
        assertEquals(listOf(n1.id), shown(c), "the unmute resolves the rows again, like the card")
    }

    @Test
    fun aRebuildReadsEachArticleOnce() = runTest {
        val r1 = AddressRef(30023, dave, "x1"); val r2 = AddressRef(30023, carol, "x2")
        articleAnswers[r1] = article(r1, "Cold storage", "Keys offline")
        articleAnswers[r2] = article(r2, "Warm wallets", "Keys online")
        val unknown = "9".repeat(64)
        val repo = FakeBookmarks(initial = listOf(unknown)).apply { articles = mapOf(r1.coordinate to r1, r2.coordinate to r2) }
        repo._state.update { it.copy(extraIds = listOf(r1.coordinate, r2.coordinate)) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        assertEquals(1, repo.entriesCalls, "the missing note made the rebuild ask the relays")
        assertEquals(2, articleCalls.size)
        assertEquals(listOf(unknown, r1.coordinate, r2.coordinate), c.state.value.entries.map { it.id })
        c.onQueryChange("warm"); advanceUntilIdle()
        assertEquals(listOf(r2.coordinate), shown(c))
    }

    @Test
    fun anArticleAuthorsNameThatLandsLaterIsSearched() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        articleAnswers[ref] = article(ref, "Cold storage", "Keys offline")
        val repo = FakeBookmarks().apply { articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("dave"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c))
        profiles.land(Profile(dave, "dave", "Dave", null, null, null)); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        c.onQueryChange("cold dave"); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
    }

    private fun TestScope.typed(): Pair<BookmarksController, List<String>> {
        val n1 = note('1', alice, content = "Monero is private"); val n2 = note('2', alice, content = "Nostr relays")
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        return controller(repo) to listOf(n1.id, n2.id)
    }

    @Test
    fun theListFiltersOnlyAfterTypingPauses() = runTest {
        val (c, all) = typed()
        c.start(); advanceUntilIdle()
        for (q in listOf("m", "mo", "mon")) {
            c.onQueryChange(q)
            assertEquals(q, c.state.value.query, "the field follows every key at once")
            assertEquals(all, shown(c), "an intermediate result never comes on screen")
            advanceTimeBy(100)
        }
        advanceTimeBy(BookmarksController.FILTER_PAUSE_MS - 100 - 1); runCurrent()
        assertEquals(all, shown(c), "1 ms before the pause ends")
        assertEquals("", c.state.value.applied)
        advanceTimeBy(2); runCurrent()
        assertEquals("mon", c.state.value.applied)
        assertEquals(listOf(all[0]), shown(c))
    }

    @Test
    fun clearingAppliesAtOnce() = runTest {
        val (c, all) = typed()
        c.start(); advanceUntilIdle()
        c.onQueryChange("mon"); advanceUntilIdle()
        assertEquals(listOf(all[0]), shown(c))
        c.onQueryChange("")
        assertEquals(all, shown(c), "the clear button shows everything without a pause")
        assertEquals("", c.state.value.applied)
        c.onQueryChange("mon"); advanceUntilIdle()
        c.onQueryChange("   ")
        assertEquals(all, shown(c), "a blank query too")
        c.onQueryChange("mon"); c.onQueryChange("")
        advanceUntilIdle()
        assertEquals(all, shown(c), "a pending query is dropped by the clear")
        assertEquals("", c.state.value.applied)
    }

    @Test
    fun aKeyPressRestartsThePause() = runTest {
        val (c, all) = typed()
        c.start(); advanceUntilIdle()
        c.onQueryChange("mon"); advanceTimeBy(200)
        c.onQueryChange("mone"); advanceTimeBy(200); runCurrent()
        assertEquals(all, shown(c), "400 ms after the first key, 200 after the last")
        advanceTimeBy(BookmarksController.FILTER_PAUSE_MS - 200 + 1); runCurrent()
        assertEquals("mone", c.state.value.applied)
        assertEquals(listOf(all[0]), shown(c))
    }

    @Test
    fun visibleAsksUntilTheQueryIsApplied() = runTest {
        val n1 = note('1', alice, content = "Monero is private"); val n2 = note('2', alice, content = "Nostr relays")
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        val counts = FakeCounts(); val own = CheckedOwnReactions()
        val c = controller(repo, counts = counts, own = own)
        c.start(); advanceUntilIdle()
        c.onQueryChange("mon")
        c.visible(shown(c))
        assertEquals(listOf(listOf(n1.id, n2.id)), counts.requested, "the full list is still on screen: asked as without a query")
        assertEquals(listOf(listOf(n1.id, n2.id)), own.checked)
        advanceUntilIdle()
        c.visible(shown(c))
        assertEquals(1, counts.requested.size, "nothing once the query is applied")
        assertEquals(1, own.checked.size)
    }

    @Test
    fun theFilterMarkComesOncePerAppliedQueryWithoutItsText() = runTest {
        val (c, _) = typed()
        val marks = ArrayList<String>()
        val sink = PerfTrace.sink; val enabled = PerfTrace.enabled
        PerfTrace.sink = { marks += it }; PerfTrace.enabled = true
        try {
            c.start(); advanceUntilIdle()
            assertEquals(1, marks.count { "bookmarks rows: 2 rows, 0 articles," in it }, marks.toString())
            c.onQueryChange("m"); advanceTimeBy(100); c.onQueryChange("mo"); advanceTimeBy(100); c.onQueryChange("mon"); advanceUntilIdle()
            val filter = marks.filter { "bookmarks filter:" in it }
            assertEquals(1, filter.size, marks.toString())
            assertTrue("2 rows, 1 shown," in filter.single(), filter.single())
            assertTrue(marks.none { "mon" in it.substringAfter("ms ") }, "no query text in a mark")
        } finally {
            PerfTrace.sink = sink; PerfTrace.enabled = enabled
        }
    }

    /** Runs [block] with [PerfTrace] on and returns the `bookmarks filter` marks it wrote. */
    private inline fun filterMarks(block: () -> Unit): List<String> {
        val marks = ArrayList<String>()
        val sink = PerfTrace.sink; val enabled = PerfTrace.enabled
        PerfTrace.sink = { marks += it }; PerfTrace.enabled = true
        try { block() } finally { PerfTrace.sink = sink; PerfTrace.enabled = enabled }
        return marks.filter { "bookmarks filter:" in it }
    }

    @Test
    fun anEmptyFirstRebuildLeavesTheRowsMarkForTheList() = runTest {
        val n1 = note('1', alice, content = "Monero")
        val repo = FakeBookmarks().apply { notes = mapOf(n1.id to n1) }
        val c = controller(repo)
        val marks = ArrayList<String>()
        val sink = PerfTrace.sink; val enabled = PerfTrace.enabled
        PerfTrace.sink = { marks += it }; PerfTrace.enabled = true
        try {
            c.start(); advanceUntilIdle()
            assertTrue(marks.none { "bookmarks rows:" in it }, marks.toString())
            repo._state.update { it.copy(ids = listOf(n1.id)) }; advanceUntilIdle()
            repo._state.update { it.copy(ids = emptyList()) }; advanceUntilIdle()
            repo._state.update { it.copy(ids = listOf(n1.id)) }; advanceUntilIdle()
        } finally {
            PerfTrace.sink = sink; PerfTrace.enabled = enabled
        }
        assertEquals(1, marks.count { "bookmarks rows: 1 rows, 0 articles," in it }, marks.toString())
        assertEquals(1, marks.count { "bookmarks rows:" in it })
    }

    @Test
    fun aSpaceInAnEmptyFieldAppliesNothing() = runTest {
        val (c, all) = typed()
        c.start(); advanceUntilIdle()
        val before = c.state.value
        val marks = filterMarks { c.onQueryChange(" "); advanceUntilIdle(); c.onQueryChange("  "); advanceUntilIdle() }
        assertEquals("  ", c.state.value.query, "the field holds exactly what was typed")
        assertEquals(before.applied, c.state.value.applied)
        assertTrue(before.shown === c.state.value.shown, "the same rows: nothing scrolls, nothing is filtered")
        assertEquals(all, shown(c))
        assertEquals(emptyList<String>(), marks)
    }

    @Test
    fun aTrailingSpaceDoesNotApplyAgain() = runTest {
        val (c, all) = typed()
        c.start(); advanceUntilIdle()
        c.onQueryChange("mon"); advanceUntilIdle()
        val applied = c.state.value.applied
        assertEquals(listOf(all[0]), shown(c))
        val marks = filterMarks {
            c.onQueryChange("mon"); advanceTimeBy(200)
            c.onQueryChange("mon "); c.onQueryChange("mon  "); advanceUntilIdle()
        }
        assertEquals("mon  ", c.state.value.query)
        assertEquals(applied, c.state.value.applied, "the words did not change: no new filter")
        assertEquals(emptyList<String>(), marks)
        // a pause running for new words is not restarted by a space after them
        c.onQueryChange("mone"); advanceTimeBy(200)
        c.onQueryChange("mone "); advanceTimeBy(BookmarksController.FILTER_PAUSE_MS - 200 + 1); runCurrent()
        assertEquals(listOf(all[0]), shown(c))
        assertTrue("mone" in c.state.value.applied, c.state.value.applied)
    }

    @Test
    fun visibleRowsAskNothingWhileAQueryIsSet() = runTest {
        val n1 = note('1', alice, content = "Monero is private"); val n2 = note('2', alice, content = "Nostr relays")
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        val counts = FakeCounts(); val own = CheckedOwnReactions()
        val c = controller(repo, counts = counts, own = own)
        c.start(); advanceUntilIdle()
        c.onQueryChange("private"); advanceUntilIdle(); advanceUntilIdle()
        c.visible(shown(c)); advanceUntilIdle()
        assertEquals(emptyList<List<String>>(), counts.requested, "no COUNT for the rows a query brings on screen")
        assertEquals(emptyList<List<String>>(), own.checked, "no own-reactions REQ either")
        c.onQueryChange(""); advanceUntilIdle(); advanceUntilIdle()
        c.visible(shown(c)); advanceUntilIdle()
        assertEquals(listOf(listOf(n1.id, n2.id)), counts.requested, "without a query the rows are asked as before")
        assertEquals(listOf(listOf(n1.id, n2.id)), own.checked)
    }

    @Test
    fun aHighlightIsFoundByItsCommentNotByItsPassage() = runTest {
        val h = highlight('1', alice, passage = "secret words of the source", comment = "worth reading", sourceAuthors = listOf(bob))
            .let { it.copy(highlight = it.highlight!!.copy(sourceEvent = "5".repeat(64))) }
        val n2 = note('2', alice, content = "plain monero note")
        val repo = FakeBookmarks(initial = listOf(h.id, n2.id)).apply { notes = mapOf(h.id to h, n2.id to n2) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("worth"); advanceUntilIdle()
        assertEquals(listOf(h.id), shown(c))
        c.onQueryChange("secret"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c), "the passage of a note's highlight may be a muted account's words: not searched")
        c.onQueryChange("monero"); advanceUntilIdle()
        assertEquals(listOf(n2.id), shown(c), "an ordinary note is still found by its text")
    }

    @Test
    fun aDeletedArticleIsNotFound() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        articleAnswers[ref] = AddressResult.Deleted
        val repo = FakeBookmarks().apply { articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        assertEquals(listOf(ref.coordinate), shown(c))
        for (q in listOf("dave", "x1", "30023")) {
            c.onQueryChange(q); advanceUntilIdle(); advanceUntilIdle()
            assertEquals(emptyList<String>(), shown(c), q)
        }
    }

    @Test
    fun aFailingArticleReadIsSurvived() = runTest {
        val ref = AddressRef(30023, dave, "x1")
        val n1 = note('1', alice, content = "Monero")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1); articles = mapOf(ref.coordinate to ref) }
        repo._state.update { it.copy(extraIds = listOf(ref.coordinate)) }
        articleFailure = IllegalStateException("database error")
        val c = controller(repo, profiles = everyone())
        c.start(); advanceUntilIdle()
        assertNull(c.state.value.message, "the list shows, no load error")
        assertEquals(listOf(n1.id, ref.coordinate), c.state.value.entries.map { it.id })
        assertEquals("", c.state.value.entries[1].search)
        c.onQueryChange("monero"); advanceUntilIdle(); advanceUntilIdle()
        assertEquals(listOf(n1.id), shown(c))
        assertNull(c.state.value.message)
    }

    @Test
    fun typingAsksNoRepository() = runTest {
        val n1 = note('1', alice, content = "Monero"); val unknown = "9".repeat(64)
        val repo = FakeBookmarks(initial = listOf(n1.id, unknown)).apply { notes = mapOf(n1.id to n1) }
        val profiles = everyone()
        val counts = FakeCounts()
        val publish = FakePublish()
        val own = CheckedOwnReactions()
        val c = controller(repo, counts = counts, profiles = profiles, publish = publish, own = own)
        c.start(); advanceUntilIdle()
        fun calls() = listOf(
            repo.localEntriesCalls, repo.entriesCalls, repo.loadCalls.size, repo.toggled.size, repo.toggledArticles.size,
            profiles.getAllCalls.size, profiles.getCalls, profiles.localCalls.size, profiles.prefetched.size, profiles.fetchedCalls.size,
            articleCalls.size, counts.requested.size, counts.priorityRequested.size, own.checked.size, publish.calls.size,
        )
        val before = calls()
        // the list reports the rows each query brings on screen, as VisibleNotes does
        for (q in listOf("mon", "monero", "x")) { c.onQueryChange(q); advanceUntilIdle(); c.visible(shown(c)); advanceUntilIdle() }
        assertEquals(before, calls())
    }

    @Test
    fun removingInsideAFilteredListFollowsTheFullList() = runTest {
        val n1 = note('1', alice, content = "private one"); val n2 = note('2', alice, content = "public two"); val n3 = note('3', alice, content = "private three")
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id, n3.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2, n3.id to n3) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("private"); advanceUntilIdle()
        assertEquals(listOf(n1.id, n3.id), shown(c))
        c.remove(n1); advanceUntilIdle()
        assertEquals(listOf(n3.id), shown(c))
        assertEquals(listOf(n2.id, n3.id), c.state.value.entries.map { it.id })
        repo.outcome = BookmarkOutcome.PublishFailed
        c.remove(n3); advanceUntilIdle()
        assertEquals(listOf(n3.id), shown(c))
        assertEquals(listOf(n2.id, n3.id), c.state.value.entries.map { it.id })
        assertEquals("private", c.state.value.query)
    }

    @Test
    fun theQueryStaysWhenTheListRebuilds() = runTest {
        val n1 = note('1', alice, content = "relay one"); val n2 = note('2', alice, content = "relay two"); val n3 = note('3', alice, content = "other")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2, n3.id to n3) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("relay"); advanceUntilIdle()
        repo._state.update { it.copy(ids = it.ids + n2.id + n3.id) }; advanceUntilIdle()
        assertEquals("relay", c.state.value.query)
        assertEquals(listOf(n1.id, n2.id), shown(c))
    }

    @Test
    fun aNameThatLandsLaterIsSearched() = runTest {
        val n1 = note('1', bob, content = "Hello")
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        c.onQueryChange("bob"); advanceUntilIdle()
        assertEquals(emptyList<String>(), shown(c))
        profiles.land(Profile(bob, "bob", "Bob", null, null, null)); advanceUntilIdle()
        assertEquals(listOf(n1.id), shown(c))
    }

    @Test
    fun `a pending tip set while the rows show is kept when a profile lands`() = runTest {
        val bob = "b".repeat(64)
        val n1 = note('1', alice, 1000); val n2 = note('2', bob, 900); val n3 = note('3', alice, 800)
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2, n3.id to n3) }
        val pending = FakePendingTips()
        val c = controller(repo, pending = pending)
        c.start(); advanceUntilIdle()
        repo._state.update { it.copy(ids = it.ids + n3.id) }; advanceUntilIdle()
        pending.add(PendingTip("e".repeat(64), n1.id, 5, 4_000)); advanceUntilIdle()
        assertTrue(c.state.value.entries.first { it.id == n1.id }.note!!.pendingTip)
        profiles.land(Profile(bob, "bob", "Bob", null, null, null)); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id, n3.id), c.state.value.entries.map { it.id })
        assertTrue(c.state.value.entries.first { it.id == n1.id }.note!!.pendingTip)
        assertEquals("Bob", c.state.value.entries.first { it.id == n2.id }.note!!.author.shownName)
    }

    @Test
    fun `a muted account's bookmarked note shows as not found, the entry itself stays`() = runTest {
        val bob = "b".repeat(64)
        val n1 = note('1', alice, 1000); val n2 = note('2', bob, 900)
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        val muted = MutableStateFlow(setOf(alice))
        val c = controller(repo, muted = muted)
        c.start(); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id), c.state.value.entries.map { it.id })
        assertNull(c.state.value.entries[0].note)
        assertEquals(n2.id, c.state.value.entries[1].note?.note?.id)
        muted.value = setOf(alice, bob); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id), c.state.value.entries.map { it.id })
        assertNull(c.state.value.entries[1].note)
    }

    @Test
    fun `a mute whose publish fails resolves the rows again, so the note comes back`() = runTest {
        val n1 = note('1', alice, 1000)
        val repo = FakeBookmarks(initial = listOf(n1.id)).apply { notes = mapOf(n1.id to n1) }
        val mute = FakeMute(outcome = ListOutcome.PublishFailed).apply { gate = CompletableDeferred() }
        val c = controller(repo, muted = mute.muted, mute = mute)
        c.start(); advanceUntilIdle()
        assertEquals(n1.id, c.state.value.entries.single().note?.note?.id)
        c.mute(n1); advanceUntilIdle()
        assertNull(c.state.value.entries.single().note) // hidden at once
        mute.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(uiText(R.string.error_send_failed), c.state.value.message?.text)
        assertEquals(n1.id, c.state.value.entries.single().note?.note?.id)
    }

    @Test
    fun `entries resolve in list order, unknown ids are placeholders, remove drops the row after success`() = runTest {
        val n1 = note('1', alice, 1000)
        val repo = FakeBookmarks(initial = listOf(n1.id, "9".repeat(64))).apply { notes = mapOf(n1.id to n1) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        assertEquals(listOf(true), repo.loadCalls, "the bookmarks screen may prompt the signer")
        assertFalse(c.state.value.loading)
        assertEquals(listOf(n1.id, "9".repeat(64)), c.state.value.entries.map { it.id })
        assertEquals("Alice", c.state.value.entries[0].note?.author?.shownName)
        assertNull(c.state.value.entries[1].note)
        assertTrue(c.state.value.entries[0].note!!.bookmarked)
        c.remove(n1); advanceUntilIdle()
        assertEquals(listOf("9".repeat(64)), c.state.value.entries.map { it.id })
        repo.outcome = BookmarkOutcome.PublishFailed
        c.remove(note('9', alice)); advanceUntilIdle()
        assertEquals(listOf("9".repeat(64)), c.state.value.entries.map { it.id })
        assertEquals(uiText(R.string.bookmark_failed), c.state.value.message?.text)
    }

    @Test
    fun `a removed row stays while the publish is in flight and after it failed`() = runTest {
        val n1 = note('1', alice, 1000); val n2 = note('2', alice, 900)
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id), outcome = BookmarkOutcome.PublishFailed).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        repo.gate = kotlinx.coroutines.CompletableDeferred()
        c.remove(n1); advanceUntilIdle()
        assertEquals(listOf(n2.id), repo.state.value.ids, "the repository removed optimistically")
        assertEquals(listOf(n1.id, n2.id), c.state.value.entries.map { it.id }, "the row stays until the outcome")
        assertFalse(c.state.value.entries[0].note!!.bookmarked, "the kept row shows the pending removal at once")
        assertTrue(c.state.value.entries[1].note!!.bookmarked)
        repo.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id), c.state.value.entries.map { it.id })
        assertTrue(c.state.value.entries[0].note!!.bookmarked, "after the failed publish the row is bookmarked again")
        assertEquals(uiText(R.string.bookmark_failed), c.state.value.message?.text)
    }

    @Test
    fun `a removed row disappears once the publish succeeded`() = runTest {
        val n1 = note('1', alice, 1000); val n2 = note('2', alice, 900)
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply { notes = mapOf(n1.id to n1, n2.id to n2) }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        repo.gate = kotlinx.coroutines.CompletableDeferred()
        c.remove(n2); advanceUntilIdle()
        assertEquals(listOf(n1.id, n2.id), c.state.value.entries.map { it.id }, "the row stays until the outcome")
        repo.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(n1.id), c.state.value.entries.map { it.id })
        assertNull(c.state.value.message)
    }

    @Test
    fun `visible() requests resolved notes only`() = runTest {
        val n1 = note('1', alice, 1000)
        val unresolved = "9".repeat(64)
        val repo = FakeBookmarks(initial = listOf(n1.id, unresolved)).apply { notes = mapOf(n1.id to n1) }
        val counts = FakeCounts()
        val c = controller(repo, counts)
        c.start(); advanceUntilIdle()
        c.visible(listOf(n1.id, unresolved))
        assertEquals(listOf(listOf(n1.id)), counts.requested)
    }

    @Test
    fun `stored bookmarks show before the missing ones arrive`() = runTest {
        val n1 = note('1', alice, 1000); val n2 = note('2', alice, 900)
        val repo = FakeBookmarks(initial = listOf(n1.id, n2.id)).apply {
            notes = mapOf(n1.id to n1, n2.id to n2)
            localNotes = mapOf(n1.id to n1)
            entriesGate = CompletableDeferred()
        }
        val c = controller(repo)
        c.start(); advanceUntilIdle()
        assertFalse(c.state.value.loading)
        assertEquals(n1.id, c.state.value.entries.first { it.id == n1.id }.note?.note?.id)
        assertNull(c.state.value.entries.first { it.id == n2.id }.note)
        repo.entriesGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(n2.id, c.state.value.entries.first { it.id == n2.id }.note?.note?.id)
    }
}
