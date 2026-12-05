package com.monostr.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.monostr.app.R
import com.monostr.app.ui.theme.Spacing

// the thread line runs through the middle of the list card's avatar column: 16 dp card padding + half of the 44 dp avatar
private val LINE_X = Spacing.l + LIST_AVATAR / 2
private val LINE_WIDTH = 2.dp
// vertical padding of the placeholder and chain-card rows; the line stubs above/below the card are exactly this long
private val ROW_VPAD = Spacing.m

/** X's "Show replies" between the root and the direct parent of a long chain (spec 2026-10-16 §3); the thread line runs through it, dashed. */
@Composable
fun ShowRepliesRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                val x = LINE_X.toPx()
                val dash = 4.dp.toPx()
                drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), LINE_WIDTH.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
            }
            .padding(start = Spacing.l + LIST_AVATAR + Spacing.m, top = Spacing.s, bottom = Spacing.s)
            .testTag("show-replies"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.conversation_show_replies), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A note of the chain that is gone (not found, withdrawn, muted, deleted; spec 2026-10-16 §3): its place stays so the line still connects. */
@Composable
fun UnavailableRow(lineAbove: Boolean, lineBelow: Boolean, modifier: Modifier = Modifier) =
    PlaceholderRow(stringResource(R.string.conversation_unavailable), "note-unavailable", lineAbove, lineBelow, modifier)

/** Spec 2026-10-23 §5.1/§5.2: a note of the chain foreign relays are still asked for; built like [UnavailableRow] (same height, calm, no spinner). */
@Composable
fun PendingRow(lineAbove: Boolean, lineBelow: Boolean, modifier: Modifier = Modifier) =
    PlaceholderRow(stringResource(R.string.conversation_pending), "note-pending", lineAbove, lineBelow, modifier)

/** Backlog 28 (X's rule): a chain note only a mute hides keeps its place, named as such; [onShow] shows it here, the account stays muted. */
@Composable
fun MutedRow(lineAbove: Boolean, lineBelow: Boolean, onShow: () -> Unit, modifier: Modifier = Modifier) =
    PlaceholderRow(stringResource(R.string.mute_quote_placeholder), "note-muted", lineAbove, lineBelow, modifier, action = stringResource(R.string.conversation_show_muted) to onShow)

/**
 * Backlog 130: [count] neighbouring notes a muted word hides, as one row; [onShow] shows them all here, the words stay
 * muted. The lines join it to a chain (an ancestor, a strand's child) like [MutedRow].
 */
@Composable
fun WordHiddenRow(count: Int, onShow: () -> Unit, modifier: Modifier = Modifier, lineAbove: Boolean = false, lineBelow: Boolean = false) =
    PlaceholderRow(
        if (count == 1) stringResource(R.string.muted_word_placeholder) else pluralStringResource(R.plurals.muted_words_placeholder_n, count, count),
        "note-word-hidden", lineAbove, lineBelow, modifier, action = stringResource(R.string.conversation_show_muted) to onShow,
    )

/** Spec 2026-10-29 article reader: the article a comment sits under, as a card at the top of a chain; the thread line runs on below it. */
@Composable
fun ChainCardRow(lineBelow: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier.fillMaxWidth()
            .drawBehind {
                if (lineBelow) drawLine(lineColor, Offset(LINE_X.toPx(), size.height - ROW_VPAD.toPx()), Offset(LINE_X.toPx(), size.height), LINE_WIDTH.toPx())
            }
            .padding(horizontal = Spacing.l, vertical = ROW_VPAD),
    ) { content() }
}

/** The row of a chain note that is not shown: [text] in a muted card, the thread line running through; [action] adds a tappable label on the right. */
@Composable
private fun PlaceholderRow(text: String, tag: String, lineAbove: Boolean, lineBelow: Boolean, modifier: Modifier, action: Pair<String, () -> Unit>? = null) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier.fillMaxWidth()
            .drawBehind {
                val x = LINE_X.toPx()
                val w = LINE_WIDTH.toPx()
                if (lineAbove) drawLine(lineColor, Offset(x, 0f), Offset(x, ROW_VPAD.toPx()), w)
                if (lineBelow) drawLine(lineColor, Offset(x, size.height - ROW_VPAD.toPx()), Offset(x, size.height), w)
            }
            .padding(horizontal = Spacing.l, vertical = ROW_VPAD)
            .testTag(tag),
    ) {
        val card = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
        if (action == null) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = card.padding(Spacing.m))
        } else {
            Row(
                card.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = action.second).padding(Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(Spacing.l))
                Text(action.first, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
