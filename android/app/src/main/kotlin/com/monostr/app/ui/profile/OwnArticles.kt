package com.monostr.app.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.monostr.app.R
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.ArticleDraftStore
import com.monostr.app.data.discardArticleDraft
import com.monostr.app.media.MediaUploader
import com.monostr.app.net.SendGate
import com.monostr.app.ui.common.ConfirmDialog
import com.monostr.app.ui.common.GuardedDropdownMenu
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.asString
import com.monostr.app.ui.common.relativeTime
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.common.userMessage
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Article
import com.monostr.nostr.repo.PublishRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

/** What an own article's «Delete» came to: [deleted] only when a relay accepted the request; [messages] to show in order. */
data class ArticleDeletion(val deleted: Boolean, val messages: List<UiText>)

/**
 * The own articles' drafts, «Discard» and «Delete», shared by the profile tab and the reader. The work runs in [background],
 * so leaving the screen does not cut a delete off before its pictures and its draft are gone.
 */
class OwnArticleActions(
    private val pubkey: String,
    private val publish: PublishRepository,
    private val drafts: ArticleDraftStore,
    private val uploader: MediaUploader,
    private val background: CoroutineScope,
    /** After an accepted delete: the article's pictures nothing else names leave the server; a text reports failures. */
    private val afterDelete: suspend (Article) -> UiText? = { null },
    /** Puts what the database holds now in place of the remembered version (cards elsewhere then show «deleted»). */
    private val stored: suspend (AddressRef) -> Unit = {},
    private val sendGate: SendGate = SendGate.OPEN,
) {
    /** Newest first; read off the main thread by the store. */
    suspend fun drafts(): List<ArticleDraft> = drafts.list(pubkey)

    /** Removes the draft [identifier] as it is on disk now (falling back to [shown]) with its fresh uploads. */
    suspend fun discard(identifier: String, shown: ArticleDraft? = null) {
        background.async {
            val draft = drafts.load(pubkey, identifier) ?: shown ?: return@async
            discardArticleDraft(drafts, pubkey, draft, uploader)
        }.await()
    }

    suspend fun delete(article: Article): ArticleDeletion {
        if (!sendGate.canSend.value) return ArticleDeletion(false, listOf(uiText(R.string.send_blocked_tor)))
        return background.async {
            val accepted = try {
                publish.deleteArticle(article).sentToAny
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@async ArticleDeletion(false, listOf(e.userMessage()))
            }
            if (!accepted) return@async ArticleDeletion(false, listOf(uiText(R.string.error_send_failed)))
            val messages = mutableListOf<UiText>(uiText(R.string.note_deleted))
            // the draft first: while it exists it protects the pictures it names
            bestEffort { drafts.load(pubkey, article.event.identifier)?.let { discardArticleDraft(drafts, pubkey, it, uploader) } }
            bestEffort { afterDelete(article)?.let(messages::add) }
            bestEffort { stored(article.ref) }
            ArticleDeletion(true, messages)
        }.await()
    }

    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // the request itself was accepted; what is left over stays (a draft, a picture on the server)
        }
    }
}

/** The drafts the «Drafts» section lists: new articles, and edits whose article is not in [articles] (an edit of a listed one shows on its row). */
fun shownDrafts(drafts: List<ArticleDraft>, articles: List<Article>?): List<ArticleDraft> {
    val listed = articles?.mapTo(HashSet()) { it.event.identifier }
    return drafts.filter { !it.isEdit || (listed != null && it.identifier !in listed) }
}

@Composable
fun WriteArticleRow(onWrite: () -> Unit) {
    OutlinedButton(onClick = onWrite, modifier = Modifier.padding(Spacing.l).testTag("articles-write"), shape = MaterialTheme.shapes.medium) {
        Icon(Icons.Outlined.Edit, contentDescription = null)
        Spacer(Modifier.width(Spacing.s))
        Text(stringResource(R.string.articles_write))
    }
}

@Composable
fun DraftsHeader() {
    Text(
        stringResource(R.string.articles_drafts),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s).testTag("articles-drafts"),
    )
}

/** Title (or «Untitled»), when it was last changed, «Not sent yet» for a send no relay accepted; ⋮ «Discard» asks once. */
@Composable
fun DraftRow(draft: ArticleDraft, onOpen: () -> Unit, onDiscard: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s).testTag("articles-draft-${draft.identifier}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                draft.title.ifBlank { stringResource(R.string.articles_untitled) },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(relativeTime(draft.updatedAt).asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (draft.pendingEventId != null) {
                    Text(stringResource(R.string.articles_not_sent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("articles-draft-not-sent"))
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("articles-draft-menu-${draft.identifier}")) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.note_menu))
            }
            GuardedDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.articles_discard), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; confirm = true },
                    modifier = Modifier.testTag("articles-draft-discard"),
                )
            }
        }
    }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.articles_discard_title), text = null,
            confirm = stringResource(R.string.articles_discard), confirmTag = "articles-discard-confirm", destructive = true,
            onConfirm = { confirm = false; onDiscard() }, onDismiss = { confirm = false },
        )
    }
}

/**
 * An own article's card with a ⋮ beside it: «Edit», «Delete» (asks once) and, while an edit draft exists ([edited]), «Discard changes»
 * (asks once). The card itself stays the shared [com.monostr.app.ui.common.AddressCard].
 */
@Composable
fun OwnArticleRow(
    article: Article,
    edited: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDiscardChanges: () -> Unit,
    card: @Composable (Modifier) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s)) {
        Row(verticalAlignment = Alignment.Top) {
            card(Modifier.weight(1f))
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("articles-menu-${article.coordinate}")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.note_menu))
                }
                OwnArticleMenu(menu, edited, onDismiss = { menu = false }, onEdit = onEdit, onAsk = { confirm = it })
            }
        }
        if (edited) {
            Text(
                stringResource(R.string.articles_edited),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = Spacing.xs).testTag("articles-edited-${article.event.identifier}"),
            )
        }
    }
    OwnArticleConfirm(confirm, onDismiss = { confirm = null }, onDelete = onDelete, onDiscardChanges = onDiscardChanges)
}

/** The entries of an own article's ⋮; [onAsk] opens the question for «Delete» or «Discard changes». */
@Composable
fun OwnArticleMenu(expanded: Boolean, edited: Boolean, onDismiss: () -> Unit, onEdit: () -> Unit, onAsk: (Int) -> Unit) {
    GuardedDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.list_edit)) },
            onClick = { onDismiss(); onEdit() },
            modifier = Modifier.testTag("articles-menu-edit"),
        )
        if (edited) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.articles_discard_changes)) },
                onClick = { onDismiss(); onAsk(ASK_DISCARD) },
                modifier = Modifier.testTag("articles-menu-discard-changes"),
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.note_delete_confirm), color = MaterialTheme.colorScheme.error) },
            onClick = { onDismiss(); onAsk(ASK_DELETE) },
            modifier = Modifier.testTag("articles-menu-delete"),
        )
    }
}

@Composable
fun OwnArticleConfirm(ask: Int?, onDismiss: () -> Unit, onDelete: () -> Unit, onDiscardChanges: () -> Unit) {
    when (ask) {
        ASK_DELETE -> ConfirmDialog(
            title = stringResource(R.string.articles_delete_title), text = null,
            confirm = stringResource(R.string.note_delete_confirm), confirmTag = "articles-delete-confirm", destructive = true,
            onConfirm = { onDismiss(); onDelete() }, onDismiss = onDismiss,
        )
        ASK_DISCARD -> ConfirmDialog(
            title = stringResource(R.string.articles_discard_title), text = null,
            confirm = stringResource(R.string.articles_discard), confirmTag = "articles-discard-confirm", destructive = true,
            onConfirm = { onDismiss(); onDiscardChanges() }, onDismiss = onDismiss,
        )
    }
}

internal const val ASK_DELETE = 1
internal const val ASK_DISCARD = 2
