package com.monostr.app.ui.article

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.ArticleDraftStore
import com.monostr.app.media.ImageTarget
import com.monostr.app.media.MediaUploader
import com.monostr.app.media.UploadedMedia
import com.monostr.app.net.SendGate
import com.monostr.app.session.AccountBusy
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.common.uploadMessage
import com.monostr.app.ui.common.userMessage
import com.monostr.nostr.NOTE_NOT_IN_DATABASE
import com.monostr.nostr.PublishResult
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.Article
import com.monostr.nostr.model.ArticleBase
import com.monostr.nostr.model.ArticleInput
import com.monostr.nostr.model.ArticleTags
import com.monostr.nostr.model.NoteAddress
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.AddressableRepository
import com.monostr.nostr.repo.PublishRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

data class ArticleEditorUi(
    val title: String = "",
    val summary: String = "",
    val hashtags: String = "",
    val cover: String? = null,
    /** Progress 0..1 of the slowest running upload; null when none runs. */
    val uploading: Float? = null,
    val canPublish: Boolean = false,
    val sending: Boolean = false,
    val sizeWarning: Boolean = false,
    val message: UiText? = null,
    val published: PublishedArticle? = null,
    val isEdit: Boolean = false,
    /** True until the draft (or the article to edit) was read: the fields are not editable before. */
    val loading: Boolean = true,
    /** The article to edit was not found: nothing can be written, the screen shows that instead of the fields. */
    val missing: Boolean = false,
)

/** What leaving the editor came to: a draft this session wrote, nothing to keep, or a write that failed. */
enum class LeaveOutcome { SAVED, NOTHING, FAILED }

data class PublishedArticle(val ref: AddressRef, val firstPublish: Boolean)

/**
 * What the preview draws: the editor's values as they are; the screen parses [body] off the main thread. [publishedAt] is
 * the date the reader will show: an edit keeps its `published_at`, a new article is dated now.
 */
data class ArticlePreview(val title: String, val summary: String, val cover: String?, val body: String, val publishedAt: Long)

/**
 * The article editor's logic: the draft, saved by itself [saveDelayMs] after the last change into [pubkey]'s folder, uploads,
 * publish and the resend of an event no relay accepted. Nothing of the draft leaves the device before [publish]; a picture
 * is uploaded when the author picks it.
 */
class ArticleEditorController(
    private val pubkey: String,
    identifier: String?,
    private val editOf: AddressRef?,
    private val drafts: ArticleDraftStore,
    private val publish: PublishRepository,
    private val addressables: AddressableRepository,
    private val uploader: MediaUploader,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val saveDelayMs: Long = 2_000,
    /** Whether anything may leave now; open only in tests. */
    private val sendGate: SendGate = SendGate.OPEN,
    /** Counts the publish and every upload as work an account switch must not cut off. */
    private val busy: AccountBusy = AccountBusy(),
    /** Outlives [scope]: a save pending when the screen goes, and a discard, still land. Null: they run in [scope]. */
    private val writes: CoroutineScope? = null,
) {
    /** The draft's `d`; fixed from the start so a restored screen opens the same draft. */
    val identifier: String = identifier ?: editOf?.identifier ?: ArticleTags.newIdentifier()

    /** Opened on a given draft (from the list, or restored after process death), not a fresh identifier. */
    private val namedDraft = identifier != null

    val body = TextFieldState()

    private val _ui = MutableStateFlow(ArticleEditorUi())
    val ui: StateFlow<ArticleEditorUi> = _ui.asStateFlow()

    /** Everything but the body; the body is read from [body] when a draft is written or sent. */
    private var draft = ArticleDraft(this.identifier, updatedAt = now())
    private var loaded = false
    /** A change since the last write. */
    private var dirty = false
    /** Published or discarded: nothing is written any more. */
    private var closed = false
    /** A file of this draft exists. */
    private var onDisk = false
    /** This editor wrote the file that exists now: only then does leaving say «Saved as draft». */
    private var savedHere = false
    /** The last write failed: the file holds less than the editor. */
    private var writeFailed = false
    /** The failure was reported once; reset by the next good write, so a full disk says so once, not every save. */
    private var failureShown = false
    /**
     * What the file holds, save time left out; null when there is none. Set under [writeLock]. A save of the same draft is
     * skipped, so a change notice without a change (a cursor move) writes nothing, while every real change, also one of the
     * same length, differs from it.
     */
    private var persisted: ArticleDraft? = null
    private var bodyBlank = true
    private var saveJob: Job? = null
    private var nextUpload = 0L
    /** Upload id to progress; the uploader may report progress from its own thread. */
    private val uploads = ConcurrentHashMap<Long, Float>()
    /** One write or removal at a time, so a late save cannot bring back a draft that was just published. */
    private val writeLock = Mutex()

    init {
        scope.launch { load() }
    }

    private suspend fun load() {
        // a failing read must not end the app; a draft that cannot be read opens nothing, so nothing overwrites its file
        val stored = try {
            drafts.load(pubkey, identifier)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return missing()
        }
        val start = when {
            stored != null -> stored
            editOf != null -> try {
                addressables.newest(editOf)?.let(::fromEvent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // the relays or the database failed on the way: the stored version, else nothing
                orNull { storedVersion(editOf) }
            }
            // a draft whose file went with a publish (the screen restored after process death on the share sheet): what was
            // published is edited, from the database only, so nothing written here replaces it as a new article
            namedDraft -> orNull { storedVersion(AddressRef(Article.KIND, pubkey, identifier)) ?: draft }
            else -> draft
        }
        open(start, stored)
    }

    private fun missing() = _ui.update { it.copy(loading = false, missing = true, message = uiText(R.string.article_missing)) }

    private suspend fun <T : Any> orNull(read: suspend () -> T?): T? =
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private fun open(start: ArticleDraft?, stored: ArticleDraft?) {
        if (start == null) {
            missing()
            return
        }
        draft = start
        onDisk = stored != null
        // a start from the article counts as what is kept: nothing is written (or said) before the author changes something
        persisted = (stored ?: start.takeIf { it.isEdit })?.copy(updatedAt = 0)
        body.setTextAndPlaceCursorAtEnd(start.body)
        bodyBlank = start.body.isBlank()
        loaded = true
        _ui.update {
            it.copy(
                title = start.title, summary = start.summary, hashtags = start.hashtags, cover = coverOf(start),
                isEdit = start.isEdit, loading = false,
            ).withCanPublish()
        }
    }

    private suspend fun storedVersion(ref: AddressRef): ArticleDraft? = (addressables.stored(ref) as? AddressResult.Found)?.event?.let(::fromEvent)

    private fun fromEvent(e: AddressableEvent) = ArticleDraft(
        identifier = e.identifier,
        title = e.tag("title").orEmpty(),
        summary = e.tag("summary").orEmpty(),
        hashtags = e.tags.filter { it.size >= 2 && it[0] == "t" }.joinToString(" ") { it[1] },
        body = e.content,
        coverUrl = e.tag("image"),
        updatedAt = now(),
        baseEventId = e.id,
        baseTags = e.tags,
        baseCreatedAt = e.createdAt,
    )

    private fun coverOf(d: ArticleDraft): String? = d.cover?.url ?: d.coverUrl

    private fun ArticleEditorUi.withCanPublish() =
        copy(canPublish = loaded && !closed && title.isNotBlank() && !bodyBlank && uploads.isEmpty())

    private fun change(edit: (ArticleDraft) -> ArticleDraft) {
        if (!loaded || closed) return
        draft = edit(draft)
        _ui.update {
            it.copy(title = draft.title, summary = draft.summary, hashtags = draft.hashtags, cover = coverOf(draft)).withCanPublish()
        }
        scheduleSave()
    }

    // the author's own changes wait while a send runs: the draft that holds them may be removed by its success
    private fun authorChange(edit: (ArticleDraft) -> ArticleDraft) {
        if (!_ui.value.sending) change(edit)
    }

    fun setTitle(s: String) = authorChange { it.copy(title = s) }

    fun setSummary(s: String) = authorChange { it.copy(summary = s) }

    fun setHashtags(s: String) = authorChange { it.copy(hashtags = s) }

    /** Applies a [MarkdownEdits] function to the body around the selection. */
    fun format(edit: (String, Int, Int) -> Edit) {
        if (!loaded || closed || _ui.value.sending) return
        val sel = body.selection
        val result = edit(body.text.toString(), sel.min, sel.max)
        replaceBody(result)
    }

    private fun replaceBody(result: Edit) {
        body.edit {
            replace(0, length, result.text)
            selection = TextRange(result.start, result.end)
        }
        bodyChanged()
    }

    /** The screen reports every change of [body]; only a cheap blank check runs here, the write waits [saveDelayMs]. */
    fun bodyChanged() {
        if (!loaded || closed) return
        val blank = body.text.isBlank()
        if (blank != bodyBlank) {
            bodyBlank = blank
            _ui.update { it.withCanPublish() }
        }
        scheduleSave()
    }

    fun addPicture(source: String) = upload(source) { media ->
        val sel = body.selection
        draft = draft.copy(pictures = draft.pictures + media)
        replaceBody(MarkdownEdits.picture(body.text.toString(), sel.min, media.url))
    }

    fun setCover(source: String) = upload(source) { media -> change { it.copy(cover = media, coverUrl = null, pictures = it.pictures + listOfNotNull(it.cover)) } }

    // a replaced or removed upload stays in the draft's pictures: it is discarded at publish or discard, not while an undo may want it
    fun removeCover() = authorChange { it.copy(cover = null, coverUrl = null, pictures = it.pictures + listOfNotNull(it.cover)) }

    private fun upload(source: String, done: (UploadedMedia) -> Unit) {
        if (!loaded || closed || _ui.value.sending) return
        if (!sendGate.canSend.value) {
            _ui.update { it.copy(message = uiText(R.string.send_blocked_tor)) }
            return
        }
        val id = nextUpload++
        progress(id, 0f)
        scope.launch {
            busy.track {
                try {
                    val media = uploader.upload(source, ImageTarget.NOTE) { p -> progress(id, p) }
                    uploads.remove(id)
                    _ui.update { it.withUploading() }
                    if (closed) uploader.discard(media) else done(media)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    uploads.remove(id)
                    _ui.update { it.copy(message = e.uploadMessage()).withUploading() }
                }
            }
        }
    }

    private fun progress(id: Long, p: Float) {
        uploads[id] = p
        _ui.update { it.withUploading() }
    }

    private fun ArticleEditorUi.withUploading() = copy(uploading = uploads.values.minOrNull()).withCanPublish()

    private fun snapshot(): ArticleDraft = draft.copy(body = body.text.toString(), updatedAt = now())

    private fun scheduleSave() {
        if (!loaded || closed) return
        dirty = true
        saveJob?.cancel()
        saveJob = scope.launch {
            try {
                delay(saveDelayMs)
            } catch (e: CancellationException) {
                // the screen's scope went with a change unwritten: the write still lands, in this account's folder
                if (!scope.isActive && dirty && !closed) writes?.let { w -> takeSnapshot().let { d -> w.launch { persist(d) } } }
                throw e
            }
            val d = takeSnapshot()
            withContext(NonCancellable) { persist(d) }
        }
    }

    private fun takeSnapshot(): ArticleDraft {
        dirty = false
        return snapshot()
    }

    private suspend fun persist(d: ArticleDraft) = writeLock.withLock {
        if (closed) return@withLock
        // once per save, not per key: every field but the save time, so pending and base fields count as a change too
        val held = d.copy(updatedAt = 0)
        if (if (d.isEmpty) persisted == null else held == persisted) {
            // what the file holds (or nothing) is what the editor holds
            writeFailed = false
            return@withLock
        }
        try {
            val perfT = System.nanoTime()
            drafts.save(pubkey, d)
            if (com.monostr.nostr.PerfTrace.enabled) com.monostr.nostr.PerfTrace.mark("article draft written ${(System.nanoTime() - perfT) / 1_000_000}ms ${d.body.length} chars")
            onDisk = !d.isEmpty
            savedHere = onDisk
            persisted = if (d.isEmpty) null else held
            writeFailed = false
            failureShown = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // a full disk must not end the app; the next change, leave or publish writes again
            dirty = true
            writeFailed = true
            if (!failureShown) {
                failureShown = true
                _ui.update { it.copy(message = uiText(R.string.article_draft_save_failed)) }
            }
        }
    }

    /**
     * Saves now. [LeaveOutcome.SAVED] only when this editor wrote the draft file that exists now (the screen says «Saved as
     * draft»); [LeaveOutcome.FAILED] when the write failed: the text is still only here, and the message says so unless
     * [quiet] (the save when the app goes to the background reports a failure once, as the autosave does).
     */
    suspend fun leave(quiet: Boolean = false): LeaveOutcome {
        if (!loaded || closed) return LeaveOutcome.NOTHING
        saveJob?.cancel()
        // always: a key typed in the same frame has not sent its change notice yet; an unchanged draft is skipped by persist,
        // which still waits for a write in flight, so the answer is about the file as it ends up
        val d = takeSnapshot()
        withContext(NonCancellable) { persist(d) }
        return when {
            writeFailed -> {
                if (!quiet) _ui.update { it.copy(message = uiText(R.string.article_draft_save_failed)) }
                LeaveOutcome.FAILED
            }
            savedHere && onDisk -> LeaveOutcome.SAVED
            else -> LeaveOutcome.NOTHING
        }
    }

    /** Removes the draft and its uploads. */
    fun discard() {
        if (closed || _ui.value.sending) return
        val d = snapshot()
        closed = true
        saveJob?.cancel()
        _ui.update { it.withCanPublish() }
        (writes ?: scope).launch {
            writeLock.withLock { drafts.remove(pubkey, identifier) }
            d.uploads.forEach(uploader::discard)
        }
    }

    fun preview(): ArticlePreview {
        val published = draft.baseTags?.firstOrNull { it.size >= 2 && it[0] == "published_at" }?.get(1)?.toLongOrNull()
        return ArticlePreview(draft.title, draft.summary, coverOf(draft), body.text.toString(), published ?: draft.baseCreatedAt ?: now())
    }

    fun messageShown() = _ui.update { it.copy(message = null) }

    fun sizeWarningDismissed() = _ui.update { it.copy(sizeWarning = false) }

    private fun input(d: ArticleDraft) = ArticleInput(
        identifier = d.identifier,
        title = d.title,
        summary = d.summary,
        image = coverOf(d),
        hashtags = ArticleTags.hashtags(d.hashtags),
        body = d.body,
        pictures = (d.pictures + listOfNotNull(d.cover)).map { it.toAttachment() },
    )

    private fun base(d: ArticleDraft): ArticleBase? = d.baseTags?.let { ArticleBase(it, d.baseCreatedAt ?: 0) }

    fun publish(confirmedSize: Boolean = false) {
        if (_ui.value.sending) return
        // the body as it is now, not as last reported
        bodyBlank = body.text.isBlank()
        _ui.update { it.withCanPublish() }
        if (!_ui.value.canPublish) return
        if (!sendGate.canSend.value) {
            _ui.update { it.copy(message = uiText(R.string.send_blocked_tor)) }
            return
        }
        // synchronously, so a second tap sees it
        _ui.update { it.copy(sending = true, sizeWarning = false, message = null) }
        val d = snapshot()
        val hash = d.contentHash()
        val pending = d.pendingEventId?.takeIf { d.pendingHash == hash }
        scope.launch {
            busy.track<Unit> {
                try {
                    val input = input(d)
                    val base = base(d)
                    // a resend carries the event already measured
                    if (pending == null && !confirmedSize && publish.articleBytes(input, base) > ArticleTags.WARN_BYTES) {
                        _ui.update { it.copy(sending = false, sizeWarning = true) }
                        return@track
                    }
                    val result = if (pending != null) resendOrSign(pending, input, base) else publish.article(input, base)
                    refreshRemembered()
                    if (result.sentToAny) published(d, result.eventId, input, base, result.successRelays) else notSent(result.eventId, hash)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // a refused signature or a failed build: nothing was stored, the draft stays as it is
                    _ui.update { it.copy(sending = false, message = e.userMessage()) }
                }
            }
        }
    }

    /** The sent event is stored locally: the reader and the profile's cards show it at once, not the remembered older version. */
    private suspend fun refreshRemembered() {
        try {
            addressables.stored(AddressRef(Article.KIND, pubkey, identifier))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // they show the older version until the next load
        }
    }

    /** The stored event is gone (pruned, replaced, a reset database): nothing can be sent twice, so a new one is signed. */
    private suspend fun resendOrSign(pending: String, input: ArticleInput, base: ArticleBase?): PublishResult =
        try {
            publish.resend(pending)
        } catch (e: Exception) {
            if (e is CancellationException || e.message != NOTE_NOT_IN_DATABASE) throw e
            draft = draft.copy(pendingEventId = null, pendingHash = null)
            scheduleSave() // forgotten on disk too, also when the new signature is refused
            publish.article(input, base)
        }

    private suspend fun published(d: ArticleDraft, eventId: String, input: ArticleInput, base: ArticleBase?, accepted: List<String>) {
        saveJob?.cancel()
        val current = snapshot()
        // text changed while the send ran (an upload landed, the field took keys): it stays, as an edit of what was sent
        val rebased = if (current.contentHash() == d.contentHash()) null else {
            val ref = AddressRef(Article.KIND, pubkey, identifier)
            val sent = (addressables.get(ref, allowForeign = false) as? AddressResult.Found)?.event?.takeIf { it.id == eventId }
            current.copy(
                baseEventId = eventId,
                baseTags = sent?.tags ?: ArticleTags.build(input, base, now()),
                baseCreatedAt = sent?.createdAt ?: now(),
                pendingEventId = null,
                pendingHash = null,
                pictures = current.pictures.filter { names(current, it) },
            )
        }
        if (rebased == null) {
            withContext(NonCancellable) {
                writeLock.withLock {
                    closed = true
                    drafts.remove(pubkey, identifier)
                }
            }
        } else {
            draft = rebased
            dirty = false
            withContext(NonCancellable) { persist(rebased) }
        }
        // what the sent text or the kept draft names stays on the server; every other upload of this draft goes
        val named = { m: UploadedMedia -> names(d, m) || (rebased != null && names(rebased, m)) }
        val all = d.pictures + listOfNotNull(d.cover) + current.pictures + listOfNotNull(current.cover)
        val keep = all.filter(named).map { it.sha256 }.toSet()
        all.filter { it.sha256 !in keep }.distinctBy { it.sha256 }.forEach(uploader::discard)
        // the address «Share as note» puts into the note carries hints (spec 2026-12-06); an edit closes without sharing
        val hints = if (d.isEdit) emptyList() else hintsFor(accepted)
        _ui.update {
            it.copy(
                sending = false, isEdit = it.isEdit || rebased != null,
                published = PublishedArticle(AddressRef(Article.KIND, pubkey, identifier, hints), firstPublish = !d.isEdit),
            ).withCanPublish()
        }
    }

    /** A failed lookup costs only the hints: the article is out, the share works without them. */
    private suspend fun hintsFor(accepted: List<String>): List<String> =
        try {
            publish.articleHints(accepted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }

    private fun names(d: ArticleDraft, m: UploadedMedia) = d.body.contains(m.url) || coverOf(d) == m.url

    private suspend fun notSent(eventId: String, hash: String) {
        // the event is stored locally; the draft remembers it, so a publish without a change sends that same event
        draft = draft.copy(pendingEventId = eventId, pendingHash = hash)
        saveJob?.cancel()
        val d = takeSnapshot()
        withContext(NonCancellable) { persist(d) }
        val message = if (sendGate.canSend.value) uiText(R.string.article_notice_offline) else uiText(R.string.send_blocked_tor)
        _ui.update { it.copy(sending = false, message = message) }
    }
}

/** The editor's last saves and discards, which must outlive the screen and the session; each is bound to its account. */
private object ArticleDraftWrites {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

@HiltViewModel
class ArticleEditorViewModel @Inject constructor(
    session: NostrSession,
    handle: SavedStateHandle,
    drafts: ArticleDraftStore,
    busy: AccountBusy,
) : ViewModel() {
    private val ready = session.requireReady()
    private val editOf: AddressRef? = handle.get<String>("edit")?.let { NoteAddress.decode(it) }
    val controller = ArticleEditorController(
        ready.pubkey, handle["draft"], editOf, drafts, ready.publish, ready.addresses, ready.media, viewModelScope,
        now = { System.currentTimeMillis() / 1000 },
        sendGate = ready.sendGate,
        busy = busy,
        writes = ArticleDraftWrites.scope,
    )
    /** The author row of the preview: the user's own name and picture from the local database. */
    val self: StateFlow<Profile> = ready.profiles.observe(ready.pubkey).stateIn(viewModelScope, SharingStarted.Eagerly, Profile.empty(ready.pubkey))

    init {
        // a new article keeps its `d` across process death, so the restored screen opens the same draft
        if (editOf == null) handle["draft"] = controller.identifier
    }
}
