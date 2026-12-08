package com.monostr.app.ui.bookmarks

import com.monostr.app.ui.feed.actionTarget
import com.monostr.app.ui.common.TabBarActions
import com.monostr.app.ui.common.TorBannerSlot
import com.monostr.app.ui.common.MonostrSnackbarHost
import com.monostr.app.ui.common.LocalCanSend
import com.monostr.app.net.SendGate
import com.monostr.nostr.repo.OwnReactions
import com.monostr.nostr.repo.MemoryOwnReactions
import kotlinx.coroutines.Dispatchers
import com.monostr.app.ui.common.MentionResolver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.data.dm.unreadTotalExcept
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.common.DeletionMessages
import com.monostr.app.ui.common.LoadingScreen
import com.monostr.app.ui.common.MessageSnackbar
import com.monostr.app.ui.common.NoteActions
import com.monostr.app.ui.common.BottomTab
import com.monostr.app.ui.common.MonostrBottomBar
import com.monostr.app.ui.common.HideOnScrollFooter
import com.monostr.app.ui.common.ShowBarsWhenStuck
import com.monostr.app.ui.common.rememberHideOnScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.common.NoteDeletions
import com.monostr.app.ui.common.Message
import com.monostr.app.ui.common.MuteActions
import com.monostr.app.ui.common.asMessage
import com.monostr.app.ui.common.threadKey
import com.monostr.app.ui.common.NoteVisibility
import com.monostr.app.ui.common.noteMenu
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.VisibleNotes
import com.monostr.app.ui.common.muteUndoTag
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.feed.target
import com.monostr.app.ui.feed.withProfiles
import com.monostr.app.ui.theme.Spacing
import com.monostr.app.ui.tips.TipDecorations
import com.monostr.app.ui.tips.TipSheetFactory
import com.monostr.app.ui.tips.TipSheetHost
import com.monostr.app.ui.tips.TippersDialog
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Profile
import com.monostr.nostr.repo.BookmarkEntry
import com.monostr.nostr.repo.BookmarksRepository
import com.monostr.nostr.repo.CountsRepository
import com.monostr.nostr.repo.MuteRepository
import com.monostr.nostr.repo.ProfileRepository
import com.monostr.nostr.repo.PublishRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.LiveStream
import com.monostr.nostr.PerfTrace
import com.monostr.nostr.repo.AddressResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * [article]: an address entry (coordinate in [id]); the card loads the event itself. [search]: the row's haystack for the
 * search field (backlog 106, [BookmarkSearch.haystack]), "" for a row with nothing to match. [hiders]: the accounts whose
 * mute turns the article's card into the muted placeholder (the author, a live stream's host; as [AddressLoader] decides),
 * from the stored event; [hidden]: one of them is muted now, so the search never finds the row.
 */
data class BookmarkUi(val id: String, val note: NoteUi?, val article: AddressRef? = null, val search: String = "", val hiders: Set<String> = emptySet(), val hidden: Boolean = false)
data class BookmarksUiState(val entries: List<BookmarkUi> = emptyList(), val loading: Boolean = true, val message: Message? = null, val pending: Set<String> = emptySet(),
    /** The search field's text (backlog 106); lives only here, nothing stores it. */
    val query: String = "",
    /**
     * The query the list is filtered by: the words of [query], lower-cased and joined by one space, once typing paused
     * ([BookmarksController.FILTER_PAUSE_MS]); "" at once when [query] has no words.
     */
    val applied: String = "",
) {
    /**
     * The rows the list shows: [entries] without a query, else the rows whose [BookmarkUi.search] has every word. A row
     * whose card shows no content (a note not loaded or hidden by a mute or deletion, an article of a muted account)
     * never matches. A body property, so not part of equals; computed once per state object, when first read.
     */
    val shown: List<BookmarkUi> by lazy {
        val words = BookmarkSearch.words(applied)
        if (words.isEmpty()) entries else entries.filter { (it.note != null || (it.article != null && !it.hidden)) && BookmarkSearch.matches(words, it.search) }
    }
}

/**
 * Spec 4.3: the bookmark list. Rows follow the repository state, except that a row being removed
 * stays until the publish outcome (the repository drops the id optimistically), so a removed
 * bookmark vanishes only after the publish succeeded.
 */
class BookmarksController(
    private val bookmarks: BookmarksRepository,
    private val actions: BookmarkActions,
    private val profiles: ProfileRepository,
    private val publish: PublishRepository,
    private val decorations: TipDecorations,
    private val counts: CountsRepository,
    private val scope: CoroutineScope,
    private val mentions: MentionResolver = MentionResolver(profiles, scope),
    private val deletions: NoteDeletions = NoteDeletions(),
    private val visibility: NoteVisibility = NoteVisibility(deletions, MutableStateFlow(emptySet())),
    private val afterDelete: suspend (Note) -> UiText? = { null },
    /** The session's own likes and reposts, shared by every screen; a fresh one in tests. */
    private val own: OwnReactions = MemoryOwnReactions(),
    /** Null (tests that do not mute): [mute] and [unmute] do nothing. */
    mute: MuteRepository? = null,
    /** The scope mute writes run on, so they survive the screen that started them (session: the engine's background scope); null (tests) = [scope]. */
    muteScope: CoroutineScope? = null,
    /** Whether anything may leave now; open only in tests. */
    private val sendGate: SendGate = SendGate.OPEN,
    /** An article's stored event, database only (backlog 106: its title and summary are searched); Missing in tests that do not care. */
    private val articleText: suspend (AddressRef) -> AddressResult = { AddressResult.Missing },
) {
    val names: StateFlow<Map<String, String>> get() = mentions.names
    private val _state = MutableStateFlow(BookmarksUiState())
    /** For the `bookmarks rows` mark: the controller is made and started together, as the screen opens. */
    private val createdAt = System.nanoTime()
    private var rowsMarked = false
    val state: StateFlow<BookmarksUiState> = _state.asStateFlow()
    private val noteActions = NoteActions(publish, scope, counts, deletions, afterDelete, own, sendGate = sendGate)
    private val muteActions = mute?.let { MuteActions(it, scope, profiles, background = muteScope, sendGate = sendGate) }
    /** Ids whose removal is in flight: their rows stay until the outcome. */
    private val pendingRemoval = MutableStateFlow<Set<String>>(emptySet())

    fun start() {
        scope.launch {
            profiles.updates.collect { byKey ->
                if (byKey.keys.any { it in articlePubkeys }) articleAuthors = articleAuthors + byKey.filterKeys { it in articlePubkeys }
                fresh = fresh.map { r -> withProfiles(r, byKey) }
                _state.update { s -> s.copy(entries = s.entries.map { e -> withProfiles(e, byKey) }) }
            }
        }
        mentions.follow(_state.map { s -> s.entries.mapNotNull { it.note?.note } })
        // spec 4.2, 9.3: a deleted own note or a muted account's note shows like any note that cannot be found; the list itself is not touched
        scope.launch { visibility.changes.collect { _state.update { s -> s.copy(entries = s.entries.map(::filtered)) } } }
        decorations.start()
        actions.ensureLoaded(interactive = true)
        scope.launch { decorations.changes.collect { _state.update { s -> s.copy(entries = s.entries.map { e -> e.copy(note = e.note?.let(decorations::decorate)) }) } } }
        scope.launch { noteActions.changes.collect { _state.update { s -> s.copy(entries = s.entries.map { e -> e.copy(note = e.note?.let(noteActions::flags)) }) } } }
        // a request started on another screen greys the entry here too, and frees it again when it failed
        scope.launch { deletions.pending.collect { _state.update { s -> s.copy(entries = s.entries.map { e -> e.copy(note = e.note?.let(noteActions::flags)) }) } } }
        scope.launch { counts.counts.collect { _state.update { s -> s.copy(entries = s.entries.map { e -> e.copy(note = e.note?.let(::withCounts)) }) } } }
        // Rows are rebuilt only when the id list changes (a new list replaces a relay lookup still running for the old one); a pending
        // removal just re-applies the kept rows, re-flagged so the icon shows the pending state.
        scope.launch { bookmarks.state.map { s -> s.ordered.map { it.second } }.distinctUntilChanged().collectLatest { ids -> rebuild(ids) } }
        scope.launch {
            pendingRemoval.collect { pending -> _state.update { it.copy(pending = pending, entries = keepPending(it.entries, fresh.map(::current), pending, listed())) } }
        }
    }

    /** Every listed id and coordinate, in list order. */
    private fun listed(): List<String> = bookmarks.state.value.ordered.map { it.second }

    /** The rows for the repository's current id list, as last resolved, with profiles only: [current] adds flags, tips, counts and visibility when they are written. */
    private var fresh: List<BookmarkUi> = emptyList()

    /** [row] with the current flags, tips, counts and visibility; applied inside `_state.update`, so a change during a slow lookup is not undone. */
    private fun current(row: BookmarkUi): BookmarkUi =
        filtered(row.copy(note = row.note?.let { withCounts(noteActions.flags(actions.flags(decorations.decorate(it)))) }))

    /** Resolves the rows for [ids]: the stored notes at once, then the missing ones the relays have (spec perf 3.8). */
    private suspend fun rebuild(ids: List<String>) {
        try {
            val stored = bookmarks.localEntries()
            val texts = show(ids, stored)
            if (stored.any { it.note == null }) show(ids, bookmarks.entries(), texts)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, message = uiText(R.string.bookmarks_error_load).asMessage()) }
        }
    }

    /**
     * Shows the rows of [entries]. Article texts in [known] (an earlier show of the same rebuild) that were found are not
     * read again; the others are read from the database, all at once. Returns the article texts this show used.
     */
    private suspend fun show(ids: List<String>, entries: List<BookmarkEntry>, known: Map<AddressRef, AddressResult> = emptyMap()): Map<AddressRef, AddressResult> {
        val byKey = profiles.getAll(entries.flatMap { e -> listOfNotNull(e.note?.author, e.note?.repostOf?.author) })
        val refs = entries.mapNotNull { it.article }.distinct()
        articlePubkeys = refs.mapTo(HashSet()) { it.pubkey }
        if (refs.isNotEmpty()) articleAuthors = profiles.local(articlePubkeys).associateBy { it.pubkey }
        val toRead = refs.filter { known[it] !is AddressResult.Found }
        val read = coroutineScope { toRead.map { ref -> async { readArticle(ref) } }.awaitAll() }
        val texts = known.filterKeys { it in refs } + toRead.zip(read)
        articleEvents = texts.mapNotNull { (ref, r) -> (r as? AddressResult.Found)?.let { ref.coordinate to it.event } }.toMap()
        fresh = entries.map { e ->
            val article = e.article
            if (article != null) articleRow(e.id, article, texts.getValue(article))
            else e.note?.let { n -> NoteUi(n, byKey.getValue(n.author), n.repostOf?.let { byKey.getValue(it.author) } ?: byKey.getValue(n.author)) }
                .let { ui -> BookmarkUi(e.id, ui, search = ui?.let(::noteSearch).orEmpty()) }
        }
        _state.update { it.copy(entries = keepPending(it.entries, fresh.map(::current), pendingRemoval.value, ids), loading = false) }
        if (PerfTrace.enabled && !rowsMarked && fresh.isNotEmpty()) {
            rowsMarked = true
            PerfTrace.mark("bookmarks rows: ${fresh.size} rows, ${fresh.count { it.article != null }} articles, ${(System.nanoTime() - createdAt) / 1_000_000} ms")
        }
        decorations.track(entries.mapNotNull { it.note })
        return texts
    }

    /** The stored events of the article rows, by coordinate, as the last show or refresh read them: a name that lands later rebuilds their haystack. */
    private var articleEvents: Map<String, AddressableEvent> = emptyMap()

    /** The authors of the last show's article rows: a profile that lands for one of them updates [articleAuthors]. */
    private var articlePubkeys: Set<String> = emptySet()

    /** The article authors of the last rebuild that had articles, from the database; the article refresh of [onQueryChange] reuses them. */
    private var articleAuthors: Map<String, Profile> = emptyMap()

    /** The refresh of [onQueryChange] while it runs: a second empty-to-text change starts none. */
    private var refreshing: Job? = null

    /**
     * Backlog 106: the list shows the rows matching [query]. Asks no repository, except that the first change from an
     * empty to a non-empty query reads, from the database only, the article rows that had no text at the last rebuild.
     */
    companion object {
        /** Backlog 106: the list filters once typing paused this long, so the rows of «m», «mo» … never come on screen and load nothing. */
        const val FILTER_PAUSE_MS = 250L
    }

    /** The filter waiting for typing to pause; a new key press cancels it, and so does the end of [scope]. */
    private var pendingFilter: Job? = null

    /** The words the list is filtered by or about to be (applied, or pending in [pendingFilter]), joined by one space. */
    private var wanted = ""

    /**
     * The field shows [query] at once; the list filters by its words [FILTER_PAUSE_MS] after the last change of them, or at
     * once when there are none. A change that leaves the words as they are (a space anywhere) starts nothing. The article
     * refresh starts at the first key press, so its texts are there when the pause ends.
     */
    fun onQueryChange(query: String) {
        var before = ""
        _state.update { before = it.query; it.copy(query = query) }
        val words = BookmarkSearch.words(query)
        if (BookmarkSearch.words(before).isEmpty() && words.isNotEmpty()) refreshArticles()
        val target = words.joinToString(" ")
        if (target == wanted) return
        wanted = target
        pendingFilter?.cancel()
        pendingFilter = null
        if (target.isEmpty()) applyQuery("")
        else pendingFilter = scope.launch { delay(FILTER_PAUSE_MS); applyQuery(target) }
    }

    /** Filters the list by [query] (words joined by one space); with [PerfTrace] one mark per applied query, timing the filter pass itself (no query text). */
    private fun applyQuery(query: String) {
        if (_state.value.applied == query) return
        val start = if (PerfTrace.enabled) System.nanoTime() else 0L
        _state.update { it.copy(applied = query) }
        if (PerfTrace.enabled) {
            val s = _state.value
            val shown = s.shown.size
            PerfTrace.mark("bookmarks filter: ${s.entries.size} rows, $shown shown, ${(System.nanoTime() - start) / 1_000_000} ms")
        }
    }

    /** Reads the article rows without text once more; an answer only fills a row that still exists and still has none, matched by id. */
    private fun refreshArticles() {
        if (refreshing?.isActive == true) return
        val rows = _state.value.entries.filter { it.article != null && it.search.isEmpty() }
        if (rows.isEmpty()) return
        refreshing = scope.launch {
            val read = coroutineScope { rows.map { r -> async { readArticle(r.article!!) } }.awaitAll() }
            val found = rows.zip(read).mapNotNull { (r, result) -> (result as? AddressResult.Found)?.let { r to it.event } }
            if (found.isEmpty()) return@launch
            articleEvents = articleEvents + found.associate { (r, e) -> r.id to e }
            val byId = found.associate { (r, e) -> r.id to articleRow(r.id, r.article!!, AddressResult.Found(e)) }
            fun fill(r: BookmarkUi) = byId[r.id]?.takeIf { r.article != null && r.search.isEmpty() }?.let { r.copy(search = it.search, hiders = it.hiders) } ?: r
            fresh = fresh.map(::fill)
            _state.update { s -> s.copy(entries = s.entries.map { filtered(fill(it)) }) }
        }
    }

    /**
     * A note row's haystack: the text the card shows and the names of both authors (reposter and reposted). For a highlight
     * of a note only its comment ([Note.previewText]): the card draws the passage only after its source check, and the
     * passage may be a muted account's words.
     */
    private fun noteSearch(ui: NoteUi): String = BookmarkSearch.haystack(
        ui.target.previewText,
        ui.author.shownName, ui.author.name, ui.author.nip05,
        *(if (ui.note.repostOf != null) arrayOf(ui.repostedAuthor.shownName, ui.repostedAuthor.name, ui.repostedAuthor.nip05) else emptyArray()),
    )

    /** [articleText] for [ref]; a failed read (a database error) counts as not stored, so the list and typing go on. */
    private suspend fun readArticle(ref: AddressRef): AddressResult = try {
        articleText(ref)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AddressResult.Missing
    }

    /** An article row; without a stored event it has no haystack and nothing that hides it. */
    private fun articleRow(id: String, ref: AddressRef, result: AddressResult): BookmarkUi {
        val event = (result as? AddressResult.Found)?.event ?: return BookmarkUi(id, null, ref)
        return BookmarkUi(id, null, ref, articleSearch(event, articleAuthors[ref.pubkey]), setOfNotNull(event.pubkey, LiveStream.parse(event)?.host))
    }

    /** An article row's haystack: its `title` and `summary` and its author's names. */
    private fun articleSearch(event: AddressableEvent, author: Profile?): String =
        BookmarkSearch.haystack(event.tag("title"), event.tag("summary"), author?.shownName, author?.name, author?.nip05)

    /** [row] with the landed profiles; the haystack follows only when a name changed (an article's from its stored event). */
    private fun withProfiles(row: BookmarkUi, byKey: Map<String, Profile>): BookmarkUi {
        val ref = row.article
        if (ref != null) {
            val author = byKey[ref.pubkey] ?: return row
            val event = articleEvents[row.id] ?: return row
            return row.copy(search = articleSearch(event, author))
        }
        val note = row.note ?: return row
        val updated = note.withProfiles(byKey)
        return if (updated === note) row else row.copy(note = updated, search = noteSearch(updated))
    }

    fun remove(note: Note) {
        pendingRemoval.update { it + note.id }
        actions.toggle(note) { m ->
            if (m != null) _state.update { it.copy(message = m.asMessage()) }
            // Success or not, the list now follows the repository again: the id is gone after a
            // successful publish and back (reverted) after a failed one.
            pendingRemoval.update { it - note.id }
        }
    }

    /** Takes the article (or other address) [coordinate] out of the list; the row stays until the outcome, like a note's. */
    fun removeArticle(coordinate: String) {
        pendingRemoval.update { it + coordinate }
        actions.toggleArticle(coordinate) { m ->
            if (m != null) _state.update { it.copy(message = m.asMessage()) }
            pendingRemoval.update { it - coordinate }
        }
    }
    fun like(note: Note) = noteActions.like(note, ::onActionResult)
    fun react(note: Note, emoji: String) = noteActions.react(note, emoji, ::onActionResult)
    fun delete(note: Note) = noteActions.delete(note)
    fun repost(note: Note) = noteActions.repost(note, ::onActionResult)
    fun clearMessage() = _state.update { it.copy(message = null) }

    /**
     * Spec 9.4: mutes the note's author at once; the publish runs behind it, a failure brings the account back
     * with the usual message. The filtered rows no longer hold the notes, so a failure resolves them again.
     */
    fun mute(note: Note) {
        muteActions?.mute(note.author) { m, ok ->
            _state.update { it.copy(message = Message(m, undoMute = note.author.takeIf { ok })) }
            if (!ok) scope.launch { rebuild(listed()) }
        }
    }

    /** The snackbar's "Undo" (spec 9.4): the rows are resolved again, so the account's notes come back. */
    fun unmute(pubkey: String) {
        muteActions?.unmute(pubkey) { m -> if (m == null) scope.launch { rebuild(listed()) } else _state.update { it.copy(message = m.asMessage()) } }
    }

    /** Backlog 81: mutes the note's conversation; the list hides it at once, "Undo" brings it back. */
    fun muteThread(note: Note) {
        val key = note.threadKey()
        muteActions?.muteThread(key) { m, ok ->
            _state.update { it.copy(message = Message(m, undo = { unmuteThread(key) }.takeIf { ok })) }
            if (!ok) scope.launch { rebuild(listed()) }
        }
    }

    fun unmuteThread(note: Note) = unmuteThread(note.threadKey())

    private fun unmuteThread(key: String) {
        muteActions?.unmuteThread(key) { m -> if (m != null) _state.update { it.copy(message = m.asMessage()) } else scope.launch { rebuild(listed()) } }
    }

    /**
     * [row] without its note when [visibility] hides that note; the bookmark itself stays. An article row is [BookmarkUi.hidden]
     * while one of its [BookmarkUi.hiders] is muted (its card shows the muted placeholder), and found again after the unmute.
     */
    private fun filtered(row: BookmarkUi): BookmarkUi {
        if (row.note != null) return if (visibility.visibleAnyPow(listOf(row.note)).isEmpty()) row.copy(note = null) else row
        if (row.article == null) return row
        val muted = visibility.muted.value
        val hidden = row.hiders.any { it in muted }
        return if (hidden == row.hidden) row else row.copy(hidden = hidden)
    }

    /** Visible bookmark ids from the list; counts are requested for their notes' targets (spec 4.2). */
    fun visible(noteIds: List<String>) {
        // backlog 106: the rows a query brings on screen ask the relays nothing (their ids together would tell the query);
        // they keep the counts and own reactions already known, and the list reports them again once the query is cleared
        if (BookmarkSearch.words(_state.value.applied).isNotEmpty()) return
        val wanted = noteIds.toSet()
        val targets = _state.value.entries.filter { it.id in wanted }.mapNotNull { it.note?.actionTarget?.id }
        if (targets.isNotEmpty()) { counts.request(targets); noteActions.check(targets) }
    }

    /** [ui] with its current count, so a list rebuild never drops a count the collector already had (spec 4.2). */
    private fun withCounts(ui: NoteUi): NoteUi = counts.counts.value[ui.target.id].let { c -> if (c == ui.counts) ui else ui.copy(counts = c) }

    /** [fresh] plus the rows of [shown] whose removal is still pending, at their previous position. */
    private fun keepPending(shown: List<BookmarkUi>, fresh: List<BookmarkUi>, pending: Set<String>, ids: List<String>): List<BookmarkUi> {
        if (pending.isEmpty()) return fresh
        val out = fresh.toMutableList()
        shown.forEachIndexed { index, row ->
            // the kept row is re-flagged: the repository already dropped the id, so its icon shows "not bookmarked"
            if (row.id in pending && row.id !in ids) out.add(index.coerceAtMost(out.size), row.copy(note = row.note?.let(actions::flags)))
        }
        return out
    }

    private fun onActionResult(message: UiText) {
        _state.update { s -> s.copy(entries = s.entries.map { e -> e.copy(note = e.note?.let(noteActions::flags)) }, message = message.asMessage()) }
    }
}

@HiltViewModel
class BookmarksViewModel @Inject constructor(session: NostrSession, factory: TipSheetFactory) : ViewModel() {
    private val ready = session.requireReady()
    val decorations = factory.decorations(viewModelScope)
    val controller = BookmarksController(ready.bookmarks, BookmarkActions(ready.bookmarks, viewModelScope, background = ready.engine.backgroundScope, sendGate = ready.sendGate), ready.profiles, ready.publish, decorations, ready.counts, viewModelScope, mentions = MentionResolver(ready.profiles, viewModelScope, Dispatchers.Default), deletions = ready.deletions, visibility = ready.visibility, afterDelete = ready.afterNoteDelete, own = ready.ownReactions, mute = ready.mute, muteScope = ready.engine.backgroundScope, sendGate = ready.sendGate, articleText = ready.addresses::stored)
    val deletions = ready.deletions
    val menu = ready.noteMenu(delete = controller::delete, mute = controller::mute, muteThread = controller::muteThread, unmuteThread = controller::unmuteThread)
    val tipSheet = factory.tipSheet(viewModelScope)
    val dmUnread: StateFlow<Int> = ready.dmStore.unreadTotalExcept(ready.muted).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    init { controller.start() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(
    onFeed: () -> Unit,
    onSearch: () -> Unit,
    onMessages: () -> Unit,
    onNotifications: () -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onReply: (String) -> Unit,
    onHashtag: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit = { _, _ -> },
    onOpenVideo: (String) -> Unit = {},
    onQuote: (String) -> Unit = {},
    vm: BookmarksViewModel = hiltViewModel(),
) {
    val state by vm.controller.state.collectAsStateWithLifecycle()
    val names by vm.controller.names.collectAsStateWithLifecycle()
    val dmUnread by vm.dmUnread.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var tippersFor by remember { mutableStateOf<Note?>(null) }
    MessageSnackbar(state.message, snackbar, onUnmute = vm.controller::unmute, onShown = vm.controller::clearMessage)
    DeletionMessages(vm.deletions, snackbar)
    val hide = rememberHideOnScroll()
    val listState = rememberLazyListState()
    // a query without a match takes the list off screen: the bars come back, else the tabs could stay out of reach
    ShowBarsWhenStuck(hide, listState, hasList = !state.loading && state.entries.isNotEmpty() && state.shown.isNotEmpty())
    val keyboard = LocalSoftwareKeyboardController.current
    // a newly applied query (after the typing pause) starts at the top; the first composition and a return from a thread keep the position
    var lastQuery by remember { mutableStateOf(state.applied) }
    LaunchedEffect(state.applied) {
        if (state.applied != lastQuery) { lastQuery = state.applied; listState.scrollToItem(0) }
    }
    // the search bar replaces the title bar; a query that outlived the saved state still shows its bar
    var searching by rememberSaveable { mutableStateOf(false) }
    var focusOnOpen by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val searchOpen = (searching || state.query.isNotEmpty()) && !state.loading && state.entries.isNotEmpty()
    val closeSearch: () -> Unit = { vm.controller.onQueryChange(""); searching = false; focusOnOpen = false; keyboard?.hide() }
    BackHandler(enabled = searchOpen, onBack = closeSearch)
    // a stale flag must not raise the keyboard when the bar opens some other way later
    LaunchedEffect(searchOpen) { if (!searchOpen) focusOnOpen = false }
    // the last bookmark gone while the bar is open: nothing left to search
    LaunchedEffect(state.entries.isEmpty(), state.loading) { if (!state.loading && state.entries.isEmpty() && (searching || state.query.isNotEmpty())) closeSearch() }
    Scaffold(
        modifier = Modifier.nestedScroll(hide.connection),
        topBar = {
            Column {
                if (searchOpen) {
                    TopAppBar(
                        navigationIcon = { IconButton(onClick = closeSearch, modifier = Modifier.testTag("bookmarks-search-close")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) } },
                        title = {
                            // the bar opened by a tap takes the focus; a screen composed again with the bar open (back from a thread) does not
                            LaunchedEffect(Unit) { if (focusOnOpen) { focusOnOpen = false; focus.requestFocus() } }
                            TextField(
                                value = state.query, onValueChange = vm.controller::onQueryChange, singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge,
                                placeholder = { Text(stringResource(R.string.bookmarks_search_hint), style = MaterialTheme.typography.bodyLarge) },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                                ),
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("bookmarks-search"),
                            )
                        },
                        actions = { if (state.query.isNotEmpty()) IconButton(onClick = { vm.controller.onQueryChange(""); searching = true; focus.requestFocus() }, modifier = Modifier.testTag("bookmarks-search-clear")) { Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.search_clear)) } },
                    )
                } else {
                    TopAppBar(title = { Text(stringResource(R.string.bookmarks_title)) }, actions = {
                        if (!state.loading && state.entries.isNotEmpty()) IconButton(onClick = { searching = true; focusOnOpen = true }, modifier = Modifier.testTag("bookmarks-search-open")) { Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.bookmarks_search_hint)) }
                        TabBarActions()
                    })
                }
                TorBannerSlot()
            }
        },
        // spec 11.1: a tab like search and notifications, not a sub-screen with a back arrow
        bottomBar = { HideOnScrollFooter(hide) { MonostrBottomBar(BottomTab.BOOKMARKS, unread = 0, dmUnread = dmUnread, onFeed = onFeed, onSearch = onSearch, onBookmarks = hide::show, onMessages = onMessages, onNotifications = onNotifications, windowInsets = WindowInsets(0)) } },
        snackbarHost = { MonostrSnackbarHost(snackbar, Modifier.muteUndoTag(state.message)) },
    ) { padding ->
        when {
            state.loading -> LoadingScreen()
            state.entries.isEmpty() -> Box(Modifier.padding(padding).fillMaxSize().padding(Spacing.xxl), contentAlignment = Alignment.Center) { Text(stringResource(R.string.bookmarks_empty), textAlign = TextAlign.Center) }
            else -> {
                if (state.shown.isEmpty()) {
                    // the keyboard is often up here: the line stays above it (imePadding, as in Muted words)
                    Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().padding(Spacing.xxl), contentAlignment = Alignment.Center) { Text(stringResource(R.string.bookmarks_no_match), textAlign = TextAlign.Center, modifier = Modifier.testTag("bookmarks-no-match")) }
                } else {
                    LazyColumn(state = listState, modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().testTag("bookmarks-list")) {
                        items(state.shown, key = { it.id }) { e ->
                            val n = e.note
                            if (e.article != null) {
                                Row(Modifier.fillMaxWidth().padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s), verticalAlignment = Alignment.Top) {
                                    AddressCard(ref = e.article, names = names, onOpenProfile = onOpenProfile, modifier = Modifier.weight(1f))
                                    // the row stays until the outcome; its icon shows "not bookmarked" while the removal is in flight
                                    val pending = e.id in state.pending
                                    IconButton(onClick = { vm.controller.removeArticle(e.id) }, enabled = !pending && LocalCanSend.current, modifier = Modifier.testTag("bookmark-remove-${e.id.take(8)}")) { Icon(if (pending) Icons.Outlined.BookmarkBorder else Icons.Filled.Bookmark, contentDescription = stringResource(R.string.note_bookmark)) }
                                }
                            } else if (n == null) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.bookmarks_missing, Profile.shortPubkey(e.id)), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { vm.controller.remove(Note(e.id, "", "", 0, 1, null, null, null, emptyList())) }, enabled = LocalCanSend.current, modifier = Modifier.testTag("bookmark-remove-${e.id.take(8)}")) { Icon(Icons.Filled.Bookmark, contentDescription = stringResource(R.string.note_bookmark)) }
                                }
                            } else {
                                NoteCard(
                                    note = n, onOpen = { onOpenThread(n.target.id) }, onOpenProfile = onOpenProfile, onReply = { onReply(n.target.id) },
                                    onLike = { vm.controller.like(n.target) }, onReact = { e -> vm.controller.react(n.target, e) }, onRepost = { vm.controller.repost(n.target) }, onQuote = { onQuote(n.target.id) }, onTip = { vm.tipSheet.open(n.target) },
                                    onShowTippers = { tippersFor = n.target }, onBookmark = { vm.controller.remove(n.target) }, onHashtag = onHashtag, onOpenNote = onOpenThread,
                                    onOpenMedia = onOpenMedia, onOpenVideo = onOpenVideo, names = names,
                                    menu = vm.menu,
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
                // restarted when a search starts or ends, so the rows on screen after the query is cleared are reported
                // again even if they are the same: visible() asks nothing for them while a query is set
                key(BookmarkSearch.words(state.applied).isNotEmpty()) { VisibleNotes(listState, vm.controller::visible) }
            }
        }
    }
    TipSheetHost(vm.tipSheet)
    tippersFor?.let { TippersDialog(it, load = vm.decorations::tippers, onDismiss = { tippersFor = null }) }
}
