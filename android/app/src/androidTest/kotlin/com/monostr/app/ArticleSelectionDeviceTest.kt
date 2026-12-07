package com.monostr.app

import android.content.ClipboardManager
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.ui.article.ArticleLinkActions
import com.monostr.app.ui.article.ArticleMarkdown
import com.monostr.app.ui.article.ArticleMenuKeys
import com.monostr.app.ui.article.ArticleSelection
import com.monostr.app.ui.article.ArticleTextStyle
import com.monostr.app.ui.article.BlockView
import com.monostr.app.ui.article.RenderContext
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Stands in for the system's floating toolbar, which is no Compose node: keeps what the menu would show. */
internal class RecordingMenu : TextContextMenuProvider {
    @Volatile var components: List<TextContextMenuComponent>? = null
    @Volatile var closed = 0
    private val session = object : TextContextMenuSession { override fun close() { closed++ } }
    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        components = dataProvider.data().components
        try { awaitCancellation() } finally { components = null }
    }
    fun click(key: Any) = (components!!.first { it.key == key } as TextContextMenuItem).onClick(session)
}

/** Backlog 137 trial: the reader's text selects and its menu offers «Copy» and «Quote» only; a link still opens on a tap. */
@RunWith(AndroidJUnit4::class)
class ArticleSelectionDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val blocks = ArticleMarkdown.parse("First paragraph words.\n\n[Example](https://example.com) starts the second one.\n\nThird paragraph.")

    private fun show(menu: RecordingMenu, shown: List<com.monostr.app.ui.article.MdBlock> = blocks, quoteOffered: Boolean = true, onQuote: (String) -> Unit = {}, onUrl: (String) -> Unit = {}) {
        val actions = ArticleLinkActions(onUrl = onUrl, onHashtag = {}, onProfile = {}, onNote = {}, onAddress = {})
        val render = RenderContext(
            text = ArticleTextStyle(Color.Blue, "note", "article", emptyMap(), Color.LightGray), actions = actions, articleId = "a".repeat(64),
            sensitive = false, pictures = emptyList(), onOpenPicture = {}, onOpenProfile = {}, onOpenNote = {}, onHashtag = {}, allowForeign = true,
        )
        rule.setContent {
            CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
                MaterialTheme {
                    ArticleSelection(quoteOffered = quoteOffered, onQuote = onQuote) {
                        LazyColumn { items(shown.size) { BlockView(shown[it], render) } }
                    }
                }
            }
        }
    }

    private fun clipText(): String? {
        var text: String? = null
        rule.runOnUiThread { text = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
        return text
    }

    @Test
    fun aLongPressSelectsAndTheMenuHasCopyAndQuoteOnly() {
        val menu = RecordingMenu()
        var quoted: String? = null
        rule.runOnUiThread { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() }
        show(menu, onQuote = { quoted = it })
        rule.onNodeWithText("First paragraph words.").performTouchInput { longClick(Offset(20f, centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        // separators pass every filter (TextContextMenuBuilderScope.build): the platform's one stays, the toolbar draws it as a group break
        val (entries, others) = menu.components!!.partition { it is TextContextMenuItem }
        assertEquals(emptyList<String>(), others.map { it.javaClass.simpleName }.filter { it != "TextContextMenuSeparator" })
        val items = entries.map { it.key to (it as TextContextMenuItem).label }
        assertEquals(listOf(ArticleMenuKeys.COPY to ctx.getString(R.string.action_copy), ArticleMenuKeys.QUOTE to ctx.getString(R.string.action_quote)), items)
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle { assertEquals("First", quoted) }
        assertEquals(1, menu.closed)
        // «Quote» reads the selection, not the clipboard
        assertNull(clipText())
    }

    @Test
    fun copyPutsThePlainSelectedTextOnTheClipboard() {
        val menu = RecordingMenu()
        rule.runOnUiThread { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() }
        show(menu)
        rule.onNodeWithText("Third paragraph.").performTouchInput { longClick(Offset(20f, centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.COPY) }
        rule.waitUntil(5_000) { clipText() == "Third" }
    }

    @Test
    fun aLinkStillOpensOnATapWithNothingSelected() {
        val menu = RecordingMenu()
        var opened: String? = null
        show(menu, onUrl = { opened = it })
        // the link is the paragraph's first glyphs
        rule.onNodeWithText("Example starts the second one.").performTouchInput { click(Offset(20f, centerY)) }
        rule.runOnIdle { assertEquals("https://example.com", opened) }
        assertNull(menu.components)
    }

    /** Long press at the first node, then drag (the platform extends the selection while the finger stays down) to the second node, and lift. */
    private fun selectAcross(from: String, to: String, endFraction: Float = 0.9f) {
        val a = rule.onNodeWithText(from, substring = true).fetchSemanticsNode().boundsInRoot
        val b = rule.onNodeWithText(to, substring = true).fetchSemanticsNode().boundsInRoot
        rule.onRoot().performTouchInput {
            down(Offset(a.left + 20f, a.center.y))
            advanceEventTime(800)
            moveTo(Offset(b.left + b.width * endFraction, b.center.y))
            advanceEventTime(100)
            up()
        }
    }

    @Test
    fun aSelectionOverTwoBlocksQuotesBothPiecesJoinedWithOneLineBreakInReadingOrder() {
        val menu = RecordingMenu()
        var quoted: String? = null
        show(menu, onQuote = { quoted = it })
        selectAcross("First paragraph words.", "starts the second one.")
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle {
            val lines = quoted!!.split("\n")
            assertEquals(quoted, 2, lines.size)
            assertEquals("First paragraph words.", lines[0])
            assertTrue(quoted, lines[1].startsWith("Example starts"))
        }
    }

    @Test
    fun listMarkersStayOutOfTheSelection() {
        val menu = RecordingMenu()
        var quoted: String? = null
        val list = ArticleMarkdown.parse("- first item\n- second item\n\n1. one\n2. two")
        show(menu, shown = list, onQuote = { quoted = it })
        selectAcross("first item", "two")
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle {
            val lines = quoted!!.split("\n")
            assertEquals(quoted, listOf("first item", "second item", "one", "two"), lines)
        }
    }

    @Test
    fun aLongPressOnAListMarkerSelectsNothing() {
        val menu = RecordingMenu()
        show(menu, shown = ArticleMarkdown.parse("- first item\n- second item"))
        rule.onAllNodesWithText("•").onFirst().performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertNull(menu.components)
    }

    @Test
    fun withQuoteOfferedFalseTheMenuHasCopyOnly() {
        val menu = RecordingMenu()
        show(menu, quoteOffered = false)
        rule.onNodeWithText("First paragraph words.").performTouchInput { longClick(Offset(20f, centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        val keys = menu.components!!.filterIsInstance<TextContextMenuItem>().map { it.key }
        assertEquals(listOf<Any>(ArticleMenuKeys.COPY), keys)
    }

    /** A table cell and a list item are text like a paragraph: a long press selects the word, the menu quotes it. */
    @Test
    fun aTableCellAndAListItemSelect() {
        val menu = RecordingMenu()
        var quoted: String? = null
        show(menu, shown = ArticleMarkdown.parse("| head |\n|---|\n| alpha |\n\n- delta echo"), onQuote = { quoted = it })
        fun quoteByLongPress(word: String): String? {
            quoted = null
            rule.onNodeWithText(word).performTouchInput { longClick(Offset(20.dp.toPx(), centerY)) }
            rule.waitUntil(5_000) { menu.components != null }
            rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
            rule.waitUntil(5_000) { menu.components == null }
            return quoted
        }
        assertEquals("alpha", quoteByLongPress("alpha"))
        assertEquals("delta", quoteByLongPress("delta echo"))
    }

    /** Owner decision: a code block is the article's text too; a long press in it selects, «Copy» and «Quote» carry the code. */
    @Test
    fun aLongPressInACodeBlockSelectsAndQuotesTheCode() {
        val menu = RecordingMenu()
        var quoted: String? = null
        rule.runOnUiThread { ctx.getSystemService(ClipboardManager::class.java).clearPrimaryClip() }
        show(menu, shown = ArticleMarkdown.parse("Before the code.\n\n```kotlin\nval answer = 42\n```"), onQuote = { quoted = it })
        rule.onNodeWithText("val answer = 42").performTouchInput { longClick(Offset(4.dp.toPx(), centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.COPY) }
        rule.waitUntil(5_000) { clipText() == "val" }
        rule.waitUntil(5_000) { menu.components == null }
        rule.onNodeWithText("val answer = 42").performTouchInput { longClick(Offset(4.dp.toPx(), centerY)) }
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle { assertEquals("val", quoted) }
    }

    @Test
    fun aSelectionFromAParagraphIntoACodeBlockCarriesTheCodeAndNoLanguageLabel() {
        val menu = RecordingMenu()
        var quoted: String? = null
        show(menu, shown = ArticleMarkdown.parse("Before the code.\n\n```kotlin\nval answer = 42\n```"), onQuote = { quoted = it })
        selectAcross("Before the code.", "val answer = 42", endFraction = 0.99f)
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle { assertEquals(listOf("Before the code.", "val answer = 42"), quoted!!.split("\n")) }
    }

    /** A wide code block still scrolls sideways under a plain swipe; a long press on what the scroll brought in selects that. */
    @Test
    fun aWideCodeBlockScrollsSidewaysAndItsScrolledInTextSelects() {
        val menu = RecordingMenu()
        var quoted: String? = null
        val line = "start " + "filler ".repeat(40) + "farword"
        show(menu, shown = ArticleMarkdown.parse("```\n$line\n```"), onQuote = { quoted = it })
        // the node's bounds are clipped to the block; its position is where the (scrolled) text starts
        fun shown() = rule.onNodeWithText(line).fetchSemanticsNode().boundsInRoot
        fun start() = rule.onNodeWithText(line).fetchSemanticsNode().positionInRoot.x
        fun swipeBlock() {
            val r = shown()
            rule.onRoot().performTouchInput { swipe(Offset(r.right - 10f, r.center.y), Offset(r.left + 10f, r.center.y), durationMillis = 200) }
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(1_000)
        }
        val before = start()
        swipeBlock()
        var x = start()
        assertTrue("scrolled: $before -> $x", x < before - 100f)
        // a swipe the scroll follows selects nothing; on to the very end, one swipe at a time
        assertNull(menu.components)
        while (true) {
            swipeBlock()
            assertNull(menu.components)
            val now = start()
            if (now >= x - 1f) break
            x = now
        }
        // then a long press on the last word, near the block's right edge
        val r = shown()
        rule.onRoot().performTouchInput { longClick(Offset(r.right - 40.dp.toPx(), r.center.y)) }
        rule.waitUntil(5_000) { menu.components != null }
        rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
        rule.runOnIdle { assertEquals("farword", quoted) }
    }
}
