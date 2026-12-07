package com.monostr.app.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.monostr.app.R
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.feed.target
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.Highlights
import com.monostr.nostr.model.Note
import com.monostr.nostr.Npub
import kotlinx.coroutines.launch

/** What the three-dot menu of a note can do (spec 2); the screens build it from their ViewModel. */
class NoteMenu(
    /** `nostr:nevent1…` of the note. */
    val link: suspend (Note) -> String,
    val delete: (Note) -> Unit,
    /** Whether deleting the note also removes pictures from the configured media server (the dialog says so, spec 4.1). */
    val hasServerPictures: (Note) -> Boolean = { false },
    /** Mutes the note's author (spec 9.4). */
    val mute: (Note) -> Unit = {},
    /** Whether the menu offers muting the note's author: someone else's note and a writable mute list (spec 9.1). */
    val canMute: (Note) -> Boolean = { false },
    /** Mutes the note's conversation (backlog 81); [unmuteThread] lifts it again. */
    val muteThread: (Note) -> Unit = {},
    val unmuteThread: (Note) -> Unit = {},
    /** Whether the note's conversation is muted now: the menu offers «Unmute conversation» then. */
    val threadMuted: (Note) -> Boolean = { false },
    /** Whether the menu offers muting the conversation: also for own notes, but not on a read-only list. */
    val canMuteThread: (Note) -> Boolean = { false },
    /** Backlog 132: opens the report sheet for the note and its author. */
    val report: (Note) -> Unit = {},
    /** Whether the menu offers «Report»: someone else's note and a signer that can encrypt; the mute list plays no part. */
    val canReport: (Note) -> Boolean = { false },
)

/** Spec 11.5 §3: avatar, name and handle of the focused note; the menu at the right. */
@Composable
internal fun NoteDetailHeader(note: NoteUi, onOpenProfile: (String) -> Unit, menu: NoteMenu?, avatarModifier: Modifier = Modifier, highlightSource: State<SourceCheck>? = null) {
    val shown = note.target
    val author = if (note.note.isRepost) note.repostedAuthor else note.author
    Row(verticalAlignment = Alignment.CenterVertically) {
        val openProfile = stringResource(R.string.note_open_profile)
        IconButton(onClick = { onOpenProfile(shown.author) }, modifier = Modifier.size(48.dp).then(avatarModifier).semantics { contentDescription = openProfile }.testTag("note-avatar-${shown.id.take(8)}")) {
            Avatar(author.picture, size = 48.dp)
        }
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f).clickable { onOpenProfile(shown.author) }) {
            Text(author.shownName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // the handle is the short npub, never the kind-0 nip05: that is a claim nobody checked, and any stranger can
            // claim the address of a known account (owner 2026-11-26; checking it would tell its server whose profile is read)
            Text(Npub.short(shown.author), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (menu != null) NoteMenuButton(note, shown, author.shownName, menu, highlightSource)
    }
}

/** Name · time · menu of the shown note (the original of a repost), in one line, without the avatar (the list card keeps the avatar in its own column, spec 11.5 §2). */
@Composable
internal fun NoteHeaderLine(note: NoteUi, onOpen: () -> Unit, onOpenProfile: (String) -> Unit, menu: NoteMenu?, highlightSource: State<SourceCheck>? = null) {
    val shown = note.target
    val shownAuthor = if (note.note.isRepost) note.repostedAuthor else note.author
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
            // like X: the name leads to the author, the time and the free space to the note (0.11.9)
            Text(shownAuthor.shownName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clickable { onOpenProfile(shown.author) }.testTag("note-name-${shown.id.take(8)}"))
            Spacer(Modifier.width(Spacing.s))
            Text(relativeTime(shown.createdAt).asString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.testTag("note-reltime-${shown.id.take(8)}"))
        }
        if (menu != null) NoteMenuButton(note, shown, shownAuthor.shownName, menu, highlightSource)
    }
}

/** NIP-40: "Disappears in 2 h" / "Expired" for a note that carries an expiration; nothing (no height) for one that does not. Computed when the card composes, like the relative time. */
@Composable
fun ExpiryText(expiresAt: Long?, modifier: Modifier = Modifier) {
    val line = expiryLine(expiresAt) ?: return
    Text(line.asString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.testTag("note-expiry"))
}

@Composable
private fun NoteMenuButton(note: NoteUi, shown: Note, authorName: String, menu: NoteMenu, highlightSource: State<SourceCheck>?) {
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val copied = stringResource(R.string.note_copied)
    fun copy(text: String) = copyToClipboard(context, text, copied)
    Box {
        // IconButton keeps the 48 dp target
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("note-menu-${shown.id.take(8)}")) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.note_menu), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GuardedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.note_menu_copy_link)) },
                onClick = { open = false; scope.launch { runCatching { menu.link(shown) }.onSuccess(::copy) } },
                modifier = Modifier.testTag("note-menu-copy-link"),
            )
            // what the card shows: a highlight's passage only while its card draws it; read when the menu opens, from the card's own check
            val copyText = noteCopyText(shown, highlightSource?.value)
            if (copyText.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.note_menu_copy_text)) },
                    onClick = { open = false; copy(copyText) },
                    modifier = Modifier.testTag("note-menu-copy-text"),
                )
            }
            if (!note.isOwn && menu.canMute(shown)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mute_account, authorName)) },
                    onClick = { open = false; menu.mute(shown) },
                    modifier = Modifier.testTag("note-menu-mute"),
                )
            }
            if (menu.canMuteThread(shown)) {
                if (menu.threadMuted(shown)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.unmute_thread)) },
                        onClick = { open = false; menu.unmuteThread(shown) },
                        modifier = Modifier.testTag("note-menu-unmute-thread"),
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.mute_thread)) },
                        onClick = { open = false; menu.muteThread(shown) },
                        modifier = Modifier.testTag("note-menu-mute-thread"),
                    )
                }
            }
            // the shown note's author decides: an own repost of a stranger's note can still report the note
            if (menu.canReport(shown)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.report_action)) },
                    onClick = { open = false; menu.report(shown) },
                    modifier = Modifier.testTag("note-menu-report"),
                )
            }
            if (note.isOwn) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.note_menu_delete), color = if (note.deleting) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error) },
                    onClick = { open = false; confirm = true },
                    enabled = !note.deleting,
                    modifier = Modifier.testTag("note-menu-delete"),
                )
            }
        }
    }
    if (confirm) {
        val pictures = if (menu.hasServerPictures(shown)) "\n\n" + stringResource(R.string.note_delete_pictures) else ""
        ConfirmDialog(
            title = stringResource(R.string.note_delete_title), text = stringResource(R.string.note_delete_text) + pictures,
            confirm = stringResource(R.string.note_delete_confirm), confirmTag = "note-delete-confirm", destructive = true,
            onConfirm = { confirm = false; menu.delete(shown) }, onDismiss = { confirm = false },
        )
    }
}

/**
 * «Copy text» copies what the card shows (owner, backlog 137). A note: its text. A highlight: comment, empty line, passage
 * while the card shows the passage (an article or web source, or an `e` source the card's [source] check cleared, «not
 * found» included); the comment alone while the passage is held back or its source is muted, and "" without a comment.
 * Without the card's check an `e` source counts as held back. A sensitive cover plays no part, as for a note's text.
 */
internal fun noteCopyText(shown: Note, source: SourceCheck?): String {
    val h = shown.highlight ?: return shown.content
    val passageShown = shown.quotedId == null || source == SourceCheck.CLEAR
    return if (passageShown) Highlights.plainText(h) else h.comment?.trim().orEmpty()
}
