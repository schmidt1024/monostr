package com.monostr.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.FileArticleDraftStore
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.nostr.model.AddressRef
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag

/**
 * The own profile's «Articles» tab, the way into the article editor: the write row, a stored draft, «Edit» and «Delete» on an own
 * article; another account's tab has neither.
 */
@RunWith(AndroidJUnit4::class)
class OwnArticlesTabTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val keys = Keys.parse(secret)
    private val me = keys.publicKey().toHex()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    // the app's own folder: a second store on the same files
    private val drafts by lazy { FileArticleDraftStore(ctx.noBackupFilesDir, Dispatchers.IO) }
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()

    @After fun restore() {
        runBlocking {
            runCatching { drafts.removeAll(me) }
            runCatching { entry.session().applyRelays(PrefsRelayStore.DEFAULT_RELAYS) }
            runCatching { entry.session().logout() }
        }
    }

    private fun reachFeed() {
        runBlocking { runCatching { entry.session().logout() } }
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
        runBlocking { drafts.removeAll(me) }
    }

    private fun openOwnArticles() {
        rule.onNodeWithTag("feed-profile").performClick()
        rule.waitUntil(15_000) { nodes("profile-tab-articles").isNotEmpty() }
        rule.onNodeWithTag("profile-tab-articles").performClick()
        rule.waitUntil(15_000) { nodes("articles-write").isNotEmpty() }
    }

    private fun ownArticle(d: String, title: String) =
        EventBuilder(Kind(30023u), "Body of $title").tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", title)))).signWithKeys(keys)

    @Test
    fun theOwnTabOffersWritingAndOpensTheEditor() {
        reachFeed()
        openOwnArticles()
        rule.onNodeWithTag("articles-write").performClick()
        rule.waitUntil(15_000) { nodes("editor-title").isNotEmpty() }
    }

    @Test
    fun aStoredDraftShowsAndOpensWithItsText() {
        reachFeed()
        val ts = System.currentTimeMillis()
        val id = "draft-$ts"
        runBlocking { drafts.save(me, ArticleDraft(id, title = "Draft $ts", body = "Body $ts", updatedAt = ts / 1000)) }
        openOwnArticles()
        rule.waitUntil(15_000) { nodes("articles-draft-$id").isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("Draft $ts").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("articles-draft-$id").performClick()
        rule.waitUntil(15_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals("Draft $ts") }.isSuccess }
        rule.onNodeWithTag("editor-body").assertTextEquals("Body $ts")
    }

    @Test
    fun editOnAnOwnArticleOpensTheEditorWithItsTitle() {
        reachFeed()
        val ts = System.currentTimeMillis()
        val d = "edit-$ts"
        val ready = entry.session().requireReady()
        runBlocking { ready.engine.save(ownArticle(d, "Own article $ts")) }
        val coordinate = AddressRef(30023, me, d).coordinate
        openOwnArticles()
        rule.waitUntil(15_000) { nodes("articles-menu-$coordinate").isNotEmpty() }
        rule.onNodeWithTag("articles-menu-$coordinate").performClick()
        rule.waitUntil(5_000) { nodes("articles-menu-edit").isNotEmpty() }
        rule.onNodeWithTag("articles-menu-edit").performClick()
        // the editor asks the relays for the newest version (3 s at most), then the stored one counts
        rule.waitUntil(15_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals("Own article $ts") }.isSuccess }
    }

    @Test
    fun deleteOnAnOwnArticleRemovesTheCard() {
        LoopbackRelay().use { relay ->
            reachFeed()
            val ready = entry.session().requireReady()
            val ts = System.currentTimeMillis()
            val d = "delete-$ts"
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(ownArticle(d, "Doomed article $ts"))
            }
            val coordinate = AddressRef(30023, me, d).coordinate
            openOwnArticles()
            rule.waitUntil(15_000) { nodes("articles-menu-$coordinate").isNotEmpty() }
            rule.onNodeWithTag("articles-menu-$coordinate").performClick()
            rule.waitUntil(5_000) { nodes("articles-menu-delete").isNotEmpty() }
            rule.onNodeWithTag("articles-menu-delete").performClick()
            rule.waitUntil(5_000) { nodes("articles-delete-confirm").isNotEmpty() }
            rule.onNodeWithTag("articles-delete-confirm").performClick()
            rule.waitUntil(15_000) { relay.events.any { it.contains("\"kind\":5") && it.contains(coordinate) } }
            rule.waitUntil(15_000) { nodes("articles-menu-$coordinate").isEmpty() }
        }
    }

    @Test
    fun theReaderOffersDeleteOnAnOwnArticleAndCloses() {
        LoopbackRelay().use { relay ->
            reachFeed()
            val ready = entry.session().requireReady()
            val ts = System.currentTimeMillis()
            val d = "reader-$ts"
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(ownArticle(d, "Read and delete $ts"))
            }
            val coordinate = AddressRef(30023, me, d).coordinate
            openOwnArticles()
            rule.waitUntil(15_000) { nodes("address-card-${d.take(8)}").isNotEmpty() }
            // the card's top edge opens the reader (its person row sits at the bottom)
            rule.onNodeWithTag("address-card-${d.take(8)}").performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
            rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("reader-own-menu").isNotEmpty() }
            rule.onNodeWithTag("reader-own-menu").performClick()
            rule.waitUntil(5_000) { nodes("articles-menu-delete").isNotEmpty() }
            assertTrue("Edit is offered", nodes("articles-menu-edit").isNotEmpty())
            rule.onNodeWithTag("articles-menu-delete").performClick()
            rule.waitUntil(5_000) { nodes("articles-delete-confirm").isNotEmpty() }
            rule.onNodeWithTag("articles-delete-confirm").performClick()
            rule.waitUntil(15_000) { relay.events.any { it.contains("\"kind\":5") && it.contains(coordinate) } }
            // back on the profile, without the card
            rule.waitUntil(15_000) { nodes("article-screen").isEmpty() && nodes("articles-write").isNotEmpty() }
            rule.waitUntil(15_000) { nodes("articles-menu-$coordinate").isEmpty() }
        }
    }

    @Test
    fun discardChangesDropsTheEditDraftAndKeepsTheArticle() {
        reachFeed()
        val ready = entry.session().requireReady()
        val ts = System.currentTimeMillis()
        val d = "changes-$ts"
        val event = ownArticle(d, "Published $ts")
        runBlocking {
            ready.engine.save(event)
            drafts.save(
                me,
                ArticleDraft(
                    d, title = "Changed $ts", body = "Changed body", updatedAt = ts / 1000,
                    baseEventId = event.id().toHex(), baseTags = listOf(listOf("d", d), listOf("title", "Published $ts")), baseCreatedAt = ts / 1000,
                ),
            )
        }
        val coordinate = AddressRef(30023, me, d).coordinate
        openOwnArticles()
        // an edit shows on its article's row, not under «Drafts»
        rule.waitUntil(15_000) { nodes("articles-edited-$d").isNotEmpty() }
        assertTrue("not listed as a draft", nodes("articles-draft-$d").isEmpty())
        rule.onNodeWithTag("articles-menu-$coordinate").performClick()
        rule.waitUntil(5_000) { nodes("articles-menu-discard-changes").isNotEmpty() }
        rule.onNodeWithTag("articles-menu-discard-changes").performClick()
        rule.waitUntil(5_000) { nodes("articles-discard-confirm").isNotEmpty() }
        rule.onNodeWithTag("articles-discard-confirm").performClick()
        rule.waitUntil(15_000) { nodes("articles-edited-$d").isEmpty() }
        // the published article stays, the draft is gone from disk
        assertEquals(1, nodes("articles-menu-$coordinate").size)
        assertTrue(rule.onAllNodesWithText("Published $ts").fetchSemanticsNodes().isNotEmpty())
        assertNull(runBlocking { drafts.load(me, d) })
        rule.onNodeWithTag("articles-menu-$coordinate").performClick()
        rule.waitUntil(5_000) { nodes("articles-menu-edit").isNotEmpty() }
        assertTrue("no «Discard changes» without an edit draft", nodes("articles-menu-discard-changes").isEmpty())
    }

    @Test
    fun aDraftWithAPendingEventShowsNotSentYet() {
        reachFeed()
        val ts = System.currentTimeMillis()
        val unsent = "unsent-$ts"
        val plain = "plain-$ts"
        runBlocking {
            drafts.save(me, ArticleDraft(unsent, title = "Unsent $ts", body = "Body", updatedAt = ts / 1000, pendingEventId = "a".repeat(64), pendingHash = "b".repeat(64)))
            drafts.save(me, ArticleDraft(plain, title = "Plain $ts", body = "Body", updatedAt = ts / 1000 - 1))
        }
        openOwnArticles()
        rule.waitUntil(15_000) { nodes("articles-draft-$unsent").isNotEmpty() && nodes("articles-draft-$plain").isNotEmpty() }
        val inUnsent = rule.onAllNodes(hasTestTag("articles-draft-not-sent") and hasAnyAncestor(hasTestTag("articles-draft-$unsent")), useUnmergedTree = true)
        assertEquals(1, inUnsent.fetchSemanticsNodes().size)
        assertEquals("only the unsent draft says so", 1, nodes("articles-draft-not-sent").size)
    }

    @Test
    fun anotherAccountsTabHasNoWriteRowAndNoMenu() {
        reachFeed()
        val ready = entry.session().requireReady()
        val other = Keys.generate()
        val ts = System.currentTimeMillis()
        val d = "other-$ts"
        runBlocking {
            ready.engine.save(EventBuilder(Kind(30023u), "Body").tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Other $ts")))).signWithKeys(other))
        }
        rule.onNodeWithTag("tab-search").performClick()
        rule.waitUntil(10_000) { nodes("search-field").isNotEmpty() }
        rule.onNodeWithTag("search-field").performTextInput(other.publicKey().toBech32())
        rule.onNodeWithTag("search-field").performImeAction()
        rule.waitUntil(30_000) { nodes("profile-tab-articles").isNotEmpty() }
        rule.onNodeWithTag("profile-tab-articles").performClick()
        val coordinate = AddressRef(30023, other.publicKey().toHex(), d).coordinate
        rule.waitUntil(15_000) { nodes("address-card-${d.take(8)}").isNotEmpty() }
        assertTrue("no write row", nodes("articles-write").isEmpty())
        assertTrue("no menu", nodes("articles-menu-$coordinate").isEmpty())
        // nor in the reader
        rule.onNodeWithTag("address-card-${d.take(8)}").performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
        rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-title").isNotEmpty() }
        assertTrue("no reader menu", nodes("reader-own-menu").isEmpty())
    }
}
