package com.monostr.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.session.NostrSessionEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Contact
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Filter
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Metadata
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction

/** Spec 8: the bookmark toggle publishes the private list, the bookmarks screen lists the note, toggling again removes it. Needs network (default relays). */
@RunWith(AndroidJUnit4::class)
class BookmarkTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    /** A fresh key per run: the kind 10003 this test publishes to the real relays never lands on a shared, well-known account. */
    private val me = Keys.generate()
    private val secret = me.secretKey().toHex()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()
    private fun str(id: Int) = ctx.getString(id)

    // this test logs in with its own local-signer secret and never logs out on its own;
    // without this, the session stays Active for whatever test class the runner picks next in
    // the same instrumentation process, e.g. SmokeTest's own login screen would never appear
    @After fun logout() { runBlocking { runCatching { entry.session().logout() } } }

    private fun reachFeed() {
        rule.waitUntil(30_000) { nodes("login-secret").isNotEmpty() || nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        if (nodes("login-secret").isNotEmpty()) {
            rule.onNodeWithTag("login-secret").performTextInput(secret)
            rule.onNodeWithTag("login-secret-button").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(30_000) { nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        }
        if (nodes("setup-skip").isNotEmpty()) {
            rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
        }
    }

    @Test
    fun toggleBookmarkShowsInListAndRemovesAgain() {
        // a previous (aborted) test may have left another account logged in; this test needs its own key
        runBlocking { runCatching { entry.session().logout() } }
        rule.waitUntil(15_000) { nodes("login-secret").isNotEmpty() }
        reachFeed()
        val ready = entry.session().requireReady()
        assertEquals("logged in with this run's key", me.publicKey().toHex(), ready.engine.pubkey)
        val alice = Keys.generate()
        val note = EventBuilder.textNote("Bookmark me ${System.currentTimeMillis()}").signWithKeys(alice)
        runBlocking {
            ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
            ready.engine.save(note)
            // a locally-seeded profile too: alice's key has no metadata anywhere on the real
            // relays, so leaving this out means every render of her note pays a live 8s relay
            // timeout in ProfileRepository.prefetch (it never finds anything to cache and so
            // never stops retrying) - pure incidental network flake, unrelated to what this test
            // actually needs network for (the kind 10003 publish)
            ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-bookmark-test"}""")).signWithKeys(alice))
        }
        val text = note.content()
        var attempts = 0
        // unlike TipFlowTest (dead relay, refresh fails fast), this test keeps the default
        // relays: refresh() has to connect to them for real before the local-first read
        // surfaces alice's note, which on a cold login can take longer than one round; give it
        // more swipes and a longer per-attempt wait
        while (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() && attempts < 6) {
            rule.onNodeWithTag("feed-refresh").performTouchInput { swipeDown() }
            attempts++
            runCatching { rule.waitUntil(15_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        }
        rule.onNodeWithTag("feed-list").performScrollToNode(hasText(text))
        val id8 = note.id().toHex().take(8)
        rule.onNodeWithTag("note-bookmark-$id8").performClick()
        // the icon flips at once (optimistic); a failed publish would flip it back and show the snackbar
        try {
            rule.waitUntil(30_000) { rule.onAllNodes(hasTestTag("note-bookmark-$id8") and hasStateDescription(str(R.string.note_bookmarked))).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            // say why: a list that never loaded (no relay answered) shows the failure snackbar, a read-only list disables the icon
            val failed = rule.onAllNodesWithText(str(R.string.bookmark_failed)).fetchSemanticsNodes().isNotEmpty()
            throw AssertionError("bookmark icon did not flip; list state=${ready.bookmarks.state.value}, failure snackbar=$failed", e)
        }
        rule.waitUntil(30_000) { runBlocking { ready.bookmarks.state.value.ids.contains(note.id().toHex()) } && rule.onAllNodesWithText(str(R.string.bookmark_failed)).fetchSemanticsNodes().isEmpty() }
        // the icon flips before the relays answer; the list is stored locally only once a relay accepted it
        val listFilter = Filter().kind(Kind(10003u)).author(me.publicKey()).limit(1u)
        rule.waitUntil(30_000) { runBlocking { ready.engine.query(listFilter) }.isNotEmpty() }
        val stored = runBlocking { ready.engine.query(listFilter) }
        assertEquals(1, stored.size)
        assertTrue("content must be NIP-44, never the note id in clear", !stored[0].content().contains(note.id().toHex()))

        // the scroll to the note hid the bottom bar, and a tap on a hidden tab does nothing
        rule.onNodeWithTag("feed-list").performTouchInput { swipeDown() }
        rule.waitUntil(5_000) { rule.onNodeWithTag("hide-on-scroll-footer").getBoundsInRoot().let { it.bottom - it.top } > 1.dp }
        rule.onNodeWithTag("tab-bookmarks").performClick()
        rule.waitUntil(15_000) { nodes("bookmarks-list").isNotEmpty() }
        rule.onNodeWithTag("bookmarks-list").performScrollToNode(hasText(text))
        rule.onAllNodesWithText(text)[0].assertIsDisplayed()
        rule.onNodeWithTag("note-bookmark-$id8").performClick()
        rule.waitUntil(30_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
        assertFalse(runBlocking { ready.bookmarks.state.value.ids.contains(note.id().toHex()) })
    }
    /**
     * Backlog 106: two bookmarked notes of one author; the search field in Bookmarks keeps only the matching row, the query
     * survives a thread and back, the clear button shows both again, a query without a match says so and the tabs stay
     * reachable. Needs network (the bookmark list is published).
     */
    @Test
    fun searchFiltersTheBookmarks() {
        runBlocking { runCatching { entry.session().logout() } }
        rule.waitUntil(15_000) { nodes("login-secret").isNotEmpty() }
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val stamp = System.currentTimeMillis()
        val first = EventBuilder.textNote("alpha monero $stamp").signWithKeys(alice)
        val second = EventBuilder.textNote("beta nostr $stamp").signWithKeys(alice)
        runBlocking {
            ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
            ready.engine.save(first)
            ready.engine.save(second)
            ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-search-test"}""")).signWithKeys(alice))
        }
        for (n in listOf(first, second)) {
            val text = n.content()
            var attempts = 0
            while (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() && attempts < 6) {
                rule.onNodeWithTag("feed-refresh").performTouchInput { swipeDown() }
                attempts++
                runCatching { rule.waitUntil(15_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
            }
            rule.onNodeWithTag("feed-list").performScrollToNode(hasText(text))
            val id8 = n.id().toHex().take(8)
            rule.onNodeWithTag("note-bookmark-$id8").performClick()
            rule.waitUntil(30_000) { rule.onAllNodes(hasTestTag("note-bookmark-$id8") and hasStateDescription(str(R.string.note_bookmarked))).fetchSemanticsNodes().isNotEmpty() }
        }
        rule.waitUntil(30_000) { runBlocking { ready.bookmarks.state.value.ids.containsAll(listOf(first.id().toHex(), second.id().toHex())) } }

        rule.onNodeWithTag("feed-list").performTouchInput { swipeDown() }
        rule.waitUntil(5_000) { rule.onNodeWithTag("hide-on-scroll-footer").getBoundsInRoot().let { it.bottom - it.top } > 1.dp }
        rule.onNodeWithTag("tab-bookmarks").performClick()
        rule.waitUntil(15_000) { nodes("bookmarks-list").isNotEmpty() }
        // 1: both rows, the icon is there and no field (no keyboard on entering the tab)
        rule.waitUntil(15_000) { nodes("bookmarks-search-open").isNotEmpty() }
        assertTrue(nodes("bookmarks-search").isEmpty())
        assertFalse(imeVisible())
        rule.waitUntil(15_000) { rule.onAllNodesWithText(first.content()).fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(first.content())[0].assertIsDisplayed()
        rule.onAllNodesWithText(second.content())[0].assertIsDisplayed()
        // 2: a tap on the icon opens the focused field; a query keeps only the matching row
        rule.onNodeWithTag("bookmarks-search-open").performClick()
        rule.waitUntil(15_000) { nodes("bookmarks-search").isNotEmpty() }
        rule.onNodeWithTag("bookmarks-search").assertIsFocused()
        rule.onNodeWithTag("bookmarks-search").performTextInput("monero")
        rule.waitUntil(15_000) { rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isEmpty() }
        rule.onAllNodesWithText(first.content())[0].assertIsDisplayed()
        // 3: a thread and back keep the query and the filter; the keyboard is closed first (the search action), so the back
        // press leaves the thread instead of only closing the keyboard
        rule.onNodeWithTag("bookmarks-search").performImeAction()
        rule.waitUntil(5_000) { !imeVisible() }
        rule.onAllNodesWithText(first.content())[0].performClick()
        rule.waitUntil(15_000) { nodes("thread-list").isNotEmpty() }
        rule.waitUntil(5_000) { !imeVisible() }
        androidx.test.espresso.Espresso.pressBack()
        rule.waitUntil(15_000) { nodes("bookmarks-search").isNotEmpty() }
        rule.onNodeWithTag("bookmarks-search").assertTextContains("monero")
        // coming back with the bar open must not raise the keyboard
        rule.onNodeWithTag("bookmarks-search").assertIsNotFocused()
        assertFalse(imeVisible())
        assertTrue(rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isEmpty())
        // 4: the clear button empties the field and shows both rows again
        rule.onNodeWithTag("bookmarks-search-clear").performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(first.content())[0].assertIsDisplayed()
        rule.waitUntil(5_000) { nodes("bookmarks-search-clear").isEmpty() }
        rule.onNodeWithTag("bookmarks-search").assertIsFocused()
        // 5: a query without a match says so
        rule.onNodeWithTag("bookmarks-search").performTextInput("zzz")
        rule.waitUntil(15_000) { nodes("bookmarks-no-match").isNotEmpty() }
        rule.onNodeWithTag("bookmarks-no-match").assertIsDisplayed()
        // 6: with no list on screen the bottom bar is shown and its tabs work (the keyboard closed first)
        rule.onNodeWithTag("bookmarks-search").performImeAction()
        rule.waitUntil(5_000) { !imeVisible() }
        rule.waitUntil(5_000) { rule.onNodeWithTag("hide-on-scroll-footer").getBoundsInRoot().let { it.bottom - it.top } > 1.dp }
        // 7: the back arrow closes the bar: the icon is back, the field gone, both rows show
        rule.onNodeWithTag("bookmarks-search-close").performClick()
        rule.waitUntil(15_000) { nodes("bookmarks-search").isEmpty() && nodes("bookmarks-search-open").isNotEmpty() }
        rule.waitUntil(15_000) { rule.onAllNodesWithText(first.content()).fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isNotEmpty() }
        // 8: the system back button closes an open bar once the keyboard is closed, and stays on Bookmarks
        rule.onNodeWithTag("bookmarks-search-open").performClick()
        rule.waitUntil(15_000) { nodes("bookmarks-search").isNotEmpty() }
        rule.onNodeWithTag("bookmarks-search").performTextInput("monero")
        rule.waitUntil(15_000) { rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("bookmarks-search").performImeAction()
        rule.waitUntil(5_000) { !imeVisible() }
        androidx.test.espresso.Espresso.pressBack()
        rule.waitUntil(15_000) { nodes("bookmarks-search").isEmpty() && nodes("bookmarks-search-open").isNotEmpty() }
        rule.waitUntil(15_000) { rule.onAllNodesWithText(second.content()).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(first.content())[0].assertIsDisplayed()
        assertTrue(nodes("bookmarks-list").isNotEmpty())
        rule.onNodeWithTag("tab-feed").assertIsDisplayed().performClick()
        rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
    }

    private fun imeVisible(): Boolean {
        var visible = false
        rule.runOnUiThread {
            visible = androidx.core.view.ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        return visible
    }
}
