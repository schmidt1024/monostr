package com.monostr.app.ui.thread

import com.monostr.app.ui.feed.actionTarget
import com.monostr.nostr.model.PostKinds
import com.monostr.app.net.SendGate
import com.monostr.app.ui.common.MonostrSnackbarHost
import com.monostr.app.ui.common.mapKeep
import com.monostr.app.ui.common.mapValuesKeep

import com.monostr.nostr.repo.OwnReactions
import com.monostr.nostr.repo.MemoryOwnReactions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import com.monostr.app.ui.common.MentionResolver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.ChainCardRow
import com.monostr.app.ui.common.DeletionMessages
import com.monostr.app.ui.common.LoadingScreen
import com.monostr.app.ui.common.MessageSnackbar
import com.monostr.app.ui.common.NoteActions
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.common.ShowRepliesRow
import com.monostr.app.ui.common.MutedRow
import com.monostr.app.ui.common.WordHiddenRow
import com.monostr.app.ui.common.WordHit
import com.monostr.app.ui.common.PendingRow
import com.monostr.app.ui.common.UnavailableRow
import com.monostr.app.ui.common.NoteDeletions
import com.monostr.app.ui.common.Message
import com.monostr.app.ui.common.MuteActions
import com.monostr.app.ui.common.asMessage
import com.monostr.app.ui.common.threadKey
import com.monostr.app.ui.common.NoteVisibility
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.noteMenu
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
import com.monostr.nostr.PerfTrace
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Strands
import com.monostr.nostr.repo.Slot
import com.monostr.nostr.repo.CountsRepository
import com.monostr.nostr.repo.MuteRepository
import com.monostr.nostr.repo.ProfileRepository
import com.monostr.nostr.repo.PublishRepository
import com.monostr.nostr.repo.ThreadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ThreadUiState(val items: List<NoteUi> = emptyList(), val focusedId: String? = null, val loading: Boolean = true, val notFound: Boolean = false, val message: Message? = null,
    /** The focused note was deleted (spec 4.2): the screen closes. */
    val closed: Boolean = false,
    /** The page's layout, top to bottom (spec 2026-10-16 §4.2); each row's note is looked up in [items]. */
    val rows: List<ThreadRow> = emptyList(),
    /** Notes of [rows] only a mute hides: an ancestor or a kept strand head shows as "Note from a muted account", one tap shows it. */
    val muted: Map<String, NoteUi> = emptyMap(),
    /** Spec 2026-10-29 article reader: ancestor rows (by row id) that are the article a comment sits under; they show as a card. */
    val articles: Map<String, AddressRef> = emptyMap(),
    /** Backlog 130: notes of [rows] a muted word hides, with the word; they keep a placeholder row, «Show» shows them. */
    val wordHidden: Map<String, WordHit> = emptyMap(),
)

/** One row of the thread page (spec 2026-10-16 §4.2), top to bottom. [id] keys the LazyColumn. */
sealed interface ThreadRow {
    val id: String

    /** A note above the focused one; its NoteUi comes from items, else it shows as unavailable ([pending]: still looked for, spec 2026-10-23 §5.2). */
    data class Ancestor(override val id: String, val lineAbove: Boolean, val pending: Boolean = false) : ThreadRow
    data class Focused(override val id: String, val lineAbove: Boolean) : ThreadRow

    /**
     * A direct reply; hidden, it stays as an unavailable row only while its child is shown (so the strand keeps its head), else it leaves with its More row.
     * [orphan]: its parent is not the focused note (focused = root, parent unknown), so it keeps "Replying to @name" (spec 2026-10-16 §4.1).
     */
    data class Reply(override val id: String, val lineBelow: Boolean, val keepWhenHidden: Boolean, val orphan: Boolean) : ThreadRow

    /** The one reply shown under a strand's head; always joined to it by a line. */
    data class Child(override val id: String) : ThreadRow

    /** "Show replies": opens [open], the strand's head; id = "more-$open". */
    data class More(override val id: String, val open: String) : ThreadRow

    /** Backlog 130: neighbouring notes a muted word hides, as one placeholder row; id = "words-" + the first of [ids]. */
    data class WordHidden(override val id: String, val ids: List<String>) : ThreadRow
}

/**
 * The rows the screen shows, given the ids of the notes in items (spec 2026-10-16 §4.2): a hidden ancestor stays as
 * unavailable; a hidden child leaves; a hidden reply stays as unavailable only when it has a shown child, else it
 * leaves together with its child row and its "Show replies".
 * Backlog 130: a reply or child in [wordHidden] and not in [shown] keeps its place as a placeholder instead; its
 * "Show replies" stays while the strand's child still leaves a row (shown or a placeholder itself), as below a muted
 * head; such placeholders that end up next to each other become one [ThreadRow.WordHidden].
 * Ancestors are never grouped. Shared by the thread screen and the replies under an article.
 */
internal fun visibleRows(rows: List<ThreadRow>, shown: Set<String>, wordHidden: Set<String> = emptySet()): List<ThreadRow> {
    fun replaced(row: ThreadRow) = (row is ThreadRow.Reply || row is ThreadRow.Child) && row.id in wordHidden && row.id !in shown
    val dropped = HashSet<String>()
    val replacedIds = HashSet<String>()
    // replaced heads whose strand goes on below them: their "Show replies" stays
    val strandsLeft = HashSet<String>()
    rows.forEachIndexed { i, row ->
        if (replaced(row)) {
            replacedIds += row.id
            val child = rows.getOrNull(i + 1) as? ThreadRow.Child
            if (row is ThreadRow.Reply && child != null && (child.id in shown || replaced(child))) strandsLeft += row.id
            return@forEachIndexed
        }
        when (row) {
            is ThreadRow.Child -> if (row.id !in shown) dropped += row.id
            is ThreadRow.Reply -> if (row.id !in shown) {
                val child = rows.getOrNull(i + 1) as? ThreadRow.Child
                // a child behind a word placeholder still leaves a trace, so the strand keeps its head too
                if (!row.keepWhenHidden || child == null || (child.id !in shown && !replaced(child))) dropped += row.id
            }
            else -> Unit
        }
    }
    val out = ArrayList<ThreadRow>(rows.size)
    var group: MutableList<String>? = null
    fun flush() { group?.let { out += ThreadRow.WordHidden("words-${it.first()}", it) }; group = null }
    for (row in rows) {
        if (row.id in dropped || (row is ThreadRow.More && (row.open in dropped || (row.open in replacedIds && row.open !in strandsLeft)))) continue
        if (row.id in replacedIds) {
            (group ?: ArrayList<String>().also { group = it }).add(row.id)
        } else {
            flush()
            out += row
        }
    }
    flush()
    return out
}

class ThreadController(
    private val noteId: String,
    private val threads: ThreadRepository,
    private val profiles: ProfileRepository,
    private val publish: PublishRepository,
    private val decorations: TipDecorations,
    private val bookmarks: BookmarkActions,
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
) {
    val names: StateFlow<Map<String, String>> get() = mentions.names
    /** The thread's first shown content is marked once (spec perf 3.9). */
    private var contentMarked = false
    private var focusedAsked = false
    /** Spec perf2 §7.1: each wave 2 thread mark once per screen. */
    private val marked = HashSet<String>()
    private fun markOnce(name: String) { if (marked.add(name)) PerfTrace.mark(name) }
    private fun markFocusedCounts() {
        val s = _state.value
        if (s.items.any { it.note.id == s.focusedId && it.counts != null }) markOnce("thread focused counts")
    }
    private val _state = MutableStateFlow(ThreadUiState())
    val state: StateFlow<ThreadUiState> = _state.asStateFlow()
    private val actions = NoteActions(publish, scope, counts, deletions, afterDelete, own, sendGate = sendGate)
    private val muteActions = mute?.let { MuteActions(it, scope, profiles, background = muteScope, sendGate = sendGate) }

    fun start() {
        // a profile the background lookup finds replaces the shown one (spec perf 3.2); flags and counts stay
        scope.launch {
            profiles.updates.collect { byKey ->
                all = all.map { it.withProfiles(byKey) }
                _state.update { s -> s.mapShown { it.withProfiles(byKey) } }
            }
        }
        // the placeholders' notes too: «Show» opens them with their mention names already known
        mentions.follow(_state.map { s -> s.items.map { it.note } + s.muted.values.map { it.note } + s.wordHidden.values.map { it.note.note } })
        bookmarks.ensureLoaded()
        scope.launch { bookmarks.changes.collect { _state.update { s -> s.mapShown(bookmarks::flags) } } }
        scope.launch { actions.changes.collect { _state.update { s -> s.mapShown(actions::flags) } } }
        // a request started on another screen greys the entry here too, and frees it again when it failed
        scope.launch { deletions.pending.collect { _state.update { s -> s.mapShown(actions::flags) } } }
        scope.launch {
            deletions.deleted.collect { gone ->
                // spec 4.2: the focused note is gone, so the screen closes; another one just leaves the list below
                if (noteId in gone || _state.value.focusedId in gone) _state.update { it.copy(closed = true) }
            }
        }
        // a deleted note or a muted account leaves the list; replies to it and the focused note stay (spec 4.2, 9.3)
        scope.launch { visibility.changes.collect { refilter() } }
        decorations.start()
        scope.launch { decorations.changes.collect { _state.update { s -> s.mapShown(decorations::decorate) } } }
        scope.launch {
            counts.counts.collect {
                _state.update { s -> s.mapShown(::withCounts) }
                markFocusedCounts()
            }
        }
        scope.launch {
            try {
                var seen = false
                // spec perf2 C6: a rebuild never queues behind stale views; the newest one wins
                threads.observe(noteId).conflate().collect { view ->
                    seen = true
                    if (view.gone) {
                        all = emptyList() // a later refilter must not bring the withdrawn thread back
                        _state.update { it.copy(items = emptyList(), loading = false, notFound = true) }
                        return@collect
                    }
                    // spec perf2 A6: the focused note's counts take the priority lane at once, not at the first visible()
                    if (!focusedAsked) {
                        focusedAsked = true
                        // backlog 135: a kind 16 without its original is not counted, nothing can like or repost it
                        val focused = view.focused.repostOf ?: view.focused
                        if (focused.kind != PostKinds.GENERIC_REPOST) counts.request(listOf(focused.id), priority = true)
                    }
                    // spec 2026-10-16 §4: the ancestor chain, the focused note, then each direct reply with at most one child
                    val strands = Strands.build(view.focused, view.replies)
                    // spec 2026-10-16 §4.1: the root stays on top even when the walk did not reach it (or failed)
                    val ancestors = view.root?.takeIf { r -> r.id != view.focused.id && view.ancestors.none { it.id == r.id } }
                        ?.let { listOf(Slot.Shown(it)) + view.ancestors } ?: view.ancestors
                    val shownAncestors = ancestors.filterIsInstance<Slot.Shown>().map { it.note }
                    val withFocused = (shownAncestors + view.focused + strands.flatMap { listOfNotNull(it.reply, it.child) }).distinctBy { it.id }
                    val rows = buildList {
                        ancestors.forEachIndexed { i, a -> add(ThreadRow.Ancestor(a.id, lineAbove = i > 0, pending = a is Slot.Pending)) }
                        add(ThreadRow.Focused(view.focused.id, lineAbove = ancestors.isNotEmpty()))
                        for (s in strands) {
                            add(ThreadRow.Reply(s.reply.id, lineBelow = s.child != null, keepWhenHidden = s.child != null, orphan = s.reply.replyToId != view.focused.id))
                            s.child?.let { add(ThreadRow.Child(it.id)) }
                            if (s.hidden > 0) add(ThreadRow.More("more-${s.reply.id}", open = s.reply.id))
                        }
                    }
                    val byKey = profiles.getAll(withFocused.map { it.author })
                    all = withFocused.map { n -> NoteUi(n, byKey.getValue(n.author), byKey.getValue(n.author)) }
                    // the proof of work filter takes replies only: what stands above the focused note is its context
                    powKeep = shownAncestors.mapTo(HashSet()) { it.id }
                    // one pass for the flags; the three filters below share it
                    val current = all.map(::fresh)
                    val items = visibility.visible(current, keep = view.focused.id, powKeep = powKeep)
                    val muted = visibility.mutedOnly(current, keep = view.focused.id).associateBy { it.note.id }
                    val wordHidden = visibility.wordHidden(current, keep = view.focused.id, powKeep = powKeep)
                    val articles = ancestors.filterIsInstance<Slot.Article>().associate { it.id to it.ref }
                    _state.update { it.copy(items = items, rows = rows, focusedId = view.focused.id, loading = false, muted = muted, articles = articles, wordHidden = wordHidden) }
                    if (!contentMarked && items.isNotEmpty()) { contentMarked = true; PerfTrace.mark("thread first content") }
                    if (view.ancestors.isNotEmpty()) markOnce("thread ancestors shown")
                    if (view.repliesFetched) markOnce("thread relay replies shown")
                    markFocusedCounts()
                    // spec perf2 C6: only new notes start receipts, one fetch per new slice (MAX_LIVE_GROUPS x MAX_NOTES)
                    decorations.add(withFocused)
                }
                if (!seen) _state.update { it.copy(loading = false, notFound = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, notFound = true) }
            }
        }
    }

    fun like(note: Note) = actions.like(note, ::onActionResult)
    fun react(note: Note, emoji: String) = actions.react(note, emoji, ::onActionResult)
    fun delete(note: Note) = actions.delete(note)
    fun repost(note: Note) = actions.repost(note, ::onActionResult)
    fun bookmark(note: Note) = bookmarks.toggle(note) { m -> _state.update { s -> s.mapShown(bookmarks::flags).copy(message = m?.asMessage() ?: s.message) } }
    fun clearMessage() = _state.update { it.copy(message = null) }

    /** Spec 9.4: mutes the note's author at once; the publish runs behind it, a failure brings the account back with the usual message. */
    fun mute(note: Note) {
        muteActions?.mute(note.author) { m, ok -> _state.update { it.copy(message = Message(m, undoMute = note.author.takeIf { ok })) } }
    }

    /** The snackbar's "Undo" (spec 9.4): the account's replies return at once, from the unfiltered thread. */
    fun unmute(pubkey: String) {
        // the callback may run on the session's scope: refilter() reads [all], which this controller's scope writes
        muteActions?.unmute(pubkey) { m -> if (m == null) scope.launch { refilter() } else _state.update { it.copy(message = m.asMessage()) } }
    }

    /** Backlog 81: mutes the note's conversation; the list hides it at once, "Undo" brings it back. */
    fun muteThread(note: Note) {
        val key = note.threadKey()
        muteActions?.muteThread(key) { m, ok -> _state.update { it.copy(message = Message(m, undo = { unmuteThread(key) }.takeIf { ok })) } }
    }

    fun unmuteThread(note: Note) = unmuteThread(note.threadKey())

    private fun unmuteThread(key: String) {
        muteActions?.unmuteThread(key) { m -> if (m != null) _state.update { it.copy(message = m.asMessage()) } }
    }

    /**
     * The last thread as [ThreadRepository.observe] delivered it, before [visibility]: a note that was
     * filtered out (a muted account, unmuted again) comes back from here without a new emission.
     */
    private var all: List<NoteUi> = emptyList()

    /** The notes above the focused one, which the proof of work filter leaves alone. */
    private var powKeep: Set<String> = emptySet()

    /** Applies [visibility] to [all] again; shown items keep their current flags and counts. */
    private fun refilter() = _state.update { s ->
        val shown = s.items.associateBy { it.note.id }
        val current = all.map { shown[it.note.id] ?: s.muted[it.note.id] ?: s.wordHidden[it.note.id]?.note ?: fresh(it) }
        val keep = s.focusedId ?: noteId
        s.copy(
            items = visibility.visible(current, keep = keep, powKeep = powKeep),
            muted = visibility.mutedOnly(current, keep = keep).associateBy { it.note.id },
            wordHidden = visibility.wordHidden(current, keep = keep, powKeep = powKeep),
        )
    }

    /**
     * Applies [f] to every note the screen can show: the items and the notes behind the placeholders, which «Show»
     * opens; a shown placeholder note must take a like, a count or a late profile like any other card.
     */
    private fun ThreadUiState.mapShown(f: (NoteUi) -> NoteUi): ThreadUiState {
        val i = items.mapKeep(f)
        val m = muted.mapValuesKeep(f)
        val w = wordHidden.mapValuesKeep { h -> f(h.note).let { if (it === h.note) h else h.copy(note = it) } }
        return if (i === items && m === muted && w === wordHidden) this else copy(items = i, muted = m, wordHidden = w)
    }

    /** [ui] with the current bookmark, action, tip and count state. */
    private fun fresh(ui: NoteUi): NoteUi = withCounts(actions.flags(bookmarks.flags(decorations.decorate(ui))))

    /** Visible note ids from the list; counts are requested for their targets (spec 4.2), also of notes opened with «Show». */
    fun visible(noteIds: List<String>) {
        val s = _state.value
        val wanted = noteIds.toSet()
        val placeholders = noteIds.mapNotNull { s.muted[it] ?: s.wordHidden[it]?.note }
        val targets = (s.items.filter { it.note.id in wanted } + placeholders).mapNotNull { it.actionTarget?.id }.distinct()
        if (targets.isNotEmpty()) { counts.request(targets); actions.check(targets) }
    }

    private fun onActionResult(message: UiText) {
        _state.update { s -> s.mapShown(actions::flags).copy(message = message.asMessage()) }
    }

    /** [ui] with its current count, so a list rebuild never drops a count the collector already had (spec 4.2). */
    private fun withCounts(ui: NoteUi): NoteUi = counts.counts.value[ui.target.id].let { c -> if (c == ui.counts) ui else ui.copy(counts = c) }
}

@HiltViewModel
class ThreadViewModel @Inject constructor(session: NostrSession, handle: SavedStateHandle, factory: TipSheetFactory) : ViewModel() {
    private val ready = session.requireReady()
    val decorations = factory.decorations(viewModelScope)
    val bookmarks = BookmarkActions(ready.bookmarks, viewModelScope, background = ready.engine.backgroundScope, sendGate = ready.sendGate)
    val controller = ThreadController(checkNotNull(handle["id"]), ready.threads, ready.profiles, ready.publish, decorations, bookmarks, ready.counts, viewModelScope, mentions = MentionResolver(ready.profiles, viewModelScope, Dispatchers.Default), deletions = ready.deletions, visibility = ready.visibility.withoutThreadMute(), afterDelete = ready.afterNoteDelete, own = ready.ownReactions, mute = ready.mute, muteScope = ready.engine.backgroundScope, sendGate = ready.sendGate)
    val deletions = ready.deletions
    val mutedThreads = ready.mute.mutedThreads
    val menu = ready.noteMenu(delete = controller::delete, mute = controller::mute, muteThread = controller::muteThread, unmuteThread = controller::unmuteThread)
    val tipSheet = factory.tipSheet(viewModelScope)
    init { controller.start() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadScreen(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onReply: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onHashtag: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit = { _, _ -> },
    onOpenVideo: (String) -> Unit = {},
    onQuote: (String) -> Unit = {},
    vm: ThreadViewModel = hiltViewModel(),
) {
    val state by vm.controller.state.collectAsStateWithLifecycle()
    val names by vm.controller.names.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val mutedThreads by vm.mutedThreads.collectAsStateWithLifecycle()
    var tippersFor by remember { mutableStateOf<Note?>(null) }
    LaunchedEffect(state.closed) { if (state.closed) onBack() }
    MessageSnackbar(state.message, snackbar, onUnmute = vm.controller::unmute, onShown = vm.controller::clearMessage)
    DeletionMessages(vm.deletions, snackbar)
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.thread_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) } })
    }, snackbarHost = { MonostrSnackbarHost(snackbar, Modifier.muteUndoTag(state.message)) }) { padding ->
        when {
            state.loading -> LoadingScreen()
            state.notFound -> Text(stringResource(R.string.thread_not_found), Modifier.padding(padding).padding(Spacing.l))
            else -> Box(Modifier.padding(padding).fillMaxSize()) {
                val listState = rememberLazyListState()
                // backlog 28: muted notes the user tapped open, for this screen only (the account stays muted)
                var shownMuted by rememberSaveable { mutableStateOf(emptySet<String>()) }
                // backlog 130: «Show» on a word placeholder adds its notes here too, for this visit; they do not collapse again
                // built once per change, not on every frame
                val byId = remember(state.items, state.muted, state.wordHidden, shownMuted) {
                    val base = state.items.associateBy { it.note.id } + state.muted.filterKeys { it in shownMuted }
                    if (state.wordHidden.isEmpty()) base else base + state.wordHidden.filterKeys { it in shownMuted }.mapValues { it.value.note }
                }
                val rows = remember(state.rows, byId.keys, state.wordHidden.keys) { visibleRows(state.rows, byId.keys, state.wordHidden.keys) }
                // a placeholder that starts with a strand's child hangs on its head by the thread line, without a divider between
                val childIds = remember(state.rows) { state.rows.mapNotNullTo(HashSet()) { (it as? ThreadRow.Child)?.id } }
                // spec 11.5 §4: the thread opens with the focused note in view, like X's detail view — once;
                // coming back from a profile or a rotation keeps the position the user scrolled to.
                // The ancestors arrive after the first view (spec 2026-10-16 §4): wait for them unless the user scrolls first
                var scrolled by rememberSaveable(state.focusedId) { mutableStateOf(false) }
                // backlog 81: the muted hint is the list's first item, so row i sits at item i + 1
                val hintShown = state.items.firstOrNull { it.note.id == state.focusedId }?.target?.let { it.threadKey() in mutedThreads } == true
                val focusedIndex = rows.indexOfFirst { it is ThreadRow.Focused }
                LaunchedEffect(state.focusedId, focusedIndex) {
                    if (scrolled || focusedIndex <= 0) return@LaunchedEffect
                    listState.scrollToItem(focusedIndex + if (hintShown) 1 else 0)
                    scrolled = true
                }
                LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) scrolled = true }
                // backlog 81: the thread shows everything; a muted conversation says so and offers to lift it
                val focused = state.items.firstOrNull { it.note.id == state.focusedId }?.target
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("thread-list")) {
                    if (focused != null && focused.threadKey() in mutedThreads) {
                        item(key = "muted-hint") { ThreadMutedHint(onUnmute = { vm.controller.unmuteThread(focused) }) }
                    }
                    itemsIndexed(rows, key = { _, row -> row.id }) { i, row ->
                        val next = rows.getOrNull(i + 1)
                        when (row) {
                            is ThreadRow.More -> ShowRepliesRow(onClick = { onOpenThread(row.open) })
                            is ThreadRow.WordHidden -> WordHiddenRow(
                                row.ids.size, onShow = { shownMuted = shownMuted + row.ids },
                                lineAbove = row.ids.first() in childIds, lineBelow = next is ThreadRow.Child,
                            )
                            else -> {
                                val lineAbove = when (row) {
                                    is ThreadRow.Ancestor -> row.lineAbove
                                    is ThreadRow.Focused -> row.lineAbove
                                    else -> row is ThreadRow.Child
                                }
                                // the chain runs on into the focused note; a strand's head joins its child only when that child is shown
                                val lineBelow = row is ThreadRow.Ancestor || (row is ThreadRow.Reply && row.lineBelow && (next is ThreadRow.Child || (next is ThreadRow.WordHidden && next.ids.first() in childIds)))
                                val n = byId[row.id]
                                if (n == null) {
                                    val article = state.articles[row.id]
                                    if (article != null) ChainCardRow(lineBelow) { AddressCard(article, names, onOpenProfile = onOpenProfile, modifier = Modifier.testTag("thread-article-root")) }
                                    else if (row is ThreadRow.Ancestor && row.pending) PendingRow(lineAbove, lineBelow)
                                    else if (row.id in state.muted) MutedRow(lineAbove, lineBelow, onShow = { shownMuted = shownMuted + row.id })
                                    else if (row.id in state.wordHidden) WordHiddenRow(1, onShow = { shownMuted = shownMuted + row.id }, lineAbove = lineAbove, lineBelow = lineBelow)
                                    else UnavailableRow(lineAbove, lineBelow)
                                } else NoteCard(
                                    note = n,
                                    replyContext = row is ThreadRow.Reply && row.orphan,
                                    onOpen = { if (n.note.id != state.focusedId) onOpenThread(n.note.id) },
                                    onOpenProfile = onOpenProfile,
                                    onReply = { onReply(n.target.id) },
                                    onLike = { vm.controller.like(n.target) },
                                    onReact = { e -> vm.controller.react(n.target, e) },
                                    onRepost = { vm.controller.repost(n.target) },
                                    onQuote = { onQuote(n.target.id) },
                                    onTip = { vm.tipSheet.open(n.target) },
                                    onShowTippers = { tippersFor = n.target },
                                    onHashtag = onHashtag,
                                    onOpenNote = onOpenThread,
                                    onBookmark = { vm.controller.bookmark(n.target) },
                                    onOpenMedia = onOpenMedia,
                                    onOpenVideo = onOpenVideo,
                                    names = names,
                                    menu = vm.menu,
                                    collapsed = n.note.id != state.focusedId,
                                    detail = n.note.id == state.focusedId,
                                    lineAbove = lineAbove,
                                    lineBelow = lineBelow,
                                    mutedWord = state.wordHidden[row.id]?.word,
                                )
                            }
                        }
                        // one divider below the focused note and after each strand, none inside a strand or the ancestor chain
                        val strandStarts = next is ThreadRow.Reply || (next is ThreadRow.WordHidden && next.ids.first() !in childIds)
                        if (row is ThreadRow.Focused || strandStarts || next == null) HorizontalDivider()
                    }
                }
                // only cards: a closed placeholder needs no counts
                VisibleNotes(listState) { ids -> vm.controller.visible(ids.filter { it in byId }) }
            }
        }
    }
    TipSheetHost(vm.tipSheet)
    tippersFor?.let { TippersDialog(it, load = vm.decorations::tippers, onDismiss = { tippersFor = null }) }
}

/** Backlog 81: shown above a muted conversation that was opened anyway. */
@Composable
private fun ThreadMutedHint(onUnmute: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.thread_muted_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = onUnmute, modifier = Modifier.testTag("thread-muted-unmute")) { Text(stringResource(R.string.unmute_thread)) }
    }
}
