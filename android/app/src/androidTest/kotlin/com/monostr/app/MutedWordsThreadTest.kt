package com.monostr.app

import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.session.NostrSessionEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Contact
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Metadata

/**
 * Backlog 130: in a thread, neighbouring replies of strangers that contain a muted word collect into one row with
 * their count; «Show» shows them all, each naming the word. Notes stored in the local database, the only relay is a
 * [LoopbackRelay] in the test process.
 */
@RunWith(AndroidJUnit4::class)
class MutedWordsThreadTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    /** A fresh key per run: the kind 10000 this test publishes never lands on a shared account. */
    private val me = Keys.generate()
    private val secret = me.secretKey().toHex()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    private fun texts(text: String) = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
    private val relay = LoopbackRelay()

    @After fun logout() {
        runBlocking {
            runCatching { entry.session().logout() }
            runCatching { entry.session().applyRelays(PrefsRelayStore.DEFAULT_RELAYS) }
        }
        relay.close()
    }

    private fun reachFeed() {
        runBlocking { runCatching { entry.session().logout() } }
        rule.waitUntil(15_000) { nodes("login-secret").isNotEmpty() }
        runBlocking { entry.session().applyRelays(listOf(relay.url)) }
        rule.onNodeWithTag("login-secret").performTextInput(secret)
        rule.onNodeWithTag("login-secret-button").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(30_000) { nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        if (nodes("setup-skip").isNotEmpty()) {
            rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
        }
        // the discover block's decision lands a moment later and would push the test's notes off the screen
        entry.session().requireReady().discoverDecision.dismiss()
    }

    private fun id8(e: Event) = e.id().toHex().take(8)

    @Test
    fun threeStrangerRepliesWithAMutedWordAreOneRowAndShowNamesTheWord() {
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val ts = System.currentTimeMillis()
        runBlocking {
            ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
            ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-words-$ts"}""")).signWithKeys(alice))
            ready.mute.muteWord("airdrop")
        }
        rule.waitUntil(15_000) { ready.mute.mutedWords.value == listOf("airdrop") }
        val root = EventBuilder.textNote("Root $ts").signWithKeys(alice)
        val friendly = EventBuilder.textNoteReply("Thanks $ts", root, null, null).signWithKeys(alice)
        val spam = (1..3).map { EventBuilder.textNoteReply("Free airdrop $it", root, null, null).signWithKeys(Keys.generate()) }
        runBlocking { (listOf(root, friendly) + spam).forEach { ready.engine.save(it) } }
        rule.onNodeWithTag("feed-refresh").performTouchInput { swipeDown() }
        rule.waitUntil(30_000) { nodes("note-text-${id8(root)}").isNotEmpty() }
        // the reply may show the root above it in the feed too: either opens the root's thread
        rule.onAllNodes(hasTestTag("note-text-${id8(root)}"))[0].performClick()
        rule.waitUntil(15_000) { nodes("note-time-${id8(root)}").isNotEmpty() }

        val collected = ctx.resources.getQuantityString(R.plurals.muted_words_placeholder_n, 3, 3)
        rule.waitUntil(15_000) { nodes("note-word-hidden").isNotEmpty() }
        rule.onNodeWithTag("thread-list").performScrollToNode(hasTestTag("note-word-hidden"))
        assertEquals(1, nodes("note-word-hidden").size)
        assertEquals(1, texts(collected).size)
        spam.forEach { assertEquals(0, nodes("note-text-${id8(it)}").size) }

        rule.onNodeWithTag("note-word-hidden").performClick()
        val line = ctx.getString(R.string.muted_word_line, "airdrop")
        // all three open at once and each names the word; the collected row is gone
        rule.waitUntil(15_000) { nodes("note-muted-word").size == 3 }
        assertEquals(3, texts(line).size)
        spam.forEach { assertEquals(1, nodes("note-text-${id8(it)}").size) }
        assertEquals(0, nodes("note-word-hidden").size)
    }
}
