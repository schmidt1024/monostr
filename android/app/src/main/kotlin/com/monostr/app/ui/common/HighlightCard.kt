package com.monostr.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.monostr.app.R
import com.monostr.app.translate.TranslationState
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.media.rememberTextCover
import com.monostr.app.ui.theme.PlainShapes
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.Highlights
import com.monostr.nostr.model.Note

/**
 * Backlog 137: comment, passage and source of a highlight, drawn where a note's text and cards go; [collapsed] in lists,
 * full in the opened note ([detail]). The comment is the highlighter's own text, drawn as a note's; the passage is someone
 * else's words, plain text beside an accent bar; then the one source card. A sensitive highlight covers passage and source
 * (the source may be the sensitive thing), its comment stays as a sensitive note's text does.
 */
@Composable
internal fun HighlightBody(
    note: Note, translation: TranslationState, names: Map<String, String>,
    onOpen: () -> Unit, onHashtag: (String) -> Unit, onOpenProfile: (String) -> Unit, onOpenNote: (String) -> Unit,
    collapsed: Boolean, detail: Boolean,
    /** The card's source check, from [rememberHighlightSource]: the row holds it, so the menu copies what the card shows. */
    source: MutableState<SourceCheck>?,
) {
    val h = note.highlight ?: return
    val id8 = note.id.take(8)
    // a translation that does not split back into comment and passage shows both as written
    val split = remember(note.id, translation) { (translation as? TranslationState.Shown)?.let { Highlights.splitTranslation(h, it.text) } }
    val comment = if (split != null) split.first else h.comment
    val passage = split?.second ?: h.passage
    // judged once per note: the NSFW scan of passage and comment is not run on each recomposition of the row
    val sensitive = remember(note.id) { note.isSensitive }
    val covered = rememberTextCover(note.id, sensitive)
    val foreign = LocalAllowForeign.current
    val quoteAuthor = ForeignRule.quoteAuthor(note.quoteAuthor, foreign)
    val passageShown = !covered && (source == null || source.value == SourceCheck.CLEAR)
    val style = if (detail) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
    val collapsible = collapsed && !detail
    if (!comment.isNullOrBlank()) {
        if (!detail) Spacer(Modifier.height(Spacing.xxs))
        NoteText(
            comment, onOpen = onOpen, onHashtag = onHashtag, onOpenProfile = onOpenProfile, onOpenNote = onOpenNote, names = names,
            collapsible = collapsible, stateKey = note.id, style = style, selectable = detail, modifier = Modifier.fillMaxWidth().testTag("note-text-$id8"),
        )
    }
    Spacer(Modifier.height(Spacing.xs))
    if (covered) HighlightCover(note)
    else if (passageShown) HighlightPassage(passage, note.id, collapsible, style)
    // «Show original» under nothing at all would be a row without text
    if (!comment.isNullOrBlank() || passageShown) NoteTranslateRow(translation, note.id, belowText = true)
    if (covered) return
    note.quotedId?.let { qid ->
        QuoteCard(
            qid, ForeignRule.quoteHints(note.quoteRelays, foreign), names, onOpenNote = onOpenNote, onOpenProfile = onOpenProfile,
            modifier = Modifier.padding(top = Spacing.s), onHashtag = onHashtag, author = quoteAuthor,
            // the loader judged the loaded author by the account mute (the one rule): its placeholder stands for the passage too
            onResolved = { source?.value = SourceCheck.of(it) },
        )
    }
    note.addressRef?.let { val (ref, f) = ForeignRule.address(it, foreign); AddressCard(ref, names, onOpenProfile = onOpenProfile, modifier = Modifier.padding(top = Spacing.s), sensitive = sensitive, allowForeign = f) }
    h.url?.let { HighlightUrlRow(it, note.id) }
}

/**
 * A highlight's `e` source check, held by its card's row (the body draws by it, the menu copies by it); null for a note
 * that is no highlight or has no `e` source. The passage waits until the source resolved as not muted (an author hint may
 * be missing or forged); seeded from the loader's cache without a write, so a row scrolled back draws at once.
 */
@Composable
internal fun rememberHighlightSource(note: Note): MutableState<SourceCheck>? {
    if (note.highlight == null) return null
    val qid = note.quotedId ?: return null
    val loader = LocalQuoteLoader.current
    val author = ForeignRule.quoteAuthor(note.quoteAuthor, LocalAllowForeign.current)
    return remember(note.id, loader) { mutableStateOf(SourceCheck.seed(loader, qid, author)) }
}

/** Whether a highlight's `e` source is known not to be by a muted account: only [CLEAR] draws the passage. */
internal enum class SourceCheck {
    UNKNOWN, MUTED, CLEAR;

    companion object {
        /** A state the quote card resolved to; [QuoteUi.Loading] proves nothing yet. */
        fun of(ui: QuoteUi?): SourceCheck = when (ui) {
            null, QuoteUi.Loading -> UNKNOWN
            QuoteUi.Muted, is QuoteUi.MutedZap -> MUTED
            else -> CLEAR
        }

        /** What the loader already knows, read during composition without a write; no loader (isolated UI) shows «not found», which hides nothing. */
        fun seed(loader: QuoteLoader?, quotedId: String, author: String?): SourceCheck =
            if (loader == null) CLEAR else of(loader.cached(quotedId, author))

        /**
         * What the loader already knows of a quoted highlight's source, read during composition without a write. A kept
         * «not found» proves nothing here (it may stand for other relays asked, and no lookup of this card has finished yet):
         * the passage waits for [resolveQuoted]. No loader: no lookup runs, nothing is concluded.
         */
        fun seedQuoted(loader: QuoteLoader?, sourceId: String): SourceCheck =
            if (loader == null) UNKNOWN else loader.cached(sourceId).let { if (it == QuoteUi.Missing) UNKNOWN else of(it) }

        /**
         * Loads a quoted highlight's source through the loader the feed's quote cards use (local first, kept answers, the account
         * mute). No relay hint: a quote card's note carries none; [guesses] are the source authors the event names, whose relays are asked.
         * The feed card's one rule: muted hides the passage, any finished answer, «not found» too, draws it. A cancelled load throws.
         */
        suspend fun resolveQuoted(loader: QuoteLoader, sourceId: String, guesses: List<String>): SourceCheck =
            of(loader.load(sourceId, emptyList(), author = null, guesses = guesses))
    }
}

/**
 * Backlog 137: whether a highlight drawn inside a quote card may draw its passage. Its `e` source ([sourceId]) is resolved
 * on its own, as the feed card's source card does: seeded from the loader's cache, loaded in an effect (no write during
 * composition). Only [SourceCheck.CLEAR] draws the passage: a source not muted, or not found once the lookup finished.
 */
@Composable
internal fun rememberQuotedSource(loader: QuoteLoader?, sourceId: String, guesses: List<String>): SourceCheck {
    var check by remember(sourceId, loader) { mutableStateOf(SourceCheck.seedQuoted(loader, sourceId)) }
    LaunchedEffect(sourceId, loader) {
        if (loader != null && check == SourceCheck.UNKNOWN) check = SourceCheck.resolveQuoted(loader, sourceId, guesses)
    }
    return check
}

/**
 * The passage: plain text (no links, no Markdown) beside a 2 dp accent bar, the reader's quote bar; at most [maxLines], or
 * collapsed like a note with «Show more». TalkBack reads it as a highlighted passage, never as the author's own words, and
 * no more of it than the lines show (cut where the last shown line ends, with «…»).
 * A tap goes to what holds it (the row opens the note, a quote card its note).
 */
@Composable
internal fun HighlightPassage(text: String, stateKey: String, collapsible: Boolean, style: TextStyle, maxLines: Int = Int.MAX_VALUE) {
    val bar = MaterialTheme.colorScheme.primary
    val label = stringResource(R.string.highlight_passage)
    // NoteText's collapse: laid out with COLLAPSE_ABOVE lines first, an overflow there switches to COLLAPSED_LINES plus the button
    var expanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    var overflowing by remember(stateKey) { mutableStateOf(false) }
    // where the shown lines end in [text] when they do not show it all, else -1: the description says no more than is drawn
    var shownEnd by remember(stateKey, text) { mutableIntStateOf(-1) }
    val description = remember(label, text, shownEnd) { "$label, " + shownPart(text, shownEnd) }
    val lines = when {
        !collapsible || expanded -> maxLines
        overflowing -> COLLAPSED_LINES
        else -> COLLAPSE_ABOVE
    }
    Column(
        Modifier.fillMaxWidth()
            // drawn, not a Box beside the text: a bar as tall as the text would need an intrinsic measure, a second layout of it
            .drawBehind {
                val w = 2.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                drawRect(bar, Offset(x, 0f), Size(w, size.height))
            }
            .padding(start = Spacing.m),
    ) {
        Text(
            text, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis,
            onTextLayout = {
                if (collapsible && !expanded && !overflowing && it.hasVisualOverflow) overflowing = true
                // lines left out by the line limit (or ellipsized by a bounded height): what is not drawn is not announced
                val end = if (it.multiParagraph.didExceedMaxLines) it.getLineEnd(it.lineCount - 1, visibleEnd = true) else -1
                if (end != shownEnd) shownEnd = end
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description }.testTag("highlight-passage-${stateKey.take(8)}"),
        )
        if (collapsible && overflowing && !expanded) {
            TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("highlight-more-${stateKey.take(8)}")) {
                Text(stringResource(R.string.note_show_more), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** [text] up to [end] (a code point boundary, trimmed) and «…», or all of it when [end] is -1 or past its end. */
private fun shownPart(text: String, end: Int): String {
    if (end < 0 || end >= text.length) return text
    val cut = if (end > 0 && Character.isHighSurrogate(text[end - 1])) end - 1 else end
    return text.substring(0, cut).trimEnd() + "…"
}

/** A sensitive highlight's passage (and source) behind a cover: the warning's reason or «Tap to show»; a tap reveals the note as its media. */
@Composable
internal fun HighlightCover(note: Note) {
    val title = stringResource(R.string.media_sensitive)
    Row(
        Modifier.fillMaxWidth()
            .clip(PlainShapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClickLabel = title) { MediaReveals.reveal(note.id) }
            .testTag("highlight-cover-${note.id.take(8)}")
            .padding(Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Spacing.s))
        Column {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(
                note.contentWarning?.takeIf { it.isNotBlank() } ?: stringResource(R.string.media_tap_to_show),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the url row shows and opens, from one parse of the source url. */
private class UrlRow(val host: String, val path: String, val target: String)

private fun urlRow(url: String): UrlRow? {
    val target = Highlights.sourceUrl(url) ?: return null
    val shown = Highlights.shownUrl(target).takeIf { it.isNotEmpty() } ?: return null
    val slash = shown.indexOf('/').let { if (it < 0) shown.length else it }
    val host = shown.substring(0, slash)
    // longer than any DNS name: it leads nowhere and would only fill the card
    if (host.length > MAX_HOST) return null
    return UrlRow(host, shown.substring(slash), target)
}

/**
 * A web source: host and path as one line with a link icon; the tap opens the browser through the app's guarded link
 * handler, no preview is fetched. The host is its own text and never cut (it decides where the link goes), only the path is;
 * the row is left to right whatever the app's or the path's direction, so no letter can move the host.
 */
@Composable
private fun HighlightUrlRow(url: String, noteId: String) {
    val row = remember(noteId, url) { urlRow(url) } ?: return
    val uriHandler = LocalUriHandler.current
    val openLabel = stringResource(R.string.highlight_open_link)
    val id8 = noteId.take(8)
    val primary = MaterialTheme.colorScheme.primary
    val style = MaterialTheme.typography.labelLarge.copy(color = primary, textDirection = TextDirection.Ltr)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.padding(top = Spacing.s).fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = openLabel) { runCatching { uriHandler.openUri(row.target) } }
                .testTag("highlight-url-$id8")
                .padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Link, contentDescription = null, tint = primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Spacing.xs))
            Text(row.host, style = style, modifier = Modifier.testTag("highlight-url-host-$id8"))
            if (row.path.isNotEmpty()) {
                Text(row.path, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).testTag("highlight-url-path-$id8"))
            }
        }
    }
}

/** RFC 1035: a name has at most 253 characters (a port adds six). */
private const val MAX_HOST = 259
