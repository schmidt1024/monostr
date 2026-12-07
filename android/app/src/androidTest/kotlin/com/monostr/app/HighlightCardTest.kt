package com.monostr.app

import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.translate.TranslationState
import com.monostr.app.ui.common.LocalNoteTranslator
import com.monostr.app.ui.common.LocalQuoteLoader
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.common.NoteTranslator
import com.monostr.app.ui.common.QuoteCard
import com.monostr.app.ui.common.QuoteLoader
import com.monostr.app.ui.common.QuoteUi
import com.monostr.nostr.repo.QuoteRepository
import com.monostr.nostr.repo.QuoteResult
import kotlinx.coroutines.CompletableDeferred
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.media.MediaSettings
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Highlight
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.PostKinds
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.NostrProfileRepository
import com.monostr.nostr.repo.NostrQuoteRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.io.File

/**
 * Backlog 137, part 1: the highlight card. Comment, passage (plain text beside an accent bar, cut like a note) and one source
 * card: the article card, the quote card or a url row. Stateless with fakes, except where a quote card has to load a signed event.
 */
@RunWith(AndroidJUnit4::class)
class HighlightCardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val id = "9".repeat(64)
    private val id8 = id.take(8)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    private fun prefixed(prefix: String) = rule.onAllNodes(
        SemanticsMatcher("tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true },
        useUnmergedTree = true,
    ).fetchSemanticsNodes()

    /** Card roots only: the tags of a card's inner states (loading, missing, its picture) start the same. */
    private val innerTags = listOf("address-card-loading", "address-card-muted", "address-card-missing", "address-card-status", "address-card-media", "quote-muted-", "quote-word-muted-", "quote-zap-", "quote-media-")
    private fun cards(prefix: String) = prefixed(prefix).filter { n -> val tag = n.config[SemanticsProperties.TestTag]; innerTags.none { tag.startsWith(it) } }

    @Before fun resetReveals() { MediaReveals.resetForTests() }

    private fun highlight(
        passage: String = "the passage", comment: String? = "my comment", addressRef: AddressRef? = null, quotedId: String? = null,
        url: String? = null, contentWarning: String? = null, noteId: String = id,
    ) = Note(
        noteId, alice, passage, 1000, PostKinds.HIGHLIGHT, null, null, null, emptyList(),
        displayContent = comment.orEmpty(), addressRef = addressRef, quotedId = quotedId, contentWarning = contentWarning, noPreview = true,
        highlight = Highlight(passage, comment, url),
    )

    private fun set(
        note: Note, detail: Boolean = false, onOpen: () -> Unit = {}, opened: MutableList<String> = ArrayList(),
        translator: NoteTranslator? = null, loader: QuoteLoader? = null, direction: LayoutDirection = LayoutDirection.Ltr,
        author: Profile = Profile.empty(alice), menu: com.monostr.app.ui.common.NoteMenu? = null,
    ) {
        val uris = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        rule.setContent {
            CompositionLocalProvider(
                LocalMediaSettings provides MediaSettings(mediaOnTap = false), LocalUriHandler provides uris,
                LocalNoteTranslator provides translator, LocalQuoteLoader provides loader, LocalLayoutDirection provides direction,
            ) {
                MaterialTheme { NoteCard(NoteUi(note, author, Profile.empty(alice)), onOpen = onOpen, onOpenProfile = {}, onReply = {}, onLike = {}, onRepost = {}, detail = detail, menu = menu) }
            }
        }
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = ArrayList<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    fun aHighlightShowsCommentPassageAndArticleCard() {
        set(highlight(addressRef = AddressRef(30023, bob, "my-article")))
        rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("address-card-my-artic", useUnmergedTree = true).assertIsDisplayed()
        // the order: comment, passage, source
        val comment = nodes("note-text-$id8").single().boundsInRoot
        val passage = nodes("highlight-passage-$id8").single().boundsInRoot
        val source = nodes("address-card-my-artic").single().boundsInRoot
        assertTrue(comment.bottom <= passage.top)
        assertTrue(passage.bottom <= source.top)
    }

    @Test
    fun thePassageIsReadAsAHighlightedPassageNotAsTheAuthorsWords() {
        set(highlight())
        val description = nodes("highlight-passage-$id8").single().config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue(description, description.startsWith(ctx.getString(R.string.highlight_passage)))
        assertTrue(description, description.contains("the passage"))
    }

    private fun passageDescription() = nodes("highlight-passage-$id8").single().config[SemanticsProperties.ContentDescription].joinToString()

    @Test
    fun aCollapsedPassageAnnouncesNoMoreThanItShows() {
        val passage = (1..1000).joinToString(" ") { "w$it" }
        // in a scrolling list as in a feed: a screen-high box would cut (and ellipsize) the expanded text by its height
        val note = highlight(passage = passage, comment = null)
        rule.setContent {
            CompositionLocalProvider(LocalMediaSettings provides MediaSettings(mediaOnTap = false)) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        NoteCard(NoteUi(note, Profile.empty(alice), Profile.empty(alice)), onOpen = {}, onOpenProfile = {}, onReply = {}, onLike = {}, onRepost = {})
                    }
                }
            }
        }
        rule.onNodeWithTag("highlight-more-$id8", useUnmergedTree = true).assertIsDisplayed()
        val collapsed = passageDescription()
        assertTrue(collapsed, collapsed.startsWith(ctx.getString(R.string.highlight_passage) + ", w1 w2"))
        // TalkBack reads what the ten lines show, not the thousand words behind «Show more»
        assertFalse(collapsed, collapsed.contains("w1000"))
        assertTrue(collapsed, collapsed.endsWith("…"))
        rule.onNodeWithTag("highlight-more-$id8", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(ctx.getString(R.string.highlight_passage) + ", " + passage, passageDescription())
    }

    @Test
    fun theUrlRowIsAButtonThatSaysItOpensTheLink() {
        set(highlight(url = "https://ex.com/a"))
        val row = rule.onNodeWithTag("highlight-url-$id8").fetchSemanticsNode().config
        assertEquals(androidx.compose.ui.semantics.Role.Button, row[SemanticsProperties.Role])
        assertEquals(ctx.getString(R.string.highlight_open_link), row[SemanticsActions.OnClick].label)
    }

    @Test
    fun thePassageHasNoLinks() {
        val passage = "see https://x.org and nostr:npub1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq"
        var opened = 0
        val uris = ArrayList<String>()
        set(highlight(passage = passage, comment = null), onOpen = { opened++ }, opened = uris)
        rule.onNodeWithText(passage, useUnmergedTree = true).assertIsDisplayed()
        // plain text: not one link annotation in what is drawn
        val drawn = nodes("highlight-passage-$id8").single().config[SemanticsProperties.Text].single()
        assertEquals(passage, drawn.text)
        assertEquals(0, drawn.getLinkAnnotations(0, drawn.length).size)
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
        assertEquals(emptyList<String>(), uris)
    }

    @Test
    fun aHundredThousandCharacterPassageWithoutSpacesShowsCollapsed() {
        set(highlight(passage = "a".repeat(100_000), comment = null))
        rule.onNodeWithTag("highlight-more-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("highlight-more-$id8", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(0, nodes("highlight-more-$id8").size)
    }

    @Test
    fun aUrlSourceOpensThroughTheLinkHandler() {
        val uris = ArrayList<String>()
        set(highlight(url = "https://ex.com/a/b?q=1"), opened = uris)
        rule.onNodeWithTag("highlight-url-$id8", useUnmergedTree = true).assertIsDisplayed()
        // host and path are two texts of one row (merged): read together they are the shown url
        val texts = rule.onNodeWithTag("highlight-url-$id8").fetchSemanticsNode().config[SemanticsProperties.Text]
        assertEquals("ex.com/a/b", texts.joinToString("") { it.text })
        rule.onNodeWithTag("highlight-url-$id8").performClick()
        rule.waitForIdle()
        assertEquals(listOf("https://ex.com/a/b?q=1"), uris)
    }

    @Test
    fun aLongHostIsNeverCutOnlyThePath() {
        // wider than the row: the host wraps whole, the path gets no room at all
        val host = "averyveryverylongsubdomainnameforatest.example-domain.org"
        set(highlight(url = "https://$host/" + "segment/".repeat(20) + "end"))
        val hostNode = nodes("highlight-url-host-$id8").single()
        assertEquals(host, hostNode.config[SemanticsProperties.Text].joinToString("") { it.text })
        layoutOf(hostNode).let { assertFalse(it.isLineEllipsized(it.lineCount - 1)); assertTrue(it.lineCount > 1) }
        val path = nodes("highlight-url-path-$id8").single()
        assertEquals(1, layoutOf(path).lineCount)
        assertTrue("${hostNode.boundsInRoot} ${path.boundsInRoot}", path.boundsInRoot.width == 0f || hostNode.boundsInRoot.right <= path.boundsInRoot.left + 0.5f)
    }

    @Test
    fun aHostThatFitsKeepsItsLineAndThePathIsCut() {
        val host = "news.example-domain.org"
        set(highlight(url = "https://$host/" + "segment/".repeat(20) + "end"))
        val hostNode = nodes("highlight-url-host-$id8").single()
        assertEquals(host, hostNode.config[SemanticsProperties.Text].joinToString("") { it.text })
        assertEquals(1, layoutOf(hostNode).lineCount)
        layoutOf(hostNode).let { assertFalse(it.isLineEllipsized(it.lineCount - 1)) }
        val path = nodes("highlight-url-path-$id8").single()
        // cut in the string as a note's link is (the host never), then held to one line
        assertTrue(path.config[SemanticsProperties.Text].joinToString("") { it.text }.endsWith("…"))
        assertEquals(1, layoutOf(path).lineCount)
        assertTrue("${hostNode.boundsInRoot} ${path.boundsInRoot}", hostNode.boundsInRoot.right <= path.boundsInRoot.left + 0.5f)
        assertEquals(hostNode.boundsInRoot.top, path.boundsInRoot.top, 2f)
    }

    @Test
    fun aRightToLeftPathCannotMoveTheHostEvenInARightToLeftLayout() {
        set(highlight(url = "https://ex.com/אבג/x"), direction = LayoutDirection.Rtl)
        val host = nodes("highlight-url-host-$id8").single()
        val path = nodes("highlight-url-path-$id8").single()
        assertEquals("ex.com", host.config[SemanticsProperties.Text].joinToString("") { it.text })
        // host first, on the left, whatever the path's letters and the layout's direction
        assertTrue("${host.boundsInRoot} ${path.boundsInRoot}", host.boundsInRoot.right <= path.boundsInRoot.left + 0.5f)
    }

    @Test
    fun aUrlWithARightToLeftOverrideDrawsNoRowAndOpensNothing() {
        val uris = ArrayList<String>()
        set(highlight(url = "https://ex.com/‮gnp.exe"), opened = uris)
        assertEquals(0, prefixed("highlight-url-").size)
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(emptyList<String>(), uris)
    }

    @Test
    fun anESourceShowsTheQuoteCard() {
        val src = "c".repeat(64)
        set(highlight(quotedId = src))
        rule.onNodeWithTag("quote-${src.take(8)}", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aSensitiveHighlightCoversItsPassageAndItsSource() {
        set(highlight(passage = "secret passage", addressRef = AddressRef(30023, bob, "my-article"), contentWarning = "spoilers"))
        rule.onNodeWithTag("highlight-cover-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("spoilers", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("secret passage"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, prefixed("address-card-").size)
        // the comment stays, as a sensitive note's text does
        rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("highlight-cover-$id8", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("secret passage", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("address-card-my-artic", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, nodes("highlight-cover-$id8").size)
    }

    @Test
    fun theCommentDrawsNoCardOfItsOwn() {
        val comment = "look nostr:nevent1qqsrhuxx8l9ex335q7he0f09aej04zpazpl0ne2cgukyawd24mayt8gzyqa72e9hqyhpcm4ftx3nqq https://192.0.2.1/a.jpg"
        set(highlight(comment = comment, addressRef = AddressRef(30023, bob, "my-article")))
        assertEquals(1, cards("address-card-").size)
        assertEquals(0, cards("quote-").size)
        assertEquals(0, prefixed("note-media-").size)
    }

    @Test
    fun aRepostedHighlightShowsThePassageAsAQuoteUnderTheRepostLine() {
        val repost = Note("4".repeat(64), bob, "", 1100, 16, null, null, highlight(), emptyList(), repostedId = id, repostedKind = PostKinds.HIGHLIGHT)
        rule.setContent {
            CompositionLocalProvider(LocalMediaSettings provides MediaSettings(mediaOnTap = false)) {
                MaterialTheme { NoteCard(NoteUi(repost, Profile.empty(bob).copy(name = "bobby"), Profile.empty(alice)), onOpen = {}, onOpenProfile = {}, onReply = {}, onLike = {}, onRepost = {}) }
            }
        }
        val line = rule.onNodeWithText(ctx.getString(R.string.note_reposted_by, "bobby"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(line.bottom <= nodes("highlight-passage-$id8").single().boundsInRoot.top)
    }

    @Test
    fun anUnsplittableTranslationShowsTheOriginals() {
        set(highlight(), translator = StubTranslator(TranslationState.Shown("ONE BLOCK", "host")))
        rule.onNodeWithText("my comment", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("the passage", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("ONE BLOCK"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aSplitTranslationShowsCommentAndPassageTranslated() {
        set(highlight(), translator = StubTranslator(TranslationState.Shown("MEIN KOMMENTAR\n\nDIE STELLE", "host")))
        rule.onNodeWithText("MEIN KOMMENTAR", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("DIE STELLE", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("the passage"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun theOpenedHighlightShowsCommentPassageAndSource() {
        set(highlight(passage = "a".repeat(100_000), url = "https://ex.com/a"), detail = true)
        rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
        // the opened note is not cut
        assertEquals(0, nodes("highlight-more-$id8").size)
        rule.onNodeWithTag("highlight-url-$id8", useUnmergedTree = true).assertExists()
    }

    /** A signed 9802 and its source through the real rust-nostr build and a real database, as [MediaPostQuoteDeviceTest] does. */
    private class Engine(name: String) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "$name-${System.nanoTime()}").apply { mkdirs() }
        val engine = runBlocking { NostrEngine.create(dir.absolutePath, LocalSigner(Keys.generate().secretKey().toHex()), emptyList()) }
        fun close() { runBlocking { engine.close() }; dir.deleteRecursively() }
    }

    @Test
    fun aQuotedHighlightShowsItsPassageAsAQuoteAndNoNestedCard() {
        val e = Engine("hl-quote")
        try {
            val alice = Keys.generate()
            val event = EventBuilder(Kind(PostKinds.HIGHLIGHT.toUShort()), "quoted passage").tags(listOf(
                Tag.parse(listOf("comment", "quoted comment")),
                Tag.parse(listOf("a", "30023:${"b".repeat(64)}:my-article")),
            )).signWithKeys(alice)
            runBlocking { e.engine.save(event) }
            val hid = event.id().toHex()
            val loader = QuoteLoader(NostrQuoteRepository(e.engine), NostrProfileRepository(e.engine))
            rule.setContent {
                CompositionLocalProvider(LocalQuoteLoader provides loader, LocalMediaSettings provides MediaSettings(mediaOnTap = false)) {
                    MaterialTheme { QuoteCard(hid, emptyList(), emptyMap(), onOpenNote = {}, onOpenProfile = {}) }
                }
            }
            val h8 = hid.take(8)
            rule.waitUntil(10_000) { nodes("highlight-passage-$h8").isNotEmpty() }
            rule.onNodeWithText("quoted passage", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithText("quoted comment", useUnmergedTree = true).assertIsDisplayed()
            val card = nodes("quote-$h8").single().boundsInRoot
            val passage = nodes("highlight-passage-$h8").single().boundsInRoot
            assertTrue(card.contains(passage.topLeft) && card.contains(passage.bottomRight.copy(x = passage.right - 1, y = passage.bottom - 1)))
            // a quote card never nests a card
            assertEquals(0, prefixed("address-card-").size)
            assertEquals(1, cards("quote-").size)
        } finally {
            e.close()
        }
    }

    @Test
    fun aLateKnownMutedSourceAuthorHidesThePassage() {
        val e = Engine("hl-muted")
        try {
            val carol = Keys.generate()
            val source = EventBuilder.textNote("words of a muted account").signWithKeys(carol)
            runBlocking { e.engine.save(source) }
            val src = source.id().toHex()
            val muted = MutableStateFlow(setOf(carol.publicKey().toHex()))
            val loader = QuoteLoader(NostrQuoteRepository(e.engine), NostrProfileRepository(e.engine), muted)
            // no author hint and no p tag: only the loaded source tells who wrote it
            set(highlight(passage = "words of a muted account", quotedId = src), loader = loader)
            rule.waitUntil(10_000) { nodes("quote-muted-${src.take(8)}").isNotEmpty() }
            rule.waitForIdle()
            assertEquals(0, nodes("highlight-passage-$id8").size)
            assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("words of a muted account"), useUnmergedTree = true).fetchSemanticsNodes().size)
            // the comment, the highlighter's own words, stays
            rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            e.close()
        }
    }

    @Test
    fun aCachedMutedSourceNeverDrawsThePassageNotEvenOnTheFirstFrame() {
        val e = Engine("hl-cached-muted")
        try {
            val carol = Keys.generate()
            val source = EventBuilder.textNote("words of a muted account").signWithKeys(carol)
            runBlocking { e.engine.save(source) }
            val src = source.id().toHex()
            val loader = QuoteLoader(NostrQuoteRepository(e.engine), NostrProfileRepository(e.engine), MutableStateFlow(setOf(carol.publicKey().toHex())))
            // a row scrolled back into view: the loader has answered for this source before
            assertTrue(runBlocking { loader.load(src, emptyList()) } is QuoteUi.Muted)
            rule.mainClock.autoAdvance = false
            set(highlight(passage = "words of a muted account", quotedId = src), loader = loader)
            assertEquals(0, nodes("highlight-passage-$id8").size)
            rule.onNodeWithTag("quote-muted-${src.take(8)}", useUnmergedTree = true).assertExists()
            rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertExists()
            rule.mainClock.advanceTimeBy(1_000)
            assertEquals(0, nodes("highlight-passage-$id8").size)
        } finally {
            rule.mainClock.autoAdvance = true
            e.close()
        }
    }

    @Test
    fun aCachedFoundSourceDrawsThePassageOnTheFirstFrame() {
        val e = Engine("hl-cached-found")
        try {
            val dave = Keys.generate()
            val source = EventBuilder.textNote("a fine article line").signWithKeys(dave)
            runBlocking { e.engine.save(source) }
            val src = source.id().toHex()
            val loader = QuoteLoader(NostrQuoteRepository(e.engine), NostrProfileRepository(e.engine))
            assertTrue(runBlocking { loader.load(src, emptyList()) } is QuoteUi.Found)
            rule.mainClock.autoAdvance = false
            set(highlight(passage = "a fine article line", quotedId = src), loader = loader)
            rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertExists()
        } finally {
            rule.mainClock.autoAdvance = true
            e.close()
        }
    }

    /** A source the relays have not answered for yet: [answer] gives the answer. */
    private class PendingQuotes : QuoteRepository {
        val answer = CompletableDeferred<QuoteResult>()
        override fun cached(id: String, author: String?): QuoteResult? = null
        override suspend fun get(id: String, hints: List<String>, author: String?, guesses: List<String>): QuoteResult = answer.await()
    }

    private val menu = com.monostr.app.ui.common.NoteMenu(link = { "nostr:x" }, delete = {})

    private fun heldBack(sourceAuthor: Keys, muted: Set<String>, comment: String? = "my comment", answer: QuoteResult? = null): Pair<PendingQuotes, String> {
        val e = Engine("hl-held")
        engines += e
        val src = "d".repeat(64)
        val quotes = PendingQuotes()
        val loader = QuoteLoader(quotes, NostrProfileRepository(e.engine), MutableStateFlow(muted))
        set(highlight(passage = "the held passage", comment = comment, quotedId = src), loader = loader, menu = menu)
        // nothing proves yet that the source is not by a muted account: the passage waits, the highlighter's comment does not
        assertEquals(0, nodes("highlight-passage-$id8").size)
        if (comment != null) rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
        // «Copy text» copies what the card shows: the comment alone while the passage waits
        if (comment != null) assertEquals(comment, copyText())
        val author = sourceAuthor.publicKey().toHex()
        quotes.answer.complete(answer ?: QuoteResult.Found(Note(src, author, "the held passage and more", 900, 1, null, null, null, emptyList())))
        return quotes to src
    }

    /** Opens the card's menu and taps «Copy text»; the clipboard's text, or null when the menu has no such item. */
    private fun copyText(): String? {
        val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
        rule.runOnUiThread { clipboard.clearPrimaryClip() }
        rule.onNodeWithTag("note-menu-$id8").performClick()
        rule.waitForIdle()
        if (nodes("note-menu-copy-text").isEmpty()) {
            androidx.test.espresso.Espresso.pressBack()
            rule.waitForIdle()
            return null
        }
        rule.onNodeWithTag("note-menu-copy-text").performClick()
        var text: String? = null
        rule.waitUntil(5_000) { rule.runOnUiThread { text = clipboard.primaryClip?.getItemAt(0)?.text?.toString() }; text != null }
        return text
    }

    @Test
    fun copyTextCopiesCommentAndPassageOnceThePassageShows() {
        heldBack(Keys.generate(), emptySet())
        rule.waitUntil(10_000) { nodes("highlight-passage-$id8").isNotEmpty() }
        assertEquals("my comment\n\nthe held passage", copyText())
    }

    @Test
    fun copyTextCopiesTheCommentAloneWhenTheSourceIsMuted() {
        val carol = Keys.generate()
        val (_, src) = heldBack(carol, setOf(carol.publicKey().toHex()))
        rule.waitUntil(10_000) { nodes("quote-muted-${src.take(8)}").isNotEmpty() }
        rule.waitForIdle()
        assertEquals("my comment", copyText())
    }

    @Test
    fun copyTextCopiesThePassageOnceTheSourceIsNotFound() {
        heldBack(Keys.generate(), emptySet(), answer = QuoteResult.Missing)
        rule.waitUntil(10_000) { nodes("highlight-passage-$id8").isNotEmpty() }
        assertEquals("my comment\n\nthe held passage", copyText())
    }

    @Test
    fun withoutACommentAPassageShownAfterNotFoundIsCopiedAlone() {
        heldBack(Keys.generate(), emptySet(), comment = null, answer = QuoteResult.Missing)
        rule.waitUntil(10_000) { nodes("highlight-passage-$id8").isNotEmpty() }
        assertEquals("the held passage", copyText())
    }

    @Test
    fun withoutACommentAWaitingPassageOffersNoCopyText() {
        val e = Engine("hl-held-nocomment")
        engines += e
        val loader = QuoteLoader(PendingQuotes(), NostrProfileRepository(e.engine))
        set(highlight(passage = "the held passage", comment = null, quotedId = "d".repeat(64)), loader = loader, menu = menu)
        assertEquals(0, nodes("highlight-passage-$id8").size)
        assertNull(copyText())
    }

    @Test
    fun anArticleHighlightCopiesCommentAndPassage() {
        set(highlight(addressRef = AddressRef(30023, bob, "my-article")), menu = menu)
        assertEquals("my comment\n\nthe passage", copyText())
    }

    private val engines = ArrayList<Engine>()

    @org.junit.After fun closeEngines() { engines.forEach { it.close() }; engines.clear() }

    @Test
    fun anUnansweredSourceHoldsThePassageBackUntilItIsFound() {
        heldBack(Keys.generate(), emptySet())
        rule.waitUntil(10_000) { nodes("highlight-passage-$id8").isNotEmpty() }
        rule.onNodeWithTag("highlight-passage-$id8", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun anUnansweredSourceThatTurnsOutMutedNeverShowsThePassage() {
        val carol = Keys.generate()
        val (_, src) = heldBack(carol, setOf(carol.publicKey().toHex()))
        rule.waitUntil(10_000) { nodes("quote-muted-${src.take(8)}").isNotEmpty() }
        rule.waitForIdle()
        assertEquals(0, nodes("highlight-passage-$id8").size)
        rule.onNodeWithTag("note-text-$id8", useUnmergedTree = true).assertIsDisplayed()
    }

    /**
     * Final review, finding 1: a highlight quoted by a note, whose `e` source names no author (no hint, no `p`). The quoted
     * highlight loads at once; its source waits for [answer]. [answered] turns true once the source's load returned.
     */
    private class QuotedSourceQuotes(private val quoted: Note) : QuoteRepository {
        val answer = CompletableDeferred<QuoteResult>()
        @Volatile var answered = false
        override fun cached(id: String, author: String?): QuoteResult? = null
        override suspend fun get(id: String, hints: List<String>, author: String?, guesses: List<String>): QuoteResult =
            if (id == quoted.id) QuoteResult.Found(quoted) else answer.await().also { answered = true }
    }

    private val sourceId = "d".repeat(64)

    /** Shows the quote card of a hintless-sourced highlight; checks the passage is held back while the source is unknown, the comment is not. */
    private fun quotedHintless(muted: Set<String>): Pair<QuotedSourceQuotes, String> {
        val e = Engine("hl-quoted-source")
        engines += e
        val event = EventBuilder(Kind(PostKinds.HIGHLIGHT.toUShort()), "words of the source").tags(listOf(
            Tag.parse(listOf("comment", "quoted comment")), Tag.parse(listOf("e", sourceId)),
        )).signWithKeys(Keys.generate())
        val quoted = com.monostr.nostr.model.NoteMapper.note(event, withQuote = false)!!
        val quotes = QuotedSourceQuotes(quoted)
        val loader = QuoteLoader(quotes, NostrProfileRepository(e.engine), MutableStateFlow(muted))
        rule.setContent {
            CompositionLocalProvider(LocalQuoteLoader provides loader, LocalMediaSettings provides MediaSettings(mediaOnTap = false)) {
                MaterialTheme { QuoteCard(quoted.id, emptyList(), emptyMap(), onOpenNote = {}, onOpenProfile = {}) }
            }
        }
        val h8 = quoted.id.take(8)
        rule.waitUntil(10_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("quoted comment"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        // nothing proves yet that the source is not by a muted account: no passage, the highlighter's comment shows
        assertEquals(0, nodes("highlight-passage-$h8").size)
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("words of the source", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("quoted comment", useUnmergedTree = true).assertIsDisplayed()
        return quotes to h8
    }

    private fun sourceBy(author: Keys) = QuoteResult.Found(Note(sourceId, author.publicKey().toHex(), "words of the source", 900, 1, null, null, null, emptyList()))

    @Test
    fun aQuotedHighlightOfAMutedAccountsHintlessSourceNeverDrawsThePassage() {
        val carol = Keys.generate()
        val (quotes, h8) = quotedHintless(setOf(carol.publicKey().toHex()))
        quotes.answer.complete(sourceBy(carol))
        rule.waitUntil(10_000) { quotes.answered }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(0, nodes("highlight-passage-$h8").size)
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("words of the source", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("quoted comment", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aQuotedHighlightOfAnotherAccountsHintlessSourceDrawsThePassageOnceLoaded() {
        val (quotes, h8) = quotedHintless(emptySet())
        quotes.answer.complete(sourceBy(Keys.generate()))
        rule.waitUntil(10_000) { nodes("highlight-passage-$h8").isNotEmpty() }
        rule.onNodeWithTag("highlight-passage-$h8", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aQuotedHighlightWhoseSourceIsNotFoundDrawsThePassageOnceTheLookupFinished() {
        // held back while the lookup runs (checked in quotedHintless), drawn once it finished with «not found», as on the feed card
        val (quotes, h8) = quotedHintless(emptySet())
        quotes.answer.complete(QuoteResult.Missing)
        rule.waitUntil(10_000) { nodes("highlight-passage-$h8").isNotEmpty() }
        rule.onNodeWithTag("highlight-passage-$h8", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("quoted comment", useUnmergedTree = true).assertIsDisplayed()
    }

    /** Second fix N1: records the guesses each lookup gets; the quoted highlight loads, its source is nowhere. */
    private class GuessRecordingQuotes(private val quoted: Note) : QuoteRepository {
        val guesses = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        override fun cached(id: String, author: String?): QuoteResult? = null
        override suspend fun get(id: String, hints: List<String>, author: String?, guesses: List<String>): QuoteResult {
            this.guesses[id] = guesses
            return if (id == quoted.id) QuoteResult.Found(quoted) else QuoteResult.Missing
        }
    }

    /** A quoted highlight whose `e` source names a stranger-chosen `p`, in a place that allows foreign hints or not (a message). */
    private fun quotedSourceGuesses(foreign: Boolean): Pair<List<String>?, String> {
        val e = Engine("hl-guesses")
        engines += e
        val chosen = Keys.generate().publicKey().toHex()
        val event = EventBuilder(Kind(PostKinds.HIGHLIGHT.toUShort()), "words of the source").tags(listOf(
            Tag.parse(listOf("comment", "quoted comment")), Tag.parse(listOf("e", sourceId)), Tag.parse(listOf("p", chosen)),
        )).signWithKeys(Keys.generate())
        val quoted = com.monostr.nostr.model.NoteMapper.note(event, withQuote = false)!!
        val quotes = GuessRecordingQuotes(quoted)
        val loader = QuoteLoader(quotes, NostrProfileRepository(e.engine))
        rule.setContent {
            CompositionLocalProvider(
                LocalQuoteLoader provides loader, LocalMediaSettings provides MediaSettings(mediaOnTap = false),
                com.monostr.app.ui.common.LocalAllowForeign provides foreign,
            ) {
                MaterialTheme { QuoteCard(quoted.id, emptyList(), emptyMap(), onOpenNote = {}, onOpenProfile = {}) }
            }
        }
        rule.waitUntil(10_000) { quotes.guesses.containsKey(sourceId) }
        // the source is not local and no relay has it: once that lookup finished the passage shows, either way
        rule.waitUntil(10_000) { nodes("highlight-passage-${quoted.id.take(8)}").isNotEmpty() }
        rule.onNodeWithText("quoted comment", useUnmergedTree = true).assertIsDisplayed()
        return quotes.guesses[sourceId] to chosen
    }

    @Test
    fun aQuotedHighlightInAMessageAsksNoRelaysOfThePeopleItsSenderNamed() {
        val (guesses, _) = quotedSourceGuesses(foreign = false)
        assertEquals(emptyList<String>(), guesses)
    }

    @Test
    fun aQuotedHighlightElsewhereAsksTheRelaysOfItsSourceAuthors() {
        val (guesses, chosen) = quotedSourceGuesses(foreign = true)
        assertEquals(listOf(chosen), guesses)
    }

    private class StubTranslator(state: TranslationState) : NoteTranslator {
        private val flow = MutableStateFlow(state)
        override fun state(noteId: String): StateFlow<TranslationState> = flow
        override fun prepare(noteId: String, content: String, label: String?) {}
        override fun translate(noteId: String) {}
        override fun showOriginal(noteId: String) {}
        override fun showTranslation(noteId: String) {}
        override fun withConsent(action: () -> Unit) { action() }
    }
}
