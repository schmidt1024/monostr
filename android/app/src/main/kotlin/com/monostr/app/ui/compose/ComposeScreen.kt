package com.monostr.app.ui.compose

import com.monostr.tips.Kinds
import com.monostr.nostr.model.namedCommentRoot
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.platform.LocalUriHandler
import com.monostr.app.ui.article.NoUris
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.LocalOpenArticle
import com.monostr.app.ui.common.LocalOpenList
import androidx.compose.foundation.selection.toggleable
import com.monostr.nostr.PerfTrace
import com.monostr.app.net.SendGate
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.HorizontalDivider
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.monostr.app.nav.Routes
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.data.Draft
import com.monostr.app.data.DraftStore
import com.monostr.app.data.DraftTargets
import com.monostr.app.media.ImageTarget
import com.monostr.app.media.MediaUploader
import com.monostr.app.media.UploadedMedia
import com.monostr.app.media.UploadException
import com.monostr.app.media.VideoLimits
import com.monostr.app.media.VideoRules
import com.monostr.app.session.AccountBusy
import com.monostr.app.session.NostrSession
import com.monostr.app.share.PendingShare
import com.monostr.app.share.SharedIntake
import com.monostr.app.ui.common.Avatar
import com.monostr.app.ui.common.LocalQuoteLoader
import com.monostr.app.ui.common.QuoteCard
import com.monostr.app.ui.media.LinkPreviewCard
import com.monostr.app.ui.media.LinkPreviewRules
import com.monostr.app.ui.media.rememberDraftLink
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.asString
import com.monostr.app.ui.common.pluralText
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.common.uploadMessage
import com.monostr.app.ui.common.userMessage
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.Npub
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Article
import com.monostr.nostr.model.Expiration
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteAddress
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.AddressableRepository
import com.monostr.nostr.model.NoteMedia
import com.monostr.nostr.model.MentionTags
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.PollRepository
import com.monostr.nostr.repo.PublishRepository
import com.monostr.nostr.repo.ThreadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

/** One picture attached to the note being written (spec 5.2): uploading, uploaded, or failed. */
data class Attachment(
    val id: Long,
    /** The picked picture as a `content://` URI, or a received one's copy as a `file://` URI; the tile shows it, a retry reads it again. */
    val source: String,
    val progress: Float = 0f,
    val uploaded: UploadedMedia? = null,
    val error: UiText? = null,
    /** Spec 2026-10-27 video §3: the one video of the note. */
    val video: Boolean = false,
    /** The video's encode on the device, 0..1, while it runs; null otherwise. */
    val preparing: Float? = null,
    /** Shared from another app: on the note, but nothing of it leaves the device until «Upload» (see [ComposeController.uploadWaiting]). */
    val waiting: Boolean = false,
) {
    val uploading: Boolean get() = uploaded == null && error == null && !waiting
    /** The whole file is sent and the server still checks and stores it (owner 2026-11-19: a long video «hung at the end»). */
    val checking: Boolean get() = uploading && preparing == null && progress >= 1f
}

data class ComposeUiState(
    val replyTo: Note? = null,
    val sending: Boolean = false,
    val done: Boolean = false,
    val error: UiText? = null,
    val replyUnresolved: Boolean = false,
    val pendingResend: Boolean = false,
    /** Spec 4.1: the note being quoted, once loaded. */
    val quoted: Note? = null,
    val quoteUnresolved: Boolean = false,
    /** Spec 4.2: at most eight candidates for the `@partial` before the cursor. */
    val suggestions: List<Profile> = emptyList(),
    /** pubkey → name of the people picked so far; the text field shows their tokens as `@name`. */
    val mentionNames: Map<String, String> = emptyMap(),
    /** Spec 5.2 (Plan 10e): the pictures of this note, in the order they will appear. */
    val attachments: List<Attachment> = emptyList(),
    /** Spec 5.2: the note gets a content warning; only meaningful with pictures. */
    val sensitive: Boolean = false,
    /** Spec 2026-10-16 §8.2: the restored draft's text, once, for the field to take; cleared by [ComposeController.restoreApplied]. */
    val restoredText: String? = null,
    /** Spec 2026-10-29 article reader: the article being commented on, once loaded, with its title for the header. */
    val article: Note? = null,
    val articleTitle: String? = null,
    val articleUnresolved: Boolean = false,
    /** Polls task 6: the poll being written, or null for a plain note. Not part of the stored draft: leaving the composer drops it. */
    val poll: PollDraft? = null,
    /** Polls task 6: only the plain new-note composer offers the poll tool; set by the controller. */
    val pollOffered: Boolean = false,
    /** A shared text for the field, once; cleared by [ComposeController.sharedApplied]. */
    val sharedText: String? = null,
    /** True from a share's text until the first edit of it: no link preview meanwhile, so no request leaves before the user acted. */
    val sharedTextHeld: Boolean = false,
    /** Backlog 128: another app's share came into this composer, so Post and ✕ lead back to that app. */
    val fromShare: Boolean = false,
    /** NIP-40: the note disappears this many seconds after sending (one of [Expiration.LIFETIMES]), or null. Never remembered between notes. */
    val lifetime: Long? = null,
) {
    /** Shared pictures or a video wait for «Upload». */
    val hasWaiting: Boolean get() = attachments.any { it.waiting }
    /** Every picture is on the server: nothing uploading, nothing failed. */
    val attachmentsReady: Boolean get() = attachments.all { it.uploaded != null }
    /** Room for another picture, and the note is not frozen. */
    val canAttach: Boolean get() = attachments.size < NoteMedia.MAX_ATTACH && !sending && !pendingResend && poll == null
    /** Spec 2026-10-27 video §3: pictures, unless the note has its video. */
    val canAttachPictures: Boolean get() = canAttach && attachments.none { it.video }
    /** Spec 2026-10-27 video §3: one video, on a note without pictures. */
    val canAttachVideo: Boolean get() = attachments.isEmpty() && !sending && !pendingResend && poll == null
    /** Polls task 6: the poll tool, on a plain new note without pictures or video and without a poll yet. */
    val canAddPoll: Boolean get() = pollOffered && poll == null && attachments.isEmpty() && !sending && !pendingResend
}

class ComposeController(
    private val replyToId: String?,
    private val threads: ThreadRepository,
    private val publish: PublishRepository,
    private val scope: CoroutineScope,
    private val quoteId: String? = null,
    private val suggester: MentionSuggester? = null,
    private val suggestDelayMs: Long = 150,
    /** Null in tests that do not deal with pictures: then nothing can be attached. */
    private val uploader: MediaUploader? = null,
    /** A source the note no longer holds: a received picture's copy is deleted (spec 2026-10-16 §3). */
    private val release: (String) -> Unit = {},
    /** Spec 2026-10-16 §8: the drafts of [account]; null in tests without drafts (then leaving discards the pictures as before). */
    private val drafts: DraftStore? = null,
    private val account: String = "",
    /** Outlives the screen: the save on leaving still runs after the screen's scope is cancelled. */
    private val background: CoroutineScope? = null,
    /**
     * Outlives the session too (final review M2): a switch from a notification closes the session, and with it [background], while
     * the composer is open; the last save still lands, in [account]'s own file ([drafts] binds it). Null: [background].
     */
    private val draftWrites: CoroutineScope? = null,
    private val draftDelayMs: Long = 1_000,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** pubkey → shown name from the local database only (no network); restored drafts show their mentions with it. */
    private val localNames: suspend (List<String>) -> Map<String, String> = { emptyMap() },
    /** A text the new note starts with (a quote of an article: «\n\nnostr:naddr1…»); it wins over a stored draft's text. */
    val prefill: String? = null,
    /** Spec 2026-10-29 article reader: a comment under this article (kind 1111), optionally answering the comment [commentParentId]. */
    private val articleRef: AddressRef? = null,
    private val commentParentId: String? = null,
    /** Loads the article for [articleRef]; only the user's own relays and the database are asked (the reader just showed it). */
    private val addresses: AddressableRepository? = null,
    /** Whether anything may leave now; open only in tests. */
    private val sendGate: SendGate = SendGate.OPEN,
    /** Polls task 6: creates the poll; null in tests without polls (then no poll tool). */
    private val polls: PollRepository? = null,
    /** Counts the publish and every upload as work an account switch must not cut off. */
    private val busy: AccountBusy = AccountBusy(),
) {
    private val _state = MutableStateFlow(ComposeUiState(pollOffered = polls != null && replyToId == null && quoteId == null && articleRef == null))
    val state: StateFlow<ComposeUiState> = _state.asStateFlow()

    companion object {
        /** Backlog 93: pictures uploading at the same time. */
        const val MAX_PARALLEL_UPLOADS = 3
    }

    /** The event stored by an offline send; while set, [send] re-sends it instead of signing a new note. */
    private var pendingEventId: String? = null
    private var suggestJob: Job? = null
    private var nextAttachmentId = 0L
    private val uploads = HashMap<Long, Job>()
    /** Backlog 93: 20 pictures must not open 20 connections at once; the rest wait here. */
    private val uploadSlots = Semaphore(MAX_PARALLEL_UPLOADS)
    /**
     * True from the tap on Send until the send ends with an exception: while it is in flight, or once
     * it produced an event (sent, or stored for a resend), the pictures may be named by that event and must stay.
     */
    private var consumed = false
    private val target = DraftTargets.of(replyToId, quoteId, prefill, articleRef?.coordinate, commentParentId)
    /** The field's text as last reported by [onTextChange] (or restored). */
    private var text = ""
    /** False until the stored draft was read: before that nothing is written, so an early close cannot wipe it. */
    private var draftLoaded = false
    /** Completes when the stored draft was read (at once without a draft store): a share joins the restored draft, not the other way round. */
    private val draftRead = CompletableDeferred<Unit>().apply { if (drafts == null) complete(Unit) }
    /** The text the field held when it took the shared text; the first different text is the user's edit. */
    private var sharedField: String? = null
    private var saveJob: Job? = null
    /** The SHA-256s the stored draft names, as last read or written: a failed leave-save must not delete them. */
    @Volatile private var stored: Set<String> = emptySet()
    /**
     * Polls task 4, backlog 135: the poll or picture or video post the answered comment sits under: loaded, else as the
     * comment's own `E`, `K` and `P` name it; null when the target is no such comment or neither gives a root.
     */
    @Volatile private var commentRoot: Note? = null
    /**
     * Backlog 135: the article an answered comment sits under when the composer came by `replyTo` (a thread, a notification),
     * found by the comment's `A` tag as the article screen's route finds it by its own; null otherwise.
     */
    @Volatile private var commentArticle: Note? = null
    /** A comment whose root did not load is asked for once more on send, not on every tap. */
    private var rootRetried = false

    fun start() {
        prefill?.takeIf { it.isNotEmpty() }?.let { p ->
            text = p
            _state.update { it.copy(restoredText = p) }
        }
        drafts?.let { store -> scope.launch { restoreDraft(store) } }
        suggester?.let { s ->
            scope.launch {
                try {
                    s.preload()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // no follows: the local name search alone still suggests
                }
            }
        }
        if (articleRef != null) scope.launch { loadArticleTarget(articleRef) }
        if (replyToId != null) scope.launch {
            try {
                // spec perf2 C6: the reply target is one note; the thread's root, walk and replies are not needed for it
                val n = threads.note(replyToId)
                // polls task 4: an answer to a comment under a poll, a media post or an article stays a NIP-22 comment of its root.
                // Resolved before replyTo is shown: the send waits for replyTo, so it never goes out as kind 1 meanwhile
                n?.let { resolveCommentRoot(it) }
                n?.let { _state.update { s -> s.copy(replyTo = it) } }
                if (n == null) {
                    _state.update { it.copy(replyUnresolved = true, error = uiText(R.string.compose_error_reply_target)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(replyUnresolved = true, error = uiText(R.string.compose_error_reply_target)) }
            }
        }
        if (quoteId != null) scope.launch {
            val quoted = try {
                threads.note(quoteId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // a send tapped while the quote was loading left quote_missing behind; the loaded quote clears it
            _state.update { if (quoted != null) it.copy(quoted = quoted, error = null) else it.copy(quoteUnresolved = true, error = uiText(R.string.quote_missing)) }
        }
    }

    /**
     * The root [n] (a comment) is answered under: its poll, picture or video post or (backlog 139) note as it loaded, its own
     * id, kind and author (never the comment's claim), and only when it is of the kind the comment names; else, while nothing is known of it, as
     * the comment names it in its own tags (NIP-22: the parent's root scope); its article. A root that loaded as something
     * else (a stranger's comment may name a kind 1 note as a picture post), one its author withdrew and a failed read stay
     * null, and the send refuses.
     */
    private suspend fun resolveCommentRoot(n: Note) {
        if (n.kind != Kinds.COMMENT) return
        n.commentRootId?.let { rootId -> commentRoot = quietRead { lookUpRoot(n, rootId) } }
        if (articleRef == null) n.articleParent?.let { ref -> commentArticle = quietRead { loadArticle(ref)?.asNote() } }
    }

    private suspend fun lookUpRoot(n: Note, rootId: String): Note? {
        val loaded = threads.note(rootId)
        // backlog 139: a kind 1 note is a root only when the comment names it as one; it takes no comments by itself
        if (loaded != null) return loaded.takeIf { if (it.kind == 1) n.commentRootKind == 1 else it.takesComments && (n.commentRootKind == null || it.kind == n.commentRootKind) }
        return if (threads.withdrawn(rootId)) null else n.namedCommentRoot()
    }

    private suspend fun <T> quietRead(read: suspend () -> T?): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The article at [ref], as the article screen's route loads it: only the user's own relays and the database are asked. */
    private suspend fun loadArticle(ref: AddressRef): Article? =
        (addresses?.let { (it.cached(ref, false) as? AddressResult.Found) ?: it.get(ref, false) } as? AddressResult.Found)?.let { Article.parse(it.event) }

    /** The article and, when answering a comment, that comment; a target that does not load blocks the send with the reply-target error. */
    private suspend fun loadArticleTarget(ref: AddressRef) {
        try {
            val article = loadArticle(ref)
            val parent = commentParentId?.let { threads.note(it) }
            if (article == null || (commentParentId != null && parent == null)) {
                _state.update { it.copy(articleUnresolved = true, error = uiText(R.string.compose_error_reply_target)) }
                return
            }
            _state.update { it.copy(article = article.asNote(), articleTitle = article.title, replyTo = parent) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(articleUnresolved = true, error = uiText(R.string.compose_error_reply_target)) }
        }
    }

    private suspend fun restoreDraft(store: DraftStore) {
        val draft = try {
            store.load(account, target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // spec §9: an unreadable store → the composer works as without drafts
        }
        stored = draft?.attachments.orEmpty().mapTo(HashSet()) { it.sha256 }
        if (draft != null) {
            _state.update { s ->
                // the user was faster than the disk: keep what is on screen (pictures, or a poll, which takes none)
                if (s.attachments.isNotEmpty() || s.poll != null) s
                else {
                    // only the server copy is kept: the tile shows the uploaded picture, a local copy is long gone
                    val restored = draft.attachments.map { m -> Attachment(nextAttachmentId++, m.url, progress = 1f, uploaded = m, video = m.isVideo) }
                    s.copy(attachments = restored, sensitive = draft.sensitive && restored.isNotEmpty())
                }
            }
            // a lifetime chosen meanwhile wins, Off too (final review M1); one that is no choice any more restores none
            if (!lifetimeTouched) _state.update { it.copy(lifetime = draft.lifetime?.takeIf { l -> l in Expiration.LIFETIMES }) }
            if (text.isEmpty() && draft.text.isNotEmpty()) {
                text = draft.text
                val names = restoredNames(draft.text)
                _state.update { it.copy(restoredText = draft.text, mentionNames = names + it.mentionNames) }
            }
        }
        draftLoaded = true
        draftRead.complete(Unit)
    }

    /** Names of the draft's mentions known locally; unknown pubkeys stay raw, a failing lookup restores without names. */
    private suspend fun restoredNames(text: String): Map<String, String> {
        val pubkeys = MentionTags.pubkeys(text)
        if (pubkeys.isEmpty()) return emptyMap()
        return try {
            localNames(pubkeys)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** The field took (or ignored) [ComposeUiState.restoredText]. */
    fun restoreApplied() = _state.update { it.copy(restoredText = null) }

    private fun currentDraft() = Draft(text, _state.value.sensitive, _state.value.attachments.mapNotNull { it.uploaded }, now(), _state.value.lifetime)

    private fun scheduleSave() {
        if (drafts == null || !draftLoaded || consumed) return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(draftDelayMs)
            saveDraft(currentDraft())
        }
    }

    /** Spec 2026-10-16 §8.2: right away, e.g. when the screen stops or a picture is removed. */
    fun saveDraftNow() {
        if (drafts == null || !draftLoaded || consumed) return
        saveJob?.cancel()
        val draft = currentDraft()
        (draftWrites ?: background ?: scope).launch { saveDraft(draft) }
    }

    /** True when written (an empty draft removes the key). */
    private suspend fun saveDraft(draft: Draft): Boolean {
        val store = drafts ?: return false
        return try {
            store.save(account, target, draft)
            stored = draft.attachments.mapTo(HashSet()) { it.sha256 } // an empty draft names nothing
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false // spec §9: the composer works as without drafts
        }
    }

    private suspend fun clearDraft() {
        saveJob?.cancel()
        val store = drafts ?: return
        try {
            store.remove(account, target)
            stored = emptySet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // spec §9: best effort
        }
    }

    fun onTextChange(text: String, cursor: Int) {
        if (text != this.text) {
            this.text = text
            scheduleSave()
        }
        if (_state.value.sharedTextHeld && sharedField != null && text != sharedField) _state.update { it.copy(sharedTextHeld = false) }
        val s = suggester ?: return
        suggestJob?.cancel()
        val active = MentionQuery.active(text, cursor)
        if (active == null) {
            _state.update { it.copy(suggestions = emptyList()) }
            return
        }
        suggestJob = scope.launch {
            delay(suggestDelayMs) // the local name search reads every stored kind 0; wait for a typing pause
            val found = try {
                s.suggest(active.query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { it.copy(suggestions = found) }
        }
    }

    /** Replaces the `@partial` before [cursor] by the picked person's `nostr:npub`; null when no mention is being typed. */
    fun pick(text: String, cursor: Int, profile: Profile): MentionQuery.Edit? {
        val active = MentionQuery.active(text, cursor) ?: return null
        suggestJob?.cancel()
        _state.update { it.copy(suggestions = emptyList(), mentionNames = it.mentionNames + (profile.pubkey to profile.shownName)) }
        return MentionQuery.replace(text, active, cursor, profile.pubkey)
    }

    /** Spec 5.2: the picked pictures join the note, as far as there is room, and start uploading at once. */
    fun attach(sources: List<String>) {
        if (refusedUpload()) {
            sources.forEach(release)
            return
        }
        val up = uploader
        var noRoom = false
        val taken = if (up == null || !_state.value.canAttachPictures) {
            emptyList()
        } else {
            val free = (NoteMedia.MAX_ATTACH - _state.value.attachments.size).coerceAtLeast(0)
            // a picture already on the note, or twice in the pick, is taken once
            val known = _state.value.attachments.mapTo(HashSet()) { it.source }
            val fresh = sources.filter { known.add(it) }
            noRoom = fresh.size > free
            fresh.take(free)
        }
        for (source in taken) {
            val id = nextAttachmentId++
            _state.update { it.copy(attachments = it.attachments + Attachment(id, source), error = null) }
            startUpload(up!!, id, source)
        }
        // backlog 93: pictures beyond the 20 are dropped, and the user is told (a duplicate is not «no room»)
        if (noRoom) _state.update { it.copy(error = uiText(R.string.compose_attach_limit)) }
        sources.filterNot { it in taken || _state.value.attachments.any { a -> a.source == it } }.forEach(release)
    }

    /**
     * Spec 2026-10-27 video §3: the picked video, when the note has room for it and it lasts at most the server's limit for the
     * account (2 minutes by default; else the message naming it, and no tile); it is encoded and uploaded at once.
     */
    fun attachVideo(source: String) {
        val up = uploader
        if (up == null || !_state.value.canAttachVideo) {
            release(source)
            return
        }
        if (refusedUpload()) {
            release(source)
            return
        }
        scope.launch {
            val duration = try {
                up.videoDurationMs(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // an Error too (out of memory, a media library's own Error): a message, never a closed app
                _state.update { it.copy(error = e.uploadMessage()) }
                release(source)
                return@launch
            }
            if (!_state.value.canAttachVideo) return@launch release(source) // something got on the note meanwhile
            val id = nextAttachmentId++
            _state.update { it.copy(attachments = it.attachments + Attachment(id, source, video = true, preparing = 0f), error = null) }
            // the server is asked only for a source longer than every account gets: ordinary videos cost no signature and no round trip.
            // The tile shows its preparing state meanwhile (the signer may take a moment)
            vetAndUploadVideo(up, id, source, duration)
        }
    }

    /** The limits check of a video's tile (shown as preparing), then its upload; a too long one loses its tile and its source. */
    private suspend fun vetAndUploadVideo(up: MediaUploader, id: Long, source: String, duration: Long) {
        val limits = if (duration > VideoLimits.DEFAULT.maxSourceMs) up.videoLimits() else VideoLimits.DEFAULT
        if (_state.value.attachments.none { it.id == id }) return // removed while the limits were fetched: removeAttachment released it
        if (VideoRules.tooLong(duration, limits.maxSourceMs)) {
            uploads.remove(id)?.cancel()
            _state.update { s -> s.copy(attachments = s.attachments.filterNot { it.id == id }, error = pluralText(R.plurals.compose_video_too_long, limits.minutes, limits.minutes)) }
            release(source)
            return
        }
        startVideoUpload(up, id, source)
    }

    /**
     * What another app shared: its pictures or its video join the note as waiting tiles, as far as the room rules allow (the rest
     * is released, and the user is told), and its text is handed to the field. Nothing is uploaded or fetched here. Waits for the
     * stored draft, so a restored draft and the share end up together.
     */
    fun offerShared(share: PendingShare) {
        scope.launch {
            draftRead.await()
            val up = uploader
            var left = share.dropped
            for (item in share.items) {
                val s = _state.value
                if (s.attachments.any { it.source == item.source }) continue // taken once: the tile already holds this copy
                val room = up != null && if (item.video) s.canAttachVideo else s.canAttachPictures
                if (!room) {
                    left = true
                    release(item.source)
                    continue
                }
                val id = nextAttachmentId++
                _state.update { it.copy(attachments = it.attachments + Attachment(id, item.source, video = item.video, waiting = true)) }
            }
            // the field is set to the new text later: until then no text the field reports is the user's edit
            if (share.text != null) sharedField = null
            _state.update { s ->
                s.copy(
                    // what could not be read is said before the limit: the user cannot guess it, while a full note shows itself
                    error = when {
                        share.unreadable -> uiText(R.string.compose_share_unreadable)
                        left -> uiText(R.string.compose_attach_limit)
                        else -> s.error
                    },
                    // a second text before the field took the first: both go in, the second below
                    sharedText = share.text?.let { text -> s.sharedText?.let { SharedIntake.join(it, text) } ?: text } ?: s.sharedText,
                    sharedTextHeld = s.sharedTextHeld || share.text != null,
                    fromShare = true,
                )
            }
        }
    }

    /** The field holds [fieldText] now: the shared text is taken, and the next different text is the user's own edit. */
    fun sharedApplied(fieldText: String) {
        sharedField = fieldText
        _state.update { it.copy(sharedText = null) }
    }

    /** «Upload»: every waiting tile goes the way a picked one does. Refused as a whole while nothing may leave. */
    fun uploadWaiting() {
        val up = uploader ?: return
        if (refusedUpload()) return
        for (a in _state.value.attachments.filter { it.waiting }) {
            if (a.video) {
                patch(a.id) { it.copy(waiting = false, preparing = 0f) }
                scope.launch {
                    val duration = try {
                        up.videoDurationMs(a.source)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // removed while its length was read: removeAttachment released it, and a gone tile has no error
                        if (_state.value.attachments.none { it.id == a.id }) return@launch
                        _state.update { s -> s.copy(attachments = s.attachments.filterNot { it.id == a.id }, error = e.uploadMessage()) }
                        release(a.source)
                        return@launch
                    }
                    // the same for a length read in full: no limits asked for a gone tile
                    if (_state.value.attachments.none { it.id == a.id }) return@launch
                    vetAndUploadVideo(up, a.id, a.source, duration)
                }
            } else {
                patch(a.id) { it.copy(waiting = false) }
                startUpload(up, a.id, a.source)
            }
        }
    }

    /** The tile's progress is half encode, half upload. */
    private fun startVideoUpload(up: MediaUploader, id: Long, source: String) {
        uploads[id] = scope.launch {
            busy.track {
                try {
                    val media = up.uploadVideo(
                        source,
                        onPreparing = { p -> patch(id) { it.copy(preparing = p, progress = p / 2) } },
                        onProgress = { p -> patch(id) { it.copy(preparing = null, progress = 0.5f + p / 2) } },
                    )
                    patch(id) { it.copy(uploaded = media, preparing = null, progress = 1f) }
                    scheduleSave()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // an encode can end in an Error (out of memory on a large video): the tile says so, the app stays open
                    val message = if (e is UploadException.TooLarge) uiText(R.string.upload_video_too_large) else e.uploadMessage()
                    patch(id) { it.copy(error = message, preparing = null) }
                }
            }
        }
    }

    private fun startUpload(up: MediaUploader, id: Long, source: String) {
        uploads[id] = scope.launch {
            busy.track {
                try {
                    // a waiting upload holds no slot; cancelling it (remove) simply leaves the queue
                    val media = uploadSlots.withPermit { up.upload(source, ImageTarget.NOTE) { p -> patch(id) { it.copy(progress = p) } } }
                    patch(id) { it.copy(uploaded = media, progress = 1f) }
                    scheduleSave()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    patch(id) { it.copy(error = e.uploadMessage()) }
                }
            }
        }
    }

    private fun patch(id: Long, change: (Attachment) -> Attachment) =
        _state.update { s -> s.copy(attachments = s.attachments.map { if (it.id == id) change(it) else it }) }

    /** Uploads a failed picture again. */
    fun retry(id: Long) {
        val up = uploader ?: return
        if (_state.value.sending) return
        val a = _state.value.attachments.firstOrNull { it.id == id } ?: return
        if (a.error == null || refusedUpload()) return
        patch(id) { it.copy(error = null, progress = 0f) }
        if (a.video) startVideoUpload(up, id, a.source) else startUpload(up, id, a.source)
    }

    /** Before the file is prepared and before the signer: an upload asks it for its authorization. The text stays as it is. */
    private fun refusedUpload(): Boolean {
        if (sendGate.canSend.value) return false
        _state.update { it.copy(error = uiText(R.string.send_blocked_tor)) }
        return true
    }

    /** Takes a picture off the note; one that is already on the server is deleted there (spec 5.2). */
    fun removeAttachment(id: Long) {
        val a = _state.value.attachments.firstOrNull { it.id == id } ?: return
        if (_state.value.pendingResend || _state.value.sending) return
        uploads.remove(id)?.cancel()
        _state.update { s ->
            val left = s.attachments.filterNot { it.id == id }
            s.copy(attachments = left, sensitive = s.sensitive && left.isNotEmpty(), error = null)
        }
        // the same picture twice on the server is one blob: it goes with the last tile that names it
        val media = a.uploaded
        if (media != null && _state.value.attachments.none { it.uploaded?.sha256 == media.sha256 }) uploader?.discard(media)
        release(a.source)
        // the removed picture is gone from the server: the stored draft must not name it any more
        saveDraftNow()
    }

    /** The composer is gone: the local copies of received pictures go too, sent or not. */
    fun releaseSources() = _state.value.attachments.forEach { release(it.source) }

    /** Chooses how long the note lives; a value that is no [Expiration.LIFETIMES] entry means none. Frozen while sending. */
    fun setLifetime(seconds: Long?) {
        // marked first: a draft read ending in between must not overwrite the choice (while sending the lifetime is frozen anyway)
        lifetimeTouched = true
        var taken = false
        _state.update { s ->
            taken = !s.sending && !s.pendingResend
            if (taken) s.copy(lifetime = seconds?.takeIf { l -> l in Expiration.LIFETIMES }) else s
        }
        if (!taken) return // ignored: nothing changed, nothing to save (final review M7)
        scheduleSave()
    }

    /** Final review M1: the user chose a lifetime (Off too); the draft read that ends later leaves it alone. */
    @Volatile private var lifetimeTouched = false

    fun setSensitive(on: Boolean) {
        _state.update { if (it.sending) it else it.copy(sensitive = on && it.attachments.isNotEmpty()) }
        scheduleSave()
    }

    /**
     * The composer is being left. Spec 2026-10-16 §8.2: the unsent note stays as the draft of its target,
     * pictures included, so nothing is deleted at the server. Without a draft store (or when it cannot be
     * written, or the stored draft was not read yet) the pictures of a note that was never sent are deleted
     * as before (spec 5.2), except those the stored draft still names. Pictures of a note that went out, or waits for a resend, stay. Starts nothing on
     * [scope]: it is called from `onCleared`, where that scope is already cancelled.
     */
    fun discardUnsent() {
        if (consumed) return
        uploads.values.forEach { it.cancel() }
        uploads.clear()
        saveJob?.cancel()
        val uploaded = _state.value.attachments.mapNotNull { it.uploaded }.distinctBy { it.sha256 }
        val bg = background
        if (drafts == null || bg == null || !draftLoaded) {
            uploaded.forEach { uploader?.discard(it) }
            return
        }
        val draft = currentDraft()
        (draftWrites ?: bg).launch {
            // the draft stored before still names its pictures: only the others go, and only by a session still running (never
            // a request of this account after a switch)
            if (!saveDraft(draft)) bg.launch { uploaded.filter { it.sha256 !in stored }.forEach { uploader?.discard(it) } }
        }
    }

    /** Polls task 6: starts a poll under the text, if the tool is offered and nothing is attached. */
    fun addPoll() = _state.update { if (it.canAddPoll) it.copy(poll = PollDraft(), error = null) else it }

    /** Polls task 6: back to the plain note. */
    fun removePoll() = _state.update { if (it.sending || it.pendingResend) it else it.copy(poll = null, error = null) }

    /** Polls task 6: the text of choice [i], cut to 25 characters (the field refuses more). */
    fun setChoice(i: Int, text: String) = changePoll { p -> if (i in p.choices.indices) p.copy(choices = p.choices.toMutableList().also { it[i] = PollDraft.limit(text) }) else p }

    fun addChoice() = changePoll { p -> if (p.choices.size < PollDraft.MAX_CHOICES) p.copy(choices = p.choices + "") else p }

    fun setLength(days: Int, hours: Int, minutes: Int) = changePoll { it.withLength(days, hours, minutes) }

    /** Voters may pick several choices, or one. */
    fun setMultiple(multiple: Boolean) = changePoll { it.copy(multiple = multiple) }

    private fun changePoll(change: (PollDraft) -> PollDraft) = _state.update { s -> if (s.sending || s.pendingResend) s else s.poll?.let { s.copy(poll = change(it)) } ?: s }

    /** [noPreview]: the link card was put away while writing (owner 2026-11-12): the note says so with [com.monostr.nostr.model.NoPreview]. */
    fun send(text: String, noPreview: Boolean = false) {
        if (_state.value.sending) return
        val quoting = quoteId != null
        val attachments = _state.value.attachments
        if (attachments.any { it.uploaded == null }) {
            _state.update { it.copy(error = uiText(R.string.compose_error_uploads)) }
            return
        }
        val poll = _state.value.poll
        if (poll != null && (text.isBlank() || !poll.valid())) {
            _state.update { it.copy(error = uiText(R.string.compose_error_empty)) }
            return
        }
        if (text.isBlank() && !quoting && attachments.isEmpty()) {
            _state.update { it.copy(error = uiText(R.string.compose_error_empty)) }
            return
        }
        if (replyToId != null && _state.value.replyTo == null) {
            _state.update { it.copy(error = uiText(R.string.compose_error_reply_target)) }
            return
        }
        if (quoting && _state.value.quoted == null) {
            _state.update { it.copy(error = uiText(R.string.quote_missing)) }
            return
        }
        if (articleRef != null && _state.value.article == null) {
            _state.update { it.copy(error = uiText(R.string.compose_error_reply_target)) }
            return
        }
        val answered = _state.value.replyTo
        // a comment is answered with a comment of the root it found here (the card's cheap rule only reads the comment's
        // claim); without one it would fall through to a kind 1 reply, never right
        val refused = answered?.kind == Kinds.COMMENT && commentRoot == null && articleRef == null && commentArticle == null
        if (refused && answered?.kind == Kinds.COMMENT && !rootRetried) {
            // its root was not found when the composer opened: asked once more, then sent or refused
            rootRetried = true
            scope.launch { resolveCommentRoot(answered); send(text, noPreview) }
            return
        }
        if (refused) {
            // nothing was sent: the root the comment hangs under could not be loaded as what it claims to be
            _state.update { it.copy(error = uiText(R.string.compose_error_reply_target)) }
            return
        }
        // refused before anything is frozen: the text and pictures stay an ordinary draft
        if (!sendGate.canSend.value) {
            _state.update { it.copy(error = uiText(R.string.send_blocked_tor)) }
            return
        }
        // synchronously, before the launch: the pictures are frozen and protected from this tap on
        val firstSend = pendingEventId == null
        consumed = true
        saveJob?.cancel() // a pending save must not bring back the draft this send takes along
        _state.update { it.copy(sending = true, error = null) }
        PerfTrace.mark("compose send tap reply=${replyToId != null} article=${articleRef != null}")
        scope.launch {
            busy.track<Unit> {
                try {
                    val parent = _state.value.replyTo
                    val quoted = _state.value.quoted
                    val pending = pendingEventId
                    val media = attachments.mapNotNull { it.uploaded?.toAttachment() }
                    val sensitive = _state.value.sensitive
                    val lifetime = _state.value.lifetime
                    val result = when {
                        pending != null -> publish.resend(pending)
                        // polls task 6: the end counts from the moment of sending
                        poll != null -> checkNotNull(polls).create(text, poll.filled(), now() + poll.seconds, poll.multiple, noPreview, lifetime)
                        articleRef != null -> publish.comment(text, checkNotNull(_state.value.article), parent, media, sensitive, noPreview, lifetime)
                        // polls task 4, backlog 135: a reply to a poll or a picture or video post is a comment (NIP-22), also one to
                        // a comment under it once its root is found
                        parent != null && parent.takesComments -> publish.comment(text, parent, null, media, sensitive, noPreview, lifetime)
                        parent != null && commentRoot != null -> publish.comment(text, checkNotNull(commentRoot), parent, media, sensitive, noPreview, lifetime)
                        parent != null && commentArticle != null -> publish.comment(text, checkNotNull(commentArticle), parent, media, sensitive, noPreview, lifetime)
                        parent != null -> publish.reply(text, parent, media, sensitive, noPreview, lifetime)
                        quoted != null -> publish.quote(text, quoted, media, sensitive, lifetime)
                        else -> publish.post(text, media, sensitive, noPreview, lifetime)
                    }
                    PerfTrace.mark("compose send result ok=${result.successRelays.size} failed=${result.failedRelays}")
                    pendingEventId = if (result.sentToAny) null else result.eventId
                    if (!result.sentToAny && !sendGate.canSend.value) {
                        // Tor went during the send. The text stays a draft, not only a stored event nobody sends; a tap with Tor back sends that same event
                        consumed = false
                        _state.update { it.copy(sending = false, pendingResend = true, error = uiText(R.string.send_blocked_tor)) }
                        scheduleSave()
                        return@track
                    }
                    // spec 2026-10-16 §8.2: sent, or stored for a resend that names the pictures: the draft is done
                    clearDraft()
                    PerfTrace.mark("compose send draft cleared")
                    _state.update {
                        it.copy(
                            sending = false, done = result.sentToAny, pendingResend = !result.sentToAny,
                            error = if (result.sentToAny) null else uiText(R.string.compose_notice_offline),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (firstSend) consumed = false // no event was produced: the pictures are unused again; a stored event still names them
                    _state.update { it.copy(sending = false, error = e.userMessage()) }
                    scheduleSave() // the save cancelled by the tap on Send
                }
            }
        }
    }
}

/** The composer's draft saves that must outlive the session (a switch closes it while the composer is open); bound to their account. */
private object DraftWrites {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

@HiltViewModel
class ComposeViewModel @Inject constructor(
    session: NostrSession,
    handle: SavedStateHandle,
    @ApplicationContext context: Context,
    drafts: DraftStore,
    busy: AccountBusy,
) : ViewModel() {
    private val ready = session.requireReady()
    val quoteId: String? = handle["quote"]
    private val received = ReceivedImages.dir(context)
    val controller = ComposeController(
        handle["replyTo"], ready.threads, ready.publish, viewModelScope, quoteId = quoteId,
        suggester = MentionSuggester(ready.feed, ready.profiles, ready.search, ready.pubkey),
        uploader = ready.media,
        release = { ReceivedImages.release(it, received) },
        drafts = drafts, account = ready.pubkey, background = ready.engine.backgroundScope, draftWrites = DraftWrites.scope,
        localNames = { keys -> ready.profiles.local(keys).associate { it.pubkey to it.shownName } },
        prefill = handle["text"],
        articleRef = handle.get<String>("article")?.let { NoteAddress.decode("nostr:$it") },
        commentParentId = handle["parent"],
        addresses = ready.addresses,
        sendGate = ready.sendGate,
        polls = ready.polls,
        busy = busy,
    )
    val prefill: String? = handle["text"]
    /** The article «Share as note» opened this composer for; a typed or pasted link gets no card. */
    val prefillArticle: AddressRef? = articlePrefillRef(prefill)
    /** The user's own picture beside the text, like X's editor (2026-10-30). */
    val self: StateFlow<Profile> = ready.profiles.observe(ready.pubkey).stateIn(viewModelScope, SharingStarted.Eagerly, Profile.empty(ready.pubkey))
    init {
        ReceivedImages.sweep(received, System.currentTimeMillis())
        controller.start()
    }

    /** Only the plain new note takes what another app shared (the nav host's rule, from the same arguments). */
    val takesShares: Boolean = Routes.isPlainCompose { handle.get<String>(it) }

    /**
     * Takes each share while it runs; the screen runs it only while it is at least started, so a composer under a chat never
     * takes one. A share is taken once, so no second composer gets it; the offer itself runs on the view model's scope.
     */
    suspend fun takeShares() {
        if (!takesShares) return
        SharedIntake.pending.filterNotNull().collect { SharedIntake.take()?.let(controller::offerShared) }
    }

    // lifecycle 2.11 cancels viewModelScope before this runs; discardUnsent starts nothing on it
    override fun onCleared() {
        controller.discardUnsent()
        controller.releaseSources()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ComposeScreen(onDone: () -> Unit, onBackToSharer: () -> Unit = {}, vm: ComposeViewModel = hiltViewModel()) {
    val state by vm.controller.state.collectAsStateWithLifecycle()
    // spec 2026-10-16 §3: the state-based field (it can receive pasted pictures); saved across rotation and process death
    val field = rememberTextFieldState()
    val mentionOutput = remember(state.mentionNames) { MentionOutput(state.mentionNames) }
    val mentionInput = remember(state.mentionNames) { MentionInput(state.mentionNames) }
    val context = LocalContext.current
    // spec 2026-10-16 §3: pictures pasted (long press → Paste, clipboard suggestions) or inserted by the keyboard join the note;
    // the URIs are taken here: pictures attach as copies (the grant is temporary), pictures without room are left so the
    // keyboard learns they were not taken, other URIs are dropped; text stays for the field, which never inserts a URI
    val receiver = remember(vm, context) {
        val dir = ReceivedImages.dir(context)
        ReceiveContentListener { content ->
            val now = vm.controller.state.value
            var room = if (now.canAttachPictures) NoteMedia.MAX_ATTACH - now.attachments.size else 0
            val picked = ArrayList<String>()
            val rest = content.consume { item ->
                val uri = item.uri ?: return@consume false
                val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                val image = ReceivedImages.accept(uri.scheme, uri.authority, type, context.packageName)
                val attached = image && room > 0
                if (attached) {
                    room--
                    picked += ReceivedImages.keep(context.contentResolver, uri, type!!, dir)
                }
                ReceivedImages.taken(image, attached, hasText = item.text != null)
            }
            if (picked.isNotEmpty()) vm.controller.attach(picked)
            rest
        }
    }
    // every change of text or cursor — typing, paste, keyboard, a picked mention — reaches the controller
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() to field.selection.end }.collect { (text, cursor) -> vm.controller.onTextChange(text, cursor) }
    }
    // spec 2026-10-16 §8.2: the draft's text with the cursor at the end; a text the field already has (rotation, process death) wins
    LaunchedEffect(state.restoredText) {
        val restored = state.restoredText ?: return@LaunchedEffect
        // a prefill (the quoted article's link) leaves the cursor in front, where the user's own words go
        if (field.text.isEmpty()) {
            if (restored == vm.prefill) field.edit { replace(0, length, restored); selection = TextRange(0) } else field.setTextAndPlaceCursorAtEnd(restored)
        }
        vm.controller.restoreApplied()
    }
    // a shared text joins what is written; it waits for the restored draft text, so the draft is in the field first
    LaunchedEffect(state.sharedText, state.restoredText) {
        val shared = state.sharedText ?: return@LaunchedEffect
        if (state.restoredText != null) return@LaunchedEffect
        val joined = SharedIntake.join(field.text.toString(), shared)
        field.setTextAndPlaceCursorAtEnd(joined)
        vm.controller.sharedApplied(joined)
    }
    // spec 2026-12-03 «Into the composer»: a share is taken only while this screen is started, never by one hidden under a chat
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.takeShares() } }
    // leaving the app with the composer open saves at once, not a second later
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.controller.saveDraftNow() }
    // backlog 128 (owner 2026-12-03, as on X): after Post or ✕ of a composer a share came into, the user is back in the sharing
    // app. Read before onDone: that pops this screen and its view model. The system's back stays a plain back inside Monostr
    val leave = {
        val toSharer = vm.controller.state.value.fromShare
        onDone()
        if (toSharer) onBackToSharer()
    }
    LaunchedEffect(state.done) { if (state.done) leave() }
    // the system photo picker needs no permission (spec 5.2); it hands back content:// URIs
    val onPicked: (List<Uri>) -> Unit = { uris -> if (uris.isNotEmpty()) vm.controller.attach(uris.map { it.toString() }) }
    // backlog 93: one multi picker for all 20 places; the controller drops the surplus and says so. It cannot be
    // asked for exactly one, so the last free place uses the single picker
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(NoteMedia.MAX_ATTACH), onPicked)
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> onPicked(listOfNotNull(uri)) }
    val imagesOnly = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly) }
    // spec 2026-10-27 video §3: exactly one video
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.controller.attachVideo(it.toString()) } }
    val videoOnly = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly) }
    val self by vm.self.collectAsStateWithLifecycle()
    // the link whose card was put away with its X: the sent note then says «no card» too (owner 2026-11-12)
    var dismissedLink by rememberSaveable { mutableStateOf<String?>(null) }
    var expireOpen by rememberSaveable { mutableStateOf(false) }
    val canSend = !state.sending && (field.text.isNotBlank() || vm.quoteId != null || state.attachments.isNotEmpty()) &&
        (state.poll?.let { it.valid() && field.text.isNotBlank() } ?: true) &&
        state.attachmentsReady && !state.replyUnresolved && !state.quoteUnresolved && !state.articleUnresolved
    // 2026-10-30, like X's editor: close left, a small «Post» pill right, the picture beside a frameless text, the tools above the keyboard
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = leave, modifier = Modifier.testTag("compose-close")) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close)) } },
                actions = {
                    Button(
                        onClick = {
                            val text = field.text.toString()
                            vm.controller.send(text, noPreview = dismissedLink != null && dismissedLink == LinkPreviewRules.firstPreviewUrl(text))
                        },
                        enabled = canSend,
                        contentPadding = PaddingValues(horizontal = Spacing.l),
                        modifier = Modifier.padding(end = Spacing.m).height(36.dp).testTag("compose-send"),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(stringResource(when {
                            state.sending -> R.string.state_sending
                            state.pendingResend -> R.string.action_send_again
                            else -> R.string.action_send
                        }), style = MaterialTheme.typography.labelLarge)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().padding(horizontal = Spacing.l, vertical = Spacing.s).fillMaxSize().verticalScroll(rememberScrollState())) {
            // the comment answered, else the article commented on; an answered text that is empty (a highlight of a note without a comment) draws no line
            (state.replyTo.let { r -> if (r != null) r.previewText.takeIf { it.isNotBlank() } else state.articleTitle })?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, modifier = Modifier.testTag("compose-article-target"))
                Spacer(Modifier.height(Spacing.m))
            }
            Row {
            Avatar(self.picture, size = 40.dp)
            Spacer(Modifier.width(Spacing.m))
            Column(Modifier.weight(1f)) {
            // after an offline send the stored event is re-sent as is, so the text is frozen; no frame, the text looks as it will in the feed
            val textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
            // the keyboard opens with the editor, like X
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            BasicTextField(
                state = field,
                readOnly = state.pendingResend,
                inputTransformation = mentionInput,
                outputTransformation = mentionOutput,
                textStyle = textStyle,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(top = Spacing.s).focusRequester(focus).contentReceiver(receiver).testTag("compose-text"),
                decorator = { inner ->
                    Box {
                        if (field.text.isEmpty()) Text(stringResource(R.string.compose_placeholder), style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                },
            )
            state.error?.let { Text(it.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = Spacing.xs)) }
            if (state.suggestions.isNotEmpty()) {
                // spec 4.2: right under the field, i.e. above the keyboard (imePadding on the column)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp).testTag("mention-list")) {
                    items(state.suggestions, key = { it.pubkey }) { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                vm.controller.pick(field.text.toString(), field.selection.end, p)?.let { e ->
                                    field.edit { replace(0, length, e.text); selection = TextRange(e.cursor) }
                                }
                            }.padding(vertical = Spacing.s).testTag("mention-${p.pubkey.take(8)}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(p.picture, Modifier.size(32.dp))
                            Spacer(Modifier.width(Spacing.m))
                            Column {
                                Text(p.shownName, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                Text(Npub.short(p.pubkey), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            // 2026-10-30, like X's editor: the card the note's first link will get, with an X to put it away while writing;
            // a quote or attached media mean no card, so none shows. The X also marks the sent note (other clients decide themselves).
            rememberDraftLink(field.text.toString(), blocked = vm.quoteId != null || state.attachments.isNotEmpty() || state.sharedTextHeld)
                ?.takeIf { (_, link) -> link.url != dismissedLink }
                ?.let { (draft, link) ->
                    Box(Modifier.testTag("compose-link-preview")) { LinkPreviewCard(draft, link.url, link.preview, onDismiss = { dismissedLink = link.url }) }
                }
            // spec 2026-12-06 «Share as note»: the shared article's card while the text still ends with its link; only for a prefill
            vm.prefillArticle?.let { shared ->
                val text = field.text
                val current = remember(text) { articlePrefillRef(text.toString()) }
                if (current?.coordinate == shared.coordinate) PrefillArticleCard(shared)
            }
            state.poll?.let { poll ->
                Spacer(Modifier.height(Spacing.m))
                PollBlock(
                    poll, enabled = !state.sending && !state.pendingResend,
                    onChoice = vm.controller::setChoice, onAdd = vm.controller::addChoice,
                    onLength = vm.controller::setLength, onMultiple = vm.controller::setMultiple, onRemove = vm.controller::removePoll,
                )
            }
            if (state.attachments.isNotEmpty()) {
                Spacer(Modifier.height(Spacing.m))
                AttachmentTiles(
                    state.attachments, enabled = !state.sending && !state.pendingResend,
                    onRemove = vm.controller::removeAttachment, onRetry = vm.controller::retry, onUpload = vm.controller::uploadWaiting,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = Spacing.s)
                        .toggleable(state.sensitive, enabled = !state.sending && !state.pendingResend, role = Role.Switch, onValueChange = vm.controller::setSensitive)
                        .testTag("compose-sensitive"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.compose_sensitive), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.compose_sensitive_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(Spacing.l))
                    Switch(checked = state.sensitive, onCheckedChange = null, enabled = !state.sending && !state.pendingResend)
                }
            }
            // as in the sent note: the quoted note below the poll and the attached pictures and videos
            vm.quoteId?.let { id ->
                Spacer(Modifier.height(Spacing.m))
                Text(stringResource(R.string.compose_quote_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(Spacing.xs))
                // spec 4.1: shown, not editable; taps on the card do nothing here. Backlog 130: the user chose this note, so no muted word hides it
                val quotes = LocalQuoteLoader.current
                val plainQuotes = remember(quotes) { quotes?.withoutWords() }
                CompositionLocalProvider(LocalQuoteLoader provides plainQuotes) {
                    Box(Modifier.testTag("compose-quote")) { QuoteCard(id, hints = emptyList(), names = emptyMap(), onOpenNote = {}, onOpenProfile = {}) }
                }
            }
            // like X: the tools right under what is written, not at the screen's foot; with the keyboard open they sit on it
            HorizontalDivider(Modifier.padding(top = Spacing.m))
            Row(Modifier.offset(x = (-12).dp).padding(vertical = Spacing.xs).testTag("compose-tools")) {
                IconButton(
                    onClick = {
                        val free = NoteMedia.MAX_ATTACH - state.attachments.size
                        if (free == 1) pickOne.launch(imagesOnly) else pickMany.launch(imagesOnly)
                    },
                    enabled = state.canAttachPictures,
                    modifier = Modifier.testTag("compose-attach"),
                ) {
                    Icon(Icons.Outlined.Image, contentDescription = stringResource(R.string.compose_attach), tint = if (state.canAttachPictures) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                }
                IconButton(
                    onClick = { pickVideo.launch(videoOnly) },
                    enabled = state.canAttachVideo,
                    modifier = Modifier.testTag("compose-attach-video"),
                ) {
                    Icon(Icons.Outlined.VideoLibrary, contentDescription = stringResource(R.string.compose_add_video), tint = if (state.canAttachVideo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                }
                if (state.pollOffered) IconButton(
                    onClick = vm.controller::addPoll,
                    enabled = state.canAddPoll,
                    modifier = Modifier.testTag("compose-poll-tool"),
                ) {
                    // rotated right: the bars grow from the left like the poll card's result bars (owner 2026-11-13)
                    Icon(Icons.Outlined.Poll, contentDescription = stringResource(R.string.compose_poll), modifier = Modifier.rotate(90f), tint = if (state.canAddPoll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                }
                // NIP-40: the note disappears after a chosen time; offered to every kind of note, also with pictures and a poll
                val canExpire = !state.sending && !state.pendingResend
                // final review I4: a set lifetime is spelled out beside the clock (a reopened draft shows it too); none, no label
                val lifetimeLabel = state.lifetime?.let { lifetimeLabel(it) }
                IconButton(
                    onClick = { expireOpen = true },
                    enabled = canExpire,
                    modifier = Modifier.testTag("compose-expire"),
                ) {
                    Icon(
                        Icons.Outlined.Timer,
                        contentDescription = lifetimeLabel?.let { stringResource(R.string.compose_expire_set, it) } ?: stringResource(R.string.compose_expire),
                        tint = if (canExpire) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    )
                }
                if (lifetimeLabel != null) Text(
                    lifetimeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (canExpire) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterVertically).testTag("compose-expire-value"),
                )
            }
            if (expireOpen) ExpireSheet(
                selected = state.lifetime,
                onPick = { vm.controller.setLifetime(it); expireOpen = false },
                onDismiss = { expireOpen = false },
            )
            }
            }
        }
    }
}

/**
 * The card of the article the note shares, read only: the author is writing, not reading. A tap ends on a cover above it
 * that does nothing, a drag still scrolls the composer, a screen reader hears «Article» without an action, and a click that
 * still arrives (a keyboard's Enter) finds no reader, list screen or browser.
 */
@Composable
private fun PrefillArticleCard(ref: AddressRef) {
    val label = stringResource(R.string.address_type_article)
    Spacer(Modifier.height(Spacing.m))
    CompositionLocalProvider(LocalOpenArticle provides null, LocalOpenList provides null, LocalUriHandler provides NoUris) {
        Box(Modifier.clearAndSetSemantics { testTag = "compose-article-card"; contentDescription = label }) {
            AddressCard(ref, names = emptyMap(), onOpenProfile = {})
            Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null) {})
        }
    }
}

private const val ARTICLE_LINK = "nostr:naddr1"

/**
 * The article a composer prefill shares (spec 2026-12-06 «Share as note»): its last non-blank line is exactly one
 * `nostr:naddr1…` of a kind 30023, and no other `nostr:naddr1` is in the text; text above it is allowed (a quoted passage,
 * backlog 137). Else null. Index scans only, no split or regex: the composer asks again on every change of its text.
 */
fun articlePrefillRef(prefill: String?): AddressRef? {
    if (prefill == null) return null
    val at = prefill.indexOf(ARTICLE_LINK)
    if (at < 0 || prefill.indexOf(ARTICLE_LINK, at + 1) >= 0) return null
    var end = prefill.length
    while (end > at && prefill[end - 1].isWhitespace()) end--
    // only blanks before it on its line
    var start = at
    while (start > 0 && prefill[start - 1] != '\n') {
        if (!prefill[start - 1].isWhitespace()) return null
        start--
    }
    // lower-case bech32 up to the end: nothing after it on its line or below it
    for (i in at + ARTICLE_LINK.length until end) {
        val c = prefill[i]
        if (c !in 'a'..'z' && c !in '0'..'9') return null
    }
    val ref = runCatching { NoteAddress.decode(prefill.substring(at, end)) }.getOrNull() ?: return null
    return ref.takeIf { it.kind == Article.KIND }
}
