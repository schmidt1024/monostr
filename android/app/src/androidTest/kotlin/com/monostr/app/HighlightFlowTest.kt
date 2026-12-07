package com.monostr.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.nostr.model.AddressRef
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag

/**
 * Backlog 137, part 1 end to end: a NIP-84 highlight (kind 9802) of the account's own, saved with its article in the local
 * database, shows in the feed as a passage with the article card; a tap on the card opens the reader. Nothing leaves the device
 * (a [LoopbackRelay] is the only relay).
 */
@RunWith(AndroidJUnit4::class)
class HighlightFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val me = Keys.parse(secret)
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()

    @After fun restore() {
        runBlocking {
            runCatching { entry.session().applyRelays(PrefsRelayStore.DEFAULT_RELAYS) }
            runCatching { entry.session().logout() }
        }
    }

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

    private fun showInFeed(tag: String) {
        var attempts = 0
        while (nodes(tag).isEmpty() && attempts < 4) {
            rule.onNodeWithTag("feed-refresh").performTouchInput { swipeDown() }
            attempts++
            runCatching { rule.waitUntil(10_000) { nodes(tag).isNotEmpty() } }
        }
    }

    @Test
    fun aHighlightWithAnArticleSourceOpensTheReader() {
        runBlocking { runCatching { entry.session().logout() } }
        reachFeed()
        val ready = entry.session().requireReady()
        val author = Keys.generate()
        val ts = System.currentTimeMillis()
        val d = "highlight-$ts"
        val ref = AddressRef(30023, author.publicKey().toHex(), d)
        val article = EventBuilder(Kind(30023u), "# Heading $ts\n\nA sentence worth marking $ts in the body.")
            .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Highlighted article $ts"))))
            .signWithKeys(author)
        val passage = "worth marking $ts"
        val highlight = EventBuilder(Kind(9802u), passage)
            .tags(listOf(Tag.parse(listOf("a", ref.coordinate)), Tag.parse(listOf("p", author.publicKey().toHex()))))
            .signWithKeys(me)
        val passageTag = "highlight-passage-${highlight.id().toHex().take(8)}"
        LoopbackRelay().use { relay ->
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(article)
                ready.engine.save(highlight)
            }
            showInFeed(passageTag)
            rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(passageTag))
            assertTrue("the passage shows", nodes(passageTag).isNotEmpty())
            val card = "address-card-${d.take(8)}"
            rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
            rule.waitUntil(15_000) { nodes("address-card-generic").isNotEmpty() }
            // the card frame opens the reader; the top edge, as in ArticleScreenTest, keeps clear of the person row
            rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
            rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-body").isNotEmpty() }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Highlighted article $ts").fetchSemanticsNodes().isNotEmpty() }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Heading $ts").fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
