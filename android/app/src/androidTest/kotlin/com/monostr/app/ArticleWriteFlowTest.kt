package com.monostr.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.FileArticleDraftStore
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.nostr.model.AddressRef
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Keys

/**
 * Spec 2026-12-06 «Tests», end to end over the app's own routes and draft store, with a [LoopbackRelay] as the only relay:
 * a 50 KiB article written, kept through leaving the app and through «process death», published, read, then edited.
 */
@RunWith(AndroidJUnit4::class)
class ArticleWriteFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val me = Keys.parse(secret).publicKey().toHex()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    private fun nodesStartingWith(prefix: String) = rule.onAllNodes(tagPrefix(prefix), useUnmergedTree = true).fetchSemanticsNodes()

    /** A store made now on the app's folder: it knows only what is on disk, as after a restart. */
    private fun freshStore() = FileArticleDraftStore(ctx.noBackupFilesDir, Dispatchers.IO)

    @After fun restore() {
        runBlocking {
            runCatching { freshStore().removeAll(me) }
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
        runBlocking { freshStore().removeAll(me) }
    }

    private fun openOwnArticles() {
        rule.onNodeWithTag("feed-profile").performClick()
        rule.waitUntil(15_000) { nodes("profile-tab-articles").isNotEmpty() }
        rule.onNodeWithTag("profile-tab-articles").performClick()
        rule.waitUntil(15_000) { nodes("articles-write").isNotEmpty() }
    }

    private fun back() {
        Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
    }

    private fun editorBody(): String = rule.onNodeWithTag("editor-body").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun bodyIsComplete(): Boolean = runCatching { editorBody() == body }.getOrDefault(false)

    private fun articleEvents(relay: LoopbackRelay): List<JSONObject> =
        relay.events.map { JSONArray(it).getJSONObject(1) }.filter { it.getInt("kind") == 30023 }

    private fun JSONObject.tag(name: String): String? {
        val tags = getJSONArray("tags")
        for (i in 0 until tags.length()) {
            val t = tags.getJSONArray(i)
            if (t.length() >= 2 && t.getString(0) == name) return t.getString(1)
        }
        return null
    }

    @Test
    fun writeRestorePublishAndEdit() = LoopbackRelay().use { relay ->
        reachFeed()
        runBlocking { entry.session().applyRelays(listOf(relay.url)) }
        val ts = System.currentTimeMillis()
        val title = "Long article $ts"
        assertTrue("about 50 KiB: ${body.length}", body.length in 49_000..52_000)

        // write: title typed, the body pasted in one go
        openOwnArticles()
        rule.onNodeWithTag("articles-write").performClick()
        rule.waitUntil(15_000) { nodes("editor-title").isNotEmpty() }
        rule.onNodeWithTag("editor-title").performTextInput(title)
        rule.onNodeWithTag("editor-body").performTextInput(body)
        rule.waitUntil(10_000) { bodyIsComplete() }

        // leave the app: the screen comes back with all of the text, and the file holds it (ON_STOP saves at once)
        rule.activityRule.scenario.recreate()
        rule.waitUntil(20_000) { nodes("editor-body").isNotEmpty() && bodyIsComplete() }
        rule.onNodeWithTag("editor-title").assertTextEquals(title)
        rule.waitUntil(10_000) { runBlocking { freshStore().list(me) }.singleOrNull()?.body == body }
        val id = runBlocking { freshStore().list(me) }.single().identifier

        // «process death»: the editor and the profile are left (their view models go), a new store reads the folder
        back()
        rule.waitUntil(15_000) { nodes("articles-write").isNotEmpty() && nodes("article-editor").isEmpty() }
        back()
        rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() && nodes("articles-write").isEmpty() }
        val kept = runBlocking { freshStore().load(me, id) }
        assertEquals(title, kept?.title)
        assertEquals(body.length, kept?.body?.length)
        assertEquals(body.takeLast(200), kept?.body?.takeLast(200))

        // the draft is listed and opens complete in a new editor
        openOwnArticles()
        rule.waitUntil(15_000) { nodes("articles-draft-$id").isNotEmpty() }
        assertTrue(rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithTag("articles-draft-$id").performClick()
        rule.waitUntil(15_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals(title) }.isSuccess }
        rule.waitUntil(10_000) { bodyIsComplete() }
        val restored = editorBody()
        assertEquals(body.length, restored.length)
        assertTrue(restored.endsWith(LAST))

        // publish: one kind 30023 with the draft's d, title, published_at and the whole body
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-publish").assertIsEnabled() }.isSuccess }
        Espresso.closeSoftKeyboard()
        rule.onNodeWithTag("editor-publish").performClick()
        rule.waitUntil(30_000) { nodes("share-article-sheet").isNotEmpty() }
        val first = articleEvents(relay).single()
        assertEquals(id, first.tag("d"))
        assertEquals(title, first.tag("title"))
        val publishedAt = first.tag("published_at")
        assertTrue("published_at: $publishedAt", publishedAt?.toLongOrNull() != null)
        assertEquals(body, first.getString("content"))
        rule.onNodeWithTag("share-article-done").performClick()
        rule.waitUntil(15_000) { nodes("articles-write").isNotEmpty() && nodes("article-editor").isEmpty() }
        rule.waitUntil(10_000) { runBlocking { freshStore().list(me) }.isEmpty() }

        // the reader opens it by its address from the own tab: the title and the body's last paragraph
        val coordinate = AddressRef(30023, me, id).coordinate
        rule.waitUntil(15_000) { nodes("address-card-${id.take(8)}").isNotEmpty() }
        assertTrue("no draft row after publish", nodes("articles-draft-$id").isEmpty())
        rule.onNodeWithTag("address-card-${id.take(8)}").performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
        rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("article-body").performScrollToNode(hasText(LAST, substring = true))
        assertTrue(rule.onAllNodes(hasText(LAST, substring = true)).fetchSemanticsNodes().isNotEmpty())
        back()
        rule.waitUntil(15_000) { nodes("article-screen").isEmpty() && nodes("articles-write").isNotEmpty() }

        // edit the title: the same d and published_at go out again, the tab shows one article with the new title, no draft
        val newTitle = "Edited article $ts"
        rule.waitUntil(15_000) { nodes("articles-menu-$coordinate").isNotEmpty() }
        rule.onNodeWithTag("articles-menu-$coordinate").performClick()
        rule.waitUntil(5_000) { nodes("articles-menu-edit").isNotEmpty() }
        rule.onNodeWithTag("articles-menu-edit").performClick()
        rule.waitUntil(15_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals(title) }.isSuccess }
        rule.onNodeWithTag("editor-title").performTextClearance()
        rule.onNodeWithTag("editor-title").performTextInput(newTitle)
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-publish").assertIsEnabled() }.isSuccess }
        Espresso.closeSoftKeyboard()
        rule.onNodeWithTag("editor-publish").performClick()
        rule.waitUntil(30_000) { articleEvents(relay).size == 2 }
        val second = articleEvents(relay)[1]
        assertEquals(id, second.tag("d"))
        assertEquals(newTitle, second.tag("title"))
        assertEquals(publishedAt, second.tag("published_at"))
        assertEquals(body, second.getString("content"))
        rule.waitUntil(15_000) { nodes("articles-write").isNotEmpty() && nodes("article-editor").isEmpty() }
        rule.waitUntil(15_000) { rule.onAllNodesWithText(newTitle).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, nodes("articles-menu-$coordinate").size)
        assertEquals(1, nodes("address-card-${id.take(8)}").size)
        assertTrue("old title gone", rule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty())
        assertTrue("no edit mark", nodes("articles-edited-$id").isEmpty())
        assertTrue("no draft rows", nodesStartingWith("articles-draft-").isEmpty())
        assertTrue("no draft on disk", runBlocking { freshStore().list(me) }.isEmpty())
    }

    private fun tagPrefix(prefix: String) = SemanticsMatcher("tag starts with $prefix") { node ->
        node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }

    private companion object {
        const val LAST = "The closing paragraph of the long article ends here."

        /** About 50 000 bytes of Markdown, the same every run: paragraphs with a heading every ten, then [LAST]. */
        val body: String = buildString {
            var i = 0
            while (length < 50_000) {
                if (i % 10 == 0) append("## Part ${i / 10 + 1}\n\n")
                append("Paragraph ${i + 1} of the long article: plain words that fill a line or two, the way a real text grows.\n\n")
                i++
            }
            append(LAST)
        }
    }
}
