package com.monostr.app.ui.article

import android.content.ClipData
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.monostr.app.R
import com.monostr.app.translate.ArticleTranslationUi
import com.monostr.app.translate.TranslationState
import kotlinx.coroutines.launch

/** The keys of the reader's own menu items; the filter keeps these and drops the platform's. */
internal object ArticleMenuKeys {
    val COPY: Any = Any()
    val QUOTE: Any = Any()
}

/** Plain text of the selection's pieces: each trimmed, blank ones dropped, joined with "\n". */
internal fun selectionPassage(texts: List<AnnotatedString>): String =
    texts.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

/** True exactly when the reader shows the original blocks: a quote of translated text would not match the article's words. */
internal fun quoteOffered(translation: ArticleTranslationUi, blockCount: Int): Boolean =
    !(translation.blocks?.size == blockCount && translation.row !is TranslationState.Original)

/** Backlog 137: the reader's text selects; its menu has «Copy» (plain text to the clipboard) and, when [quoteOffered], «Quote». */
@Composable
internal fun ArticleSelection(quoteOffered: Boolean, onQuote: (String) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberSelectionState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copyLabel = stringResource(R.string.action_copy)
    val quoteLabel = stringResource(R.string.action_quote)
    val quote by rememberUpdatedState(onQuote)
    val menu = modifier
        .appendTextContextMenuComponents {
            item(ArticleMenuKeys.COPY, copyLabel) {
                val text = selectionPassage(state.selectedTexts)
                // plain text only: no spans or link targets reach other apps
                if (text.isNotEmpty()) scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", text))) }
                close()
                state.clear()
            }
            if (quoteOffered) item(ArticleMenuKeys.QUOTE, quoteLabel) {
                // read from the selection itself, so «Quote» leaves the clipboard alone
                val text = selectionPassage(state.selectedTexts)
                close()
                state.clear()
                if (text.isNotEmpty()) quote(text)
            }
        }
        // the platform's Copy, Select all and text-classifier actions go: two choices, and «Open» would skip the link prompt
        .filterTextContextMenuComponents { it.key == ArticleMenuKeys.COPY || it.key == ArticleMenuKeys.QUOTE }
    SelectionContainer(state = state, modifier = menu) { content() }
}
