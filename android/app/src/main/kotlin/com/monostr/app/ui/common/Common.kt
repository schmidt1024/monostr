package com.monostr.app.ui.common

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ripple
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import com.monostr.app.ui.media.NoteLinkPreview
import com.monostr.app.ui.media.LinkPreviewRules
import com.monostr.app.ui.media.rememberNoteLink
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.monostr.app.R
import com.monostr.app.translate.TranslationState
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.feed.actionTarget
import com.monostr.app.ui.media.NoteMediaRow
import com.monostr.app.ui.theme.Spacing
import com.monostr.app.ui.theme.StatusColors
import com.monostr.app.ui.theme.TabIcons
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.RelayState
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale
import java.util.Date
import java.text.DateFormat

@Composable
fun LoadingScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
/** [contentDescription]: what TalkBack reads ("Profile of X"); null for a purely decorative picture. */
fun Avatar(url: String?, modifier: Modifier = Modifier, size: Dp = 40.dp, contentDescription: String? = null) {
    val m = modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer)
        .let { if (contentDescription != null) it.semantics { this.contentDescription = contentDescription } else it }
    // Crop, not the default Fit: a picture that is not square fills the circle instead of leaving bars at its sides (owner 2026-11-17)
    if (url.isNullOrBlank()) Box(m) else AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = m)
}

/** Relay connectivity dot for the top bar; a tap ([onClick]) shows the relays one by one (owner 2026-11-12). */
@Composable
fun RelayDot(states: List<RelayState>, onClick: (() -> Unit)? = null) {
    val bestState = when {
        states.any { it == RelayState.CONNECTED } -> RelayState.CONNECTED
        states.any { it == RelayState.CONNECTING } -> RelayState.CONNECTING
        else -> RelayState.DISCONNECTED
    }
    val color = bestState.statusColor()
    val description = stringResource(R.string.relay_status, bestState.label().asString())
    val dot = Modifier
        .size(10.dp)
        .testTag("relay-dot")
        .clip(CircleShape)
        .background(color)
    if (onClick == null) {
        Box(Modifier.padding(horizontal = Spacing.m).then(dot).semantics { contentDescription = description })
        return
    }
    // a 48 dp touch target with the dot in its middle; the bar keeps its spacing
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Box(dot) }
}

/** Green / grey / red for a relay state, fixed whatever accent is chosen (light and dark variants). */
@Composable
fun RelayState.statusColor(): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (this) {
        RelayState.CONNECTED -> Color(if (dark) StatusColors.DarkOk else StatusColors.LightOk)
        RelayState.CONNECTING -> MaterialTheme.colorScheme.outline
        RelayState.DISCONNECTED -> Color(if (dark) StatusColors.DarkBad else StatusColors.LightBad)
    }
}

/** Spec 11.5 §3: the focused note's time, written out in the device's locale ("8. Okt. 2026, 14:32"). */
/** Spec 11.5 §3: the detail line under the focused note: the full time, then "· via <client>" when the note names its client (NIP-89); [via] is the localized "via %1$s". */
fun detailTimeLine(time: String, client: String?, via: String): String =
    if (client == null) time else "$time · " + via.replace("%1\$s", client)

fun fullTime(createdAt: Long, locale: Locale = Locale.getDefault()): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(createdAt * 1000))

fun relativeTime(createdAt: Long, now: Long = System.currentTimeMillis() / 1000): UiText {
    val d = (now - createdAt).coerceAtLeast(0)
    return when {
        d < 60 -> uiText(R.string.time_now)
        d < 3600 -> uiText(R.string.time_minutes, d / 60)
        d < 86400 -> uiText(R.string.time_hours, d / 3600)
        else -> uiText(R.string.time_days, d / 86400)
    }
}

/** NIP-40: when a note disappears, as the card says it; null for a note without expiration. A huge value (milliseconds written as seconds) is clamped, never overflows. */
fun expiryLine(expiresAt: Long?, now: Long = System.currentTimeMillis() / 1000): UiText? {
    if (expiresAt == null) return null
    if (expiresAt <= now) return uiText(R.string.note_expired)
    val d = expiresAt - now
    return when {
        d < 3600 -> uiText(R.string.note_expires_minutes, (d / 60).coerceAtLeast(1).toInt())
        d < 86400 -> uiText(R.string.note_expires_hours, (d / 3600).toInt())
        else -> uiText(R.string.note_expires_days, (d / 86400).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

/** Label for the top-bar dot and the settings relay list. */
fun RelayState.label(): UiText = when (this) {
    RelayState.CONNECTED -> uiText(R.string.relay_connected)
    RelayState.CONNECTING -> uiText(R.string.relay_connecting)
    RelayState.DISCONNECTED -> uiText(R.string.relay_disconnected)
}

/** Reports the keys of the visible items whenever they change (spec 4.2); keys are the note ids. */
@Composable
fun VisibleNotes(listState: LazyListState, onVisible: (List<String>) -> Unit) {
    val callback = rememberUpdatedState(onVisible)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
            .distinctUntilChanged()
            .collect { if (it.isNotEmpty()) callback.value(it) }
    }
}


/** A note in a list ([detail] false, spec 11.5 §2) or the focused note of a thread ([detail] true, spec 11.5 §3). */
@Composable
fun NoteCard(
    note: NoteUi,
    onOpen: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onReply: () -> Unit,
    onLike: () -> Unit,
    onRepost: () -> Unit,
    onQuote: () -> Unit = {},
    onTip: () -> Unit = {},
    onShowTippers: () -> Unit = {},
    onBookmark: () -> Unit = {},
    onHashtag: (String) -> Unit = {},
    onOpenNote: (String) -> Unit = {},
    onOpenMedia: (String, Int) -> Unit = { _, _ -> },
    onOpenVideo: (String) -> Unit = {},
    names: Map<String, String> = emptyMap(),
    menu: NoteMenu? = null,
    showActions: Boolean = true,
    collapsed: Boolean = true,
    detail: Boolean = false,
    /** "Replying to @name" on a reply; off in a thread, where the parent stands right above. */
    replyContext: Boolean = true,
    /** Conversation block (spec 2026-10-16 §3): the thread line from the card's top edge down to the avatar; the detail card too (§4, the chain above the focused note). */
    lineAbove: Boolean = false,
    /** Conversation block: the thread line from below the avatar down to the card's bottom edge; list cards only. */
    lineBelow: Boolean = false,
    /** A long press on the heart: react with this emoji (NIP-25). */
    onReact: (String) -> Unit = {},
    /** Backlog 130: the muted word that hid this note before the user tapped «Show»; named in a grey line above the text. List cards only (the focused note is never hidden). */
    mutedWord: String? = null,
    /** Reply offered whatever the note claims (the article reader knows the root); null leaves it to [Note.answerable]. */
    canReply: Boolean? = null,
) {
    if (detail) {
        DetailNoteCard(note, onOpen, onOpenProfile, onReply, onLike, onRepost, onQuote, onTip, onShowTippers, onBookmark, onHashtag, onOpenNote, onOpenMedia, onOpenVideo, names, menu, showActions, lineAbove, onReact, canReply)
    } else {
        ListNoteCard(note, onOpen, onOpenProfile, onReply, onLike, onRepost, onQuote, onTip, onShowTippers, onBookmark, onHashtag, onOpenNote, onOpenMedia, onOpenVideo, names, menu, showActions, collapsed, replyContext, lineAbove, lineBelow, onReact, mutedWord, canReply)
    }
}

/** Spec 11.5 §2: the avatar in its own column, everything else indented beside it, like X's timeline. */
@Composable
private fun ListNoteCard(
    note: NoteUi,
    onOpen: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onReply: () -> Unit,
    onLike: () -> Unit,
    onRepost: () -> Unit,
    onQuote: () -> Unit,
    onTip: () -> Unit,
    onShowTippers: () -> Unit,
    onBookmark: () -> Unit,
    onHashtag: (String) -> Unit,
    onOpenNote: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit,
    onOpenVideo: (String) -> Unit,
    names: Map<String, String>,
    menu: NoteMenu?,
    showActions: Boolean,
    collapsed: Boolean,
    replyContext: Boolean,
    lineAbove: Boolean,
    lineBelow: Boolean,
    onReact: (String) -> Unit,
    mutedWord: String?,
    canReply: Boolean?,
) {
    if (note.note.isArticleRepost) return ArticleRepostCard(note, names, onOpenProfile, Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.m, bottom = Spacing.m), indent = LIST_AVATAR + LIST_GAP)
    val shown = note.note.repostOf ?: note.note
    val shownAuthor = if (note.note.isRepost) note.repostedAuthor else note.author
    val id8 = shown.id.take(8)
    // backlog 60: a repost whose original is neither validly embedded nor stored (yet) says so instead of an empty card
    // and offers to open the original (the thread looks for it)
    val missingOriginal = note.note.isRepost && note.note.repostOf == null
    // the 48 dp action targets carry 13 dp of air around their 22 dp glyphs; 4 dp on top of that above the row and
    // a 4 dp card bottom give the row the same 17 dp to the text and to the divider
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    // the card's and the avatar's placement, for the thread line (spec 2026-10-16 §3); read when drawing, after both are placed
    val placed = remember { ThreadLinePlacement() }
    val threaded = lineAbove || lineBelow
    Column(
        Modifier.fillMaxWidth()
            .then(if (threaded) Modifier.onPlaced { placed.card = it }.testTag("thread-line-$id8") else Modifier)
            .drawBehind {
                if (!threaded) return@drawBehind
                val card = placed.card?.takeIf { it.isAttached } ?: return@drawBehind
                val avatar = placed.avatar?.takeIf { it.isAttached } ?: return@drawBehind
                val avatarTop = card.localPositionOf(avatar, Offset.Zero).y
                val avatarBottom = avatarTop + avatar.size.height
                val x = Spacing.l.toPx() + LIST_AVATAR.toPx() / 2
                val w = 2.dp.toPx()
                val gap = 4.dp.toPx()
                if (lineAbove) drawLine(lineColor, Offset(x, 0f), Offset(x, avatarTop - gap), w)
                if (lineBelow) drawLine(lineColor, Offset(x, avatarBottom + gap), Offset(x, size.height), w)
            }
            .padding(start = Spacing.l, end = Spacing.l, top = Spacing.m, bottom = if (showActions) Spacing.xs else Spacing.m),
    ) {
        if (note.note.isRepost) {
            // X puts the repost line above the card, flush with the text column
            Row(Modifier.padding(start = LIST_AVATAR + LIST_GAP), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Repeat, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(Spacing.s))
                Text(stringResource(R.string.note_reposted_by, note.author.shownName), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(Spacing.xs))
        }
        // the free space of the card opens the thread, like the text does (also below the avatar, like X) — as a plain
        // tap, not a clickable: a clickable would merge the children's semantics (the pending-tip text, TalkBack stops) into one node
        Row(Modifier.fillMaxWidth().pointerInput(onOpen) { detectTapGestures { onOpen() } }.testTag("note-row-$id8")) {
            val openProfile = stringResource(R.string.note_open_profile)
            val avatarPlaced = if (threaded) Modifier.onPlaced { placed.avatar = it } else Modifier
            IconButton(onClick = { onOpenProfile(shown.author) }, modifier = Modifier.size(LIST_AVATAR).then(avatarPlaced).semantics { contentDescription = openProfile }.testTag("note-avatar-$id8")) {
                Avatar(shownAuthor.picture, size = LIST_AVATAR)
            }
            Spacer(Modifier.width(LIST_GAP))
            Column(Modifier.weight(1f)) {
                // a highlight's source check: the body draws by it, the menu copies by it (backlog 137)
                val highlightSource = if (missingOriginal) null else rememberHighlightSource(shown)
                NoteHeaderLine(note, onOpen = onOpen, onOpenProfile = onOpenProfile, menu = menu.takeIf { showActions }, highlightSource = highlightSource)
                // NIP-40: a line of its own under the header: next to the time it would squeeze the name and could push the menu out
                ExpiryText(shown.expiresAt, Modifier.fillMaxWidth())
                // spec 2026-11-03: «Translate» right under the header line, like X; nothing (no height) for a note that needs none.
                // A highlight folds comment and passage into one text: built once per note, not per recomposition; a note reads its field.
                val translation = if (missingOriginal) TranslationState.None else rememberTranslation(shown.id, if (shown.isHighlight) remember(shown.id) { shown.translationText } else shown.displayContent, shown.language)
                NoteTranslateRow(translation, shown.id)
                if (replyContext) ReplyContextLine(shown, names, onOpenProfile)
                // the user opened it by hand: the line says why it was hidden, so a wrong hit can be found
                if (mutedWord != null) Text(stringResource(R.string.muted_word_line, mutedWord), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("note-muted-word"))
                if (missingOriginal) {
                    val missingLabel = stringResource(R.string.repost_original_unavailable)
                    Text(
                        missingLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.xxs).fillMaxWidth()
                            .clickable(enabled = note.note.repostedId != null) { note.note.repostedId?.let(onOpenNote) }
                            .testTag("note-repost-missing-$id8"),
                    )
                } else if (shown.isHighlight) {
                    HighlightBody(shown, translation, names, onOpen, onHashtag, onOpenProfile, onOpenNote, collapsed = collapsed, detail = false, source = highlightSource)
                } else {
                    val foreign = LocalAllowForeign.current
                    val link = rememberNoteLink(shown)
                    val text = shownText(shown.displayContent, translation, link?.url)
                    rememberCardTitle(shown)?.let { NoteTitle(it, MaterialTheme.typography.bodyMedium, maxLines = 1, Modifier.padding(top = Spacing.xxs)) }
                    if (text.isNotBlank()) {
                        Spacer(Modifier.height(Spacing.xxs))
                        NoteText(text, onOpen = onOpen, onHashtag = onHashtag, onOpenProfile = onOpenProfile, onOpenNote = onOpenNote, names = names, collapsible = collapsed, stateKey = shown.id, modifier = Modifier.fillMaxWidth().testTag("note-text-$id8"))
                    }
                    NoteTranslateRow(translation, shown.id, belowText = true)
                    // polls spec 2026-11-12: the options right under the text, before media, quote and invoice
                    if (shown.isPoll) PollCard(shown, Modifier.padding(top = Spacing.xxs))
                    // the note's own pictures and videos above the note it quotes, so they read as its own
                    NoteMediaRow(shown, onOpenMedia = { i -> onOpenMedia(shown.id, i) }, onOpenVideo = onOpenVideo)
                    shown.quotedId?.let { qid ->
                        QuoteCard(qid, ForeignRule.quoteHints(shown.quoteRelays, foreign), names, onOpenNote = onOpenNote, onOpenProfile = onOpenProfile, onHashtag = onHashtag, modifier = Modifier.padding(top = Spacing.s), author = ForeignRule.quoteAuthor(shown.quoteAuthor, foreign), guesses = if (foreign) shown.mentionedPubkeys else emptyList())
                    }
                    shown.addressRef?.let { val (ref, f) = ForeignRule.address(it, foreign); AddressCard(ref, names, onOpenProfile = onOpenProfile, modifier = Modifier.padding(top = Spacing.s), sensitive = shown.isSensitive, allowForeign = f) }
                    shown.invoice?.let { InvoiceCard(it, Modifier.padding(top = Spacing.s)) }
                    NoteLinkPreview(shown, link)
                }
                // the actions stay: a repost bookmarked by mistake (backlog 60) can still be taken out of the bookmarks; not for a
                // kind 16 still without its original (backlog 135): they would go to the reposter's event
                if (showActions && note.actionTarget != null) {
                    Spacer(Modifier.height(Spacing.xs))
                    NoteActionRow(note, shown, onReply, onRepost, onQuote, onLike, onBookmark, onTip, onShowTippers, onReact = onReact, canReply = canReply ?: shown.answerable)
                }
            }
        }
    }
}

/**
 * The text a card shows: the translation while it is shown, else the note's own; then without the link a preview card
 * stands for. The translation is of the whole displayed content (links byte-identical), so the card's link comes off it
 * the same way, whenever the preview arrives.
 */
private fun shownText(content: String, translation: TranslationState, cardUrl: String?): String {
    val body = (translation as? TranslationState.Shown)?.text ?: content
    return cardUrl?.let { LinkPreviewRules.textWithCard(body, it) } ?: body
}

/** Where the card and its avatar sit, so the thread line meets the avatar whatever stands above it (a repost line). */
private class ThreadLinePlacement {
    var card: LayoutCoordinates? = null
    var avatar: LayoutCoordinates? = null
}

/** Spec 11.5 §2: avatar 44 dp, 12 dp to the column (X: 40–48 dp). */
internal val LIST_AVATAR = 44.dp
private val LIST_GAP = Spacing.m

/** Spec 11.5 §3: the focused note of a thread — avatar, name and handle on top, the text at full width and larger, the written-out time, the actions spread over the width (X's detail view). */
@Composable
private fun DetailNoteCard(
    note: NoteUi,
    onOpen: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onReply: () -> Unit,
    onLike: () -> Unit,
    onRepost: () -> Unit,
    onQuote: () -> Unit,
    onTip: () -> Unit,
    onShowTippers: () -> Unit,
    onBookmark: () -> Unit,
    onHashtag: (String) -> Unit,
    onOpenNote: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit,
    onOpenVideo: (String) -> Unit,
    names: Map<String, String>,
    menu: NoteMenu?,
    showActions: Boolean,
    lineAbove: Boolean,
    onReact: (String) -> Unit,
    canReply: Boolean?,
) {
    if (note.note.isArticleRepost) return ArticleRepostCard(note, names, onOpenProfile, Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m), indent = 0.dp)
    val shown = note.note.repostOf ?: note.note
    val id8 = shown.id.take(8)
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    // spec 2026-10-16 §4: the ancestor chain's line runs on into the focused note, down to its avatar; placements read when drawing
    val placed = remember { ThreadLinePlacement() }
    Column(
        Modifier.fillMaxWidth()
            .then(if (lineAbove) Modifier.onPlaced { placed.card = it }.testTag("thread-line-$id8") else Modifier)
            .drawBehind {
                if (!lineAbove) return@drawBehind
                val card = placed.card?.takeIf { it.isAttached } ?: return@drawBehind
                val avatar = placed.avatar?.takeIf { it.isAttached } ?: return@drawBehind
                val avatarTop = card.localPositionOf(avatar, Offset.Zero).y
                // the list cards' x, so the line meets the one of the ancestor above without a jog
                val x = Spacing.l.toPx() + LIST_AVATAR.toPx() / 2
                drawLine(lineColor, Offset(x, 0f), Offset(x, avatarTop - 4.dp.toPx()), 2.dp.toPx())
            }
            .padding(horizontal = Spacing.l, vertical = Spacing.m),
    ) {
        val missingOriginal = note.note.isRepost && note.note.repostOf == null
        // a highlight's source check: the body draws by it, the menu copies by it (backlog 137)
        val highlightSource = if (missingOriginal) null else rememberHighlightSource(shown)
        NoteDetailHeader(note, onOpenProfile = onOpenProfile, menu = menu.takeIf { showActions }, avatarModifier = if (lineAbove) Modifier.onPlaced { placed.avatar = it } else Modifier, highlightSource = highlightSource)
        // spec 2026-11-03: «Translate» right under the header, like X; a highlight's one text is built once per note (see the list card)
        val translation = if (missingOriginal) TranslationState.None else rememberTranslation(shown.id, if (shown.isHighlight) remember(shown.id) { shown.translationText } else shown.displayContent, shown.language)
        NoteTranslateRow(translation, shown.id, Modifier.padding(top = Spacing.s))
        Spacer(Modifier.height(Spacing.m))
        if (missingOriginal) {
            // backlog 60: the thread looked for the original and found none (yet)
            Text(
                stringResource(R.string.repost_original_unavailable), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = note.note.repostedId != null) { note.note.repostedId?.let(onOpenNote) }
                    .testTag("note-repost-missing-$id8"),
            )
        }
        if (shown.isHighlight) {
            HighlightBody(shown, translation, names, onOpen, onHashtag, onOpenProfile, onOpenNote, collapsed = false, detail = true, source = highlightSource)
        } else {
            val foreign = LocalAllowForeign.current
            val link = rememberNoteLink(shown)
            val text = shownText(shown.displayContent, translation, link?.url)
            // the opened note has room: a long title wraps once before it is cut
            rememberCardTitle(shown)?.let { NoteTitle(it, MaterialTheme.typography.bodyLarge, maxLines = 2, Modifier.padding(bottom = Spacing.xs)) }
            if (text.isNotBlank()) {
                // spec 2026-10-16 §4: the focused note is already open; its text selects instead of opening anything
                NoteText(text, onOpen = onOpen, onHashtag = onHashtag, onOpenProfile = onOpenProfile, onOpenNote = onOpenNote, names = names, style = MaterialTheme.typography.bodyLarge, selectable = true, modifier = Modifier.fillMaxWidth().testTag("note-text-$id8"))
            }
            NoteTranslateRow(translation, shown.id, belowText = true)
            if (shown.isPoll) PollCard(shown, Modifier.padding(top = Spacing.xs))
            // the note's own pictures and videos above the note it quotes, so they read as its own
            NoteMediaRow(shown, onOpenMedia = { i -> onOpenMedia(shown.id, i) }, onOpenVideo = onOpenVideo, detail = true)
            shown.quotedId?.let { qid ->
                QuoteCard(qid, ForeignRule.quoteHints(shown.quoteRelays, foreign), names, onOpenNote = onOpenNote, onOpenProfile = onOpenProfile, onHashtag = onHashtag, modifier = Modifier.padding(top = Spacing.s), author = ForeignRule.quoteAuthor(shown.quoteAuthor, foreign), guesses = if (foreign) shown.mentionedPubkeys else emptyList())
            }
            shown.addressRef?.let { val (ref, f) = ForeignRule.address(it, foreign); AddressCard(ref, names, onOpenProfile = onOpenProfile, modifier = Modifier.padding(top = Spacing.s), sensitive = shown.isSensitive, allowForeign = f) }
            shown.invoice?.let { InvoiceCard(it, Modifier.padding(top = Spacing.s)) }
            NoteLinkPreview(shown, link)
        }
        Spacer(Modifier.height(Spacing.m))
        Text(detailTimeLine(fullTime(shown.createdAt), shown.client, stringResource(R.string.note_via)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("note-time-$id8"))
        ExpiryText(shown.expiresAt)
        HorizontalDivider(Modifier.padding(vertical = Spacing.s), color = MaterialTheme.colorScheme.outlineVariant)
        if (showActions && note.actionTarget != null) NoteActionRow(note, shown, onReply, onRepost, onQuote, onLike, onBookmark, onTip, onShowTippers, spread = true, onReact = onReact, canReply = canReply ?: shown.answerable)
    }
}

/** Backlog 135: the title a card shows; none when the text already starts with it (many clients put the caption in both). */
@Composable
internal fun rememberCardTitle(note: Note): String? = remember(note.id, note.displayContent, note.title) {
    note.title?.takeUnless { note.displayContent.trimStart().startsWith(it) }
}

/** Backlog 135: a picture or video post's `title`, bold above the text, cut after [maxLines] with an ellipsis. */
@Composable
internal fun NoteTitle(title: String, style: TextStyle, maxLines: Int, modifier: Modifier = Modifier) {
    Text(title, style = style, fontWeight = FontWeight.Bold, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier.fillMaxWidth().testTag("note-title"))
}

/**
 * Backlog 135: a kind 16 of an article is the «X reposted» line above the article's card, the card a quoted `naddr` gets.
 * It has no actions and no counts: they would go to the reposter's kind 16, not to the article. A tap on the card opens
 * the article as from a quote; the card loads the article like any address card, nothing more per note.
 */
@Composable
private fun ArticleRepostCard(note: NoteUi, names: Map<String, String>, onOpenProfile: (String) -> Unit, modifier: Modifier, indent: Dp) {
    val ref = note.note.addressRef ?: return
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = indent), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Repeat, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(Spacing.s))
            Text(stringResource(R.string.note_reposted_by, note.author.shownName), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val (shownRef, foreign) = ForeignRule.address(ref, LocalAllowForeign.current)
        Box(Modifier.padding(start = indent, top = Spacing.xs).testTag("repost-address")) {
            AddressCard(shownRef, names, onOpenProfile = onOpenProfile, sensitive = note.note.isSensitive, allowForeign = foreign)
        }
    }
}

enum class BottomTab { FEED, SEARCH, BOOKMARKS, NOTIFICATIONS, MESSAGES }

/**
 * Spec 5.7: notifications tab with unread badge; spec 3: search tab after the feed; spec 11.1: five destinations with the
 * bookmarks in the middle, the badged tabs (notifications, messages) on the right. Spec 2026-11-10 (bar B after the
 * owner's review, «so wie X»): line icons of the quill's family, no indicator; the active tab is filled and in the text
 * colour, the others grey; 60 dp high. Material's NavigationBar always draws an indicator, hence a bar of our own.
 */
@Composable
fun MonostrBottomBar(
    current: BottomTab,
    unread: Int,
    dmUnread: Int,
    onFeed: () -> Unit,
    onSearch: () -> Unit,
    onBookmarks: () -> Unit,
    onMessages: () -> Unit,
    onNotifications: () -> Unit,
    /** Inside [HideOnScrollFooter]: `WindowInsets(0)`, the footer pads the navigation bar itself. */
    windowInsets: WindowInsets = WindowInsets.navigationBars,
) {
    // Spec 2026-10-16 §2 (user ruling): a thin line like the one between notes sets the bar off from the content; it slides with the bar
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider(Modifier.testTag("bottom-bar-divider"))
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(windowInsets).height(TAB_BAR_HEIGHT).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarTab(current == BottomTab.FEED, onFeed, TabIcons.Home, TabIcons.HomeActive, stringResource(R.string.tab_feed), "tab-feed")
            BarTab(current == BottomTab.SEARCH, onSearch, TabIcons.Search, TabIcons.SearchActive, stringResource(R.string.tab_search), "tab-search")
            BarTab(current == BottomTab.BOOKMARKS, onBookmarks, TabIcons.Bookmark, TabIcons.BookmarkActive, stringResource(R.string.bookmarks_title), "tab-bookmarks")
            BarTab(current == BottomTab.NOTIFICATIONS, onNotifications, TabIcons.Bell, TabIcons.BellActive, stringResource(R.string.tab_notifications), "tab-notifications", badge = unread)
            BarTab(current == BottomTab.MESSAGES, onMessages, TabIcons.Message, TabIcons.MessageActive, stringResource(R.string.tab_messages), "tab-messages", badge = dmUnread)
        }
    }
}

@Composable
private fun RowScope.BarTab(selected: Boolean, onClick: () -> Unit, icon: ImageVector, activeIcon: ImageVector, label: String, tag: String, badge: Int = 0) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .selectable(selected = selected, onClick = onClick, role = Role.Tab, interactionSource = null, indication = ripple(bounded = false, radius = TAB_RIPPLE))
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BadgedBox(badge = { CountBadge(badge) }) {
            Icon(if (selected) activeIcon else icon, contentDescription = label, tint = if (selected) colors.onSurface else colors.onSurfaceVariant, modifier = Modifier.size(TAB_ICON))
        }
    }
}

/** Bottom-bar icons are larger than Material's 24 dp: the bar has no labels (user decision 2026-09-29); 26 dp for the finer line icons (2026-11-10). */
private val TAB_ICON = 26.dp
private val TAB_BAR_HEIGHT = 60.dp
/** What [MonostrBottomBar] takes above the navigation bar: its hairline and its row. */
val TAB_BAR_ROOM = DividerDefaults.Thickness + TAB_BAR_HEIGHT
private val TAB_RIPPLE = 26.dp

/** The unread count of a tab or a list row; nothing at 0. */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count > 0) Badge(modifier) { Text(if (count > 99) "99+" else count.toString()) }
}
