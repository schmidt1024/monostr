package com.monostr.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.net.SendGate
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.MonostrSnackbarHost
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.asString
import com.monostr.app.ui.common.listFailure
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.common.userMessage
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.MutedWords
import com.monostr.nostr.repo.ListOutcome
import com.monostr.nostr.repo.MuteRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** [words] are the entries as stored; [hint] sits under the field (refused input), [message] is a failed write for the snackbar. */
data class MutedWordsUiState(
    val words: List<String> = emptyList(),
    val input: String = "",
    /** The private part of the list cannot be read, so nothing can be changed. */
    val readOnly: Boolean = false,
    /** The list is known loaded: "No muted words." waits for it. */
    val loaded: Boolean = false,
    val hint: UiText? = null,
    val message: UiText? = null,
) {
    val full: Boolean get() = words.size >= MutedWords.MAX_ENTRIES
    val canAdd: Boolean get() = !readOnly && !full && MutedWords.normalize(input) != null
}

/** The settings list of muted words (backlog 130): the only place where words are added and removed. */
class MutedWordsController(
    private val mute: MuteRepository,
    private val scope: CoroutineScope,
    /** The scope list writes run on, so they survive the screen that started them; null (tests) = [scope]. */
    muteScope: CoroutineScope? = null,
    /** Whether anything may leave now; open only in tests. */
    private val sendGate: SendGate = SendGate.OPEN,
) {
    private val writes: CoroutineScope = muteScope ?: scope
    private val _state = MutableStateFlow(MutedWordsUiState())
    val state: StateFlow<MutedWordsUiState> = _state.asStateFlow()
    /** Words whose write is running: they count for the duplicate and the full check before the list shows them. */
    private val pending = MutableStateFlow<Set<String>>(emptySet())

    fun start() {
        // here the signer may be asked (interactive): the user opened the list on purpose
        scope.launch {
            try {
                mute.ensureLoaded(interactive = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.userMessage()) }
            }
        }
        scope.launch {
            combine(mute.mutedWords, mute.state) { words, list -> words to list }.collect { (words, list) ->
                _state.update { it.copy(words = words, readOnly = list.loaded && !list.writable, loaded = list.loaded || words.isNotEmpty()) }
            }
        }
    }

    /**
     * At most [MutedWords.MAX_LENGTH] code points: a longer paste is cut, not refused. Lower case can make a word longer
     * (a dotted capital I becomes two code points): then «Add» stays off and the hint says why.
     */
    fun setInput(text: String) {
        val cut = if (text.codePointCount(0, text.length) > MutedWords.MAX_LENGTH) text.substring(0, text.offsetByCodePoints(0, MutedWords.MAX_LENGTH)) else text
        val tooLong = cut.isNotBlank() && MutedWords.normalize(cut) == null
        _state.update { it.copy(input = cut, hint = if (tooLong) uiText(R.string.muted_words_too_long) else null) }
    }

    fun add() {
        val s = _state.value
        if (s.readOnly) return
        val text = s.input
        val word = MutedWords.normalize(text) ?: return
        // the list shows a word at once while its write still runs: as a set, a word counts once, shown or pending
        val taken = s.words.mapTo(HashSet()) { MutedWords.normalize(it) ?: it } + pending.value
        if (word in taken) {
            _state.update { it.copy(hint = uiText(R.string.muted_words_duplicate)) }
            return
        }
        if (taken.size >= MutedWords.MAX_ENTRIES) {
            _state.update { it.copy(hint = uiText(R.string.muted_words_full)) }
            return
        }
        if (!sendGate.canSend.value) {
            _state.update { it.copy(message = uiText(R.string.send_blocked_tor)) }
            return
        }
        // at once, so a second tap on Add finds an empty field
        pending.update { it + word }
        _state.update { it.copy(input = "", hint = null) }
        writes.launch {
            val ok = report { mute.muteWord(text) }
            pending.update { it - word }
            // a failed add gives the typed text back, unless the field holds something new by now
            if (!ok) _state.update { if (it.input.isEmpty()) it.copy(input = text) else it }
        }
    }

    /** The row goes at once (the repository flips the list); a failure brings it back with the usual text. [stored] is the value as the list holds it, also a foreign spelling. */
    fun remove(stored: String) {
        if (_state.value.readOnly) return
        if (!sendGate.canSend.value) {
            _state.update { it.copy(message = uiText(R.string.send_blocked_tor)) }
            return
        }
        writes.launch { report { mute.unmuteWord(stored) } }
    }

    /** Runs [write]; a failure goes to the snackbar. True when it succeeded. */
    private suspend fun report(write: suspend () -> ListOutcome): Boolean {
        val message = try {
            write().let { if (it == ListOutcome.Ok) null else listFailure(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.userMessage()
        }
        if (message != null) _state.update { it.copy(message = message) }
        return message == null
    }

    fun clearMessage() = _state.update { it.copy(message = null) }
}

@HiltViewModel
class MutedWordsViewModel @Inject constructor(session: NostrSession) : ViewModel() {
    private val ready = session.requireReady()
    val controller = MutedWordsController(ready.mute, viewModelScope, muteScope = ready.engine.backgroundScope, sendGate = ready.sendGate)
    init { controller.start() }
}

@Composable
fun MutedWordsScreen(onBack: () -> Unit, vm: MutedWordsViewModel = hiltViewModel()) {
    val state by vm.controller.state.collectAsStateWithLifecycle()
    MutedWordsContent(state, vm.controller::setInput, vm.controller::add, vm.controller::remove, vm.controller::clearMessage, onBack)
}

/** Draws [state]; every change goes back through the callbacks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MutedWordsContent(
    state: MutedWordsUiState,
    onInput: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
    onMessageShown: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val message = state.message?.asString()
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); onMessageShown() } }
    // The lazy list anchors on the key of its first visible row, so a row added in front of it lands above the viewport.
    // After the user's own add the list goes to the top; a change from elsewhere (another device) leaves the scroll alone.
    val listState = rememberLazyListState()
    var scrollToNew by remember { mutableStateOf(false) }
    LaunchedEffect(state.words.firstOrNull()) {
        if (scrollToNew) { scrollToNew = false; listState.scrollToItem(0) }
    }
    // a refused add (hint) adds nothing: it must not claim the next change
    LaunchedEffect(state.hint) { if (state.hint != null) scrollToNew = false }
    val add = { scrollToNew = state.canAdd; onAdd() }
    // a hint under the field: refused input, the full list or the reason for the disabled controls
    val supporting = (state.hint?.asString() ?: if (state.full) stringResource(R.string.muted_words_full) else null)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.mute_settings_words)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) } },
            )
        },
        snackbarHost = { MonostrSnackbarHost(snackbar) },
    ) { padding ->
        // edge to edge: the window does not shrink for the keyboard, so the column does and the field stays in view
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            Text(
                stringResource(R.string.muted_words_explain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
            )
            if (state.readOnly) {
                Text(
                    stringResource(R.string.mute_read_only), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s).testTag("muted-read-only"),
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.Top) {
                OutlinedTextField(
                    value = state.input, onValueChange = onInput, enabled = !state.readOnly, singleLine = true,
                    label = { Text(stringResource(R.string.muted_words_field)) },
                    suffix = { Text("${state.input.codePointCount(0, state.input.length)}/${MutedWords.MAX_LENGTH}", style = MaterialTheme.typography.labelSmall) },
                    supportingText = supporting?.let { { Text(it) } },
                    isError = state.hint != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    // Done adds and the keyboard stays: the field keeps the focus for the next word
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.weight(1f).testTag("muted-words-field"),
                )
                // the outlined field's label sits in its border: the button lines up with the box, not the label
                Button(onClick = add, enabled = state.canAdd, shape = MaterialTheme.shapes.medium, modifier = Modifier.padding(top = Spacing.s).testTag("muted-words-add")) { Text(stringResource(R.string.muted_words_add)) }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("muted-words-list"), state = listState) {
                if (state.loaded && state.words.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.muted_words_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(Spacing.l).testTag("muted-words-empty"),
                        )
                    }
                }
                itemsIndexed(state.words, key = { _, w -> w }) { index, word ->
                    ListItem(
                        headlineContent = { Text(word) },
                        trailingContent = {
                            IconButton(onClick = { onRemove(word) }, enabled = !state.readOnly, modifier = Modifier.testTag("muted-word-remove-$index")) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.muted_words_remove, word))
                            }
                        },
                    )
                }
            }
        }
    }
}
