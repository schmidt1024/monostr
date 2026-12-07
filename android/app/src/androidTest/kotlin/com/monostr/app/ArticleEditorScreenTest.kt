package com.monostr.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.FileArticleDraftStore
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.nav.shareArticle
import com.monostr.app.ui.compose.ComposeScreen
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.semantics.SemanticsProperties
import rust.nostr.sdk.Nip19
import rust.nostr.sdk.Nip19Enum
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import com.monostr.nostr.model.AddressRef
import com.monostr.app.nav.Routes
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.app.ui.article.ArticleEditorScreen
import com.monostr.app.ui.common.LocalRootMessages
import com.monostr.app.ui.common.RootMessages
import com.monostr.app.ui.common.RootSnackbarHost
import com.monostr.app.ui.common.SnackbarSlot
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Keys

/**
 * The article editor on the device, on its real route: Publish follows title and body, the format bar wraps the selection,
 * the preview draws the reader's blocks, and back keeps a draft that opens again. Publish goes only to a [LoopbackRelay].
 */
@RunWith(AndroidJUnit4::class)
class ArticleEditorScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val me = Keys.parse(secret).publicKey().toHex()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    // the app's own folder: a second store on the same files only reads and clears
    private val drafts by lazy { FileArticleDraftStore(ctx.noBackupFilesDir, Dispatchers.IO) }
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    private lateinit var nav: NavHostController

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

    /** The editor's route in a small nav host of its own, over a «home» screen it returns to; the root snackbar host too. */
    private fun openEditor(initialPreview: Boolean = false, start: String? = Routes.articleEditor(), menu: RecordingMenu? = null) {
        reachFeed()
        rule.runOnUiThread {
            rule.activity.setContent {
                MaterialTheme {
                    val snackbar = remember { SnackbarHostState() }
                    val scope = rememberCoroutineScope()
                    val messages = remember { RootMessages(snackbar, scope) }
                    CompositionLocalProvider(LocalRootMessages provides messages, *listOfNotNull(menu?.let { LocalTextContextMenuToolbarProvider provides it }).toTypedArray()) {
                        val controller = rememberNavController()
                        nav = controller
                        NavHost(controller, startDestination = "home") {
                            composable("home") { Box(Modifier.fillMaxSize().testTag("home")) }
                            composable(Routes.ARTICLE_EDITOR, arguments = Routes.articleEditorArguments) {
                                ArticleEditorScreen(onClose = { controller.popBackStack(Routes.ARTICLE_EDITOR, inclusive = true) }, onShare = { controller.shareArticle(it) }, initialPreview = initialPreview)
                            }
                            composable(Routes.COMPOSE, arguments = Routes.composeArguments) { ComposeScreen(onDone = { controller.popBackStack() }) }
                        }
                    }
                    RootSnackbarHost(snackbar, SnackbarSlot.OVER_SYSTEM_BAR)
                }
            }
        }
        rule.waitUntil(10_000) { nodes("home").isNotEmpty() }
        start?.let { navigate(it) }
    }

    private fun navigate(route: String, waitFor: String = "editor-title") {
        rule.runOnUiThread { nav.navigate(route) }
        rule.waitUntil(15_000) { nodes(waitFor).isNotEmpty() }
    }

    private fun typeArticle(title: String, body: String) {
        rule.onNodeWithTag("editor-title").performTextInput(title)
        rule.onNodeWithTag("editor-body").performTextInput(body)
    }

    @Test
    fun titleAndBodyEnablePublish() {
        openEditor()
        rule.onNodeWithTag("editor-publish").assertIsNotEnabled()
        rule.onNodeWithTag("editor-title").performTextInput("A title")
        rule.waitForIdle()
        rule.onNodeWithTag("editor-publish").assertIsNotEnabled()
        rule.onNodeWithTag("editor-body").performTextInput("Some body")
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-publish").assertIsEnabled() }.isSuccess }
    }

    @Test
    fun boldWrapsTheSelection() {
        openEditor()
        rule.onNodeWithTag("editor-body").performTextInput("make this bold")
        rule.onNodeWithTag("editor-body").performTextInputSelection(TextRange(5, 9))
        rule.onNodeWithTag("editor-bar-bold").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-body").assertTextEquals("make **this** bold") }.isSuccess }
        // every button of the bar is there
        listOf("heading", "bold", "italic", "quote", "list", "link", "picture").forEach { assertEquals("bar $it", 1, nodes("editor-bar-$it").size) }
    }

    @Test
    fun previewDrawsTheTitleAndARenderedHeading() {
        openEditor()
        val ts = System.currentTimeMillis()
        typeArticle("Preview $ts", "## Heading $ts\n\nSome **bold** text.")
        rule.onNodeWithTag("editor-mode-preview").performClick()
        rule.waitUntil(10_000) { nodes("editor-preview").isNotEmpty() && rule.onAllNodesWithText("Heading $ts").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("Preview $ts").fetchSemanticsNodes().isNotEmpty())
        assertTrue("no Markdown marks in the preview", rule.onAllNodesWithText("##", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue("no format bar in the preview", nodes("editor-bar-bold").isEmpty())
        rule.onNodeWithTag("editor-mode-write").performClick()
        rule.waitUntil(5_000) { nodes("editor-body").isNotEmpty() }
        rule.onNodeWithTag("editor-body").assertTextEquals("## Heading $ts\n\nSome **bold** text.")
    }

    /** Backlog 137: the reader's text selects, the editor's preview does not: a long press on its paragraph opens no text menu. */
    @Test
    fun thePreviewIsNotSelectable() {
        val menu = RecordingMenu()
        openEditor(menu = menu)
        val ts = System.currentTimeMillis()
        typeArticle("Select $ts", "Paragraph words $ts")
        // positive control: the editor's own text field shows its menu through the same provider, so the harness can see a menu
        rule.onNodeWithTag("editor-body").performTouchInput { longClick(androidx.compose.ui.geometry.Offset(20.dp.toPx(), centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        rule.onNodeWithTag("editor-mode-preview").performClick()
        rule.waitUntil(10_000) { nodes("editor-preview").isNotEmpty() && rule.onAllNodesWithText("Paragraph words $ts").fetchSemanticsNodes().isNotEmpty() }
        // the field is gone, and its menu session with it
        rule.waitUntil(5_000) { menu.components == null }
        rule.onAllNodesWithText("Paragraph words $ts")[0].performTouchInput { longClick(androidx.compose.ui.geometry.Offset(20.dp.toPx(), centerY)) }
        // the provider is called from a coroutine after the press: run the clock well past the long press and the menu dispatch
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals(null, menu.components)
    }

    @Test
    fun backKeepsTheDraftAndReopeningRestoresIt() {
        openEditor()
        val ts = System.currentTimeMillis()
        typeArticle("Draft $ts", "Body $ts")
        Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
        rule.waitUntil(10_000) { nodes("home").isNotEmpty() && nodes("editor-title").isEmpty() }
        rule.waitUntil(10_000) { rule.onAllNodesWithText(ctx.getString(R.string.article_editor_saved)).fetchSemanticsNodes().isNotEmpty() }
        val kept = runBlocking { drafts.list(me) }
        assertEquals(1, kept.size)
        assertEquals("Draft $ts", kept.single().title)
        assertEquals("Body $ts", kept.single().body)

        navigate(Routes.articleEditor(draft = kept.single().identifier))
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals("Draft $ts") }.isSuccess }
        rule.onNodeWithTag("editor-body").assertTextEquals("Body $ts")
    }

    /** Nothing the draft names reaches a relay before Publish: an embedded article is an inert placeholder, not a live card. */
    @Test
    fun previewDrawsAnEmbeddedArticleInert() {
        openEditor()
        val ts = System.currentTimeMillis()
        val naddr = AddressRef(30023, Keys.generate().publicKey().toHex(), "embedded-$ts").toBech32()
        typeArticle("Cards $ts", "Intro $ts\n\nnostr:$naddr")
        rule.onNodeWithTag("editor-mode-preview").performClick()
        rule.waitUntil(10_000) { nodes("article-card-inert").isNotEmpty() }
        assertTrue("no live card", rule.onAllNodes(hasTestTagPrefix("address-card")).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("article-card-inert", useUnmergedTree = true).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        rule.onNodeWithTag("article-card-inert", useUnmergedTree = true).performTouchInput { click() }
        rule.waitForIdle()
        assertEquals("still in the editor", 1, nodes("editor-preview").size)
        assertEquals(Routes.ARTICLE_EDITOR, nav.currentDestination?.route)
    }

    /** A screen restored in «Preview» (process death) parses the draft once it is read, not the empty one before. */
    @Test
    fun aPreviewOpenedWhileLoadingShowsTheDraft() {
        openEditor(initialPreview = true, start = null)
        val ts = System.currentTimeMillis()
        val id = "restored-$ts"
        runBlocking { drafts.save(me, ArticleDraft(id, title = "Restored $ts", body = "## Part $ts\n\nText.", updatedAt = ts / 1000)) }
        navigate(Routes.articleEditor(draft = id), waitFor = "article-editor")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Restored $ts").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithText("Part $ts").fetchSemanticsNodes().isNotEmpty())
    }

    /** A cursor move is no change: leaving after one keeps the draft file as it was. */
    @Test
    fun aCursorMoveDoesNotRewriteTheDraft() {
        openEditor(start = null)
        val id = "cursor-${System.currentTimeMillis()}"
        runBlocking { drafts.save(me, ArticleDraft(id, title = "Kept", body = "Some body text", updatedAt = 1_000)) }
        navigate(Routes.articleEditor(draft = id))
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("editor-body").assertTextEquals("Some body text") }.isSuccess }
        rule.onNodeWithTag("editor-body").performTextInputSelection(TextRange(4))
        rule.waitForIdle()
        Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
        rule.waitUntil(10_000) { nodes("home").isNotEmpty() && nodes("editor-title").isEmpty() }
        assertEquals(1_000L, runBlocking { drafts.load(me, id) }?.updatedAt)
    }

    /** Opens the editor on a [LoopbackRelay] as the only relay, so a publish is accepted and nothing leaves the emulator. */
    private fun withRelay(block: (LoopbackRelay) -> Unit) = LoopbackRelay().use { relay ->
        openEditor(start = null)
        runBlocking { entry.session().applyRelays(listOf(relay.url)) }
        block(relay)
    }

    private fun publishNew(ts: Long) {
        navigate(Routes.articleEditor())
        typeArticle("Shared $ts", "Body $ts")
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-publish").assertIsEnabled() }.isSuccess }
        Espresso.closeSoftKeyboard()
        rule.onNodeWithTag("editor-publish").performClick()
        rule.waitUntil(20_000) { nodes("share-article-sheet").isNotEmpty() }
    }

    @Test
    fun aFirstPublishOffersShareAsNoteWhichOpensTheComposerWithTheCard() = withRelay {
        val ts = System.currentTimeMillis()
        publishNew(ts)
        assertEquals(1, nodes("share-article-done").size)
        rule.onNodeWithTag("share-article-note").performClick()
        rule.waitUntil(15_000) { nodes("compose-text").isNotEmpty() }
        rule.waitUntil(10_000) { nodes("compose-article-card").isNotEmpty() }
        rule.onNodeWithTag("compose-text").assert(hasText("nostr:naddr1", substring = true))
        // the own article's address; the loopback relay is private, so the hint filter rightly names no relay
        val text = rule.onNodeWithTag("compose-text").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(text.startsWith("\n\nnostr:naddr1"))
        val addr = Nip19.fromBech32(text.trim().removePrefix("nostr:")).asEnum() as Nip19Enum.Addr
        assertEquals(30023, addr.coordinate.coordinate().kind().asU16().toInt())
        assertEquals(me, addr.coordinate.coordinate().publicKey().toHex())
        assertTrue("no private relay as hint", addr.coordinate.relays().isEmpty())
        // read only: no click action for a screen reader, and a tap opens nothing, not even the same page again
        rule.onNodeWithTag("compose-article-card", useUnmergedTree = true).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        val composer = nav.currentBackStackEntry?.id
        rule.onNodeWithTag("compose-article-card", useUnmergedTree = true).performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(Routes.COMPOSE, nav.currentDestination?.route)
        assertEquals(composer, nav.currentBackStackEntry?.id)
        assertEquals(1, nodes("compose-text").size)
        // a drag that starts on the card scrolls the composer: words above the link make it longer than the screen
        rule.onNodeWithTag("compose-text").performTextInput("line\n".repeat(60))
        Espresso.closeSoftKeyboard()
        rule.waitForIdle()
        rule.onNodeWithTag("compose-article-card", useUnmergedTree = true).performScrollTo()
        val scroller = rule.onNode(hasAnyDescendant(hasTestTag("compose-text")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        fun offset() = scroller.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue("the composer scrolls at all", before > 0f)
        rule.onNodeWithTag("compose-article-card", useUnmergedTree = true).performTouchInput { swipeDown(startY = height * 0.1f, endY = height * 0.9f) }
        rule.waitForIdle()
        assertTrue("dragged from the card: ${offset()} < $before", offset() < before)
        rule.onNodeWithTag("compose-text").performTextClearance()
        rule.onNodeWithTag("compose-text").performTextInput(text)
        rule.onNodeWithTag("compose-text").performTextInputSelection(TextRange.Zero)
        rule.waitUntil(5_000) { nodes("compose-article-card").isNotEmpty() }
        // the editor is gone from the back stack: back from the composer lands where it was opened from
        assertEquals("home", nav.previousBackStackEntry?.destination?.route)
        assertTrue("no sheet left", nodes("share-article-sheet").isEmpty())
        // words above the link keep the card, removing the link takes it away
        rule.onNodeWithTag("compose-text").performTextInput("My words")
        rule.waitForIdle()
        assertEquals(1, nodes("compose-article-card").size)
        rule.onNodeWithTag("compose-text").performTextClearance()
        rule.waitUntil(5_000) { nodes("compose-article-card").isEmpty() }
    }

    @Test
    fun doneAfterAFirstPublishClosesTheEditor() = withRelay {
        publishNew(System.currentTimeMillis())
        rule.onNodeWithTag("share-article-done").performClick()
        rule.waitUntil(10_000) { nodes("home").isNotEmpty() && nodes("article-editor").isEmpty() }
        assertTrue(nodes("share-article-sheet").isEmpty())
        assertTrue(nodes("compose-text").isEmpty())
    }

    @Test
    fun publishingAnEditClosesWithoutTheSheet() = withRelay {
        val ts = System.currentTimeMillis()
        val d = "edit-$ts"
        val event = EventBuilder(Kind(30023u), "Old body $ts").tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Edited $ts"))))
            .signWithKeys(Keys.parse(secret))
        runBlocking { entry.session().requireReady().engine.save(event) }
        navigate(Routes.articleEditor(edit = AddressRef(30023, me, d).toBech32()))
        rule.waitUntil(15_000) { runCatching { rule.onNodeWithTag("editor-title").assertTextEquals("Edited $ts") }.isSuccess }
        rule.onNodeWithTag("editor-body").performTextInput(" more")
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("editor-publish").assertIsEnabled() }.isSuccess }
        Espresso.closeSoftKeyboard()
        rule.onNodeWithTag("editor-publish").performClick()
        rule.waitUntil(20_000) { nodes("home").isNotEmpty() && nodes("article-editor").isEmpty() }
        assertTrue("no sheet after an edit", nodes("share-article-sheet").isEmpty())
    }

    private fun hasTestTagPrefix(prefix: String) = SemanticsMatcher("tag starts with $prefix") { node ->
        node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }
}
