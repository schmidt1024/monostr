package com.monostr.app.ui.report

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.monostr.app.R
import com.monostr.app.ui.common.GuardedModalBottomSheet
import com.monostr.app.ui.common.RootSnackbarHost
import com.monostr.app.ui.common.SnackbarSlot
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.asString
import com.monostr.app.ui.common.resolve
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.Report
import com.monostr.nostr.model.ReportReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the report sheet needs of the session; [ReportActions] in the app, a fake in tests. */
interface ReportBackend {
    fun offersMute(account: String): Boolean
    suspend fun alreadyReported(target: ReportTarget): Boolean
    suspend fun send(report: Report, alsoMute: Boolean): ReportOutcome
    /** The mute alone, for a target reported before; null when it held, else the text to show. */
    suspend fun muteOnly(account: String): UiText?
    /** The sheet is gone (closed, sent, or left). */
    fun close()
}

/** The report sheet (backlog 132). [error]: the last try's failure, shown until the next. */
data class ReportSheetState(
    val target: ReportTarget,
    val reason: ReportReason? = null,
    val comment: String = "",
    val alsoMute: Boolean = true,
    /** The tick is shown: the account is not muted yet and the mute list can be written. */
    val showMute: Boolean,
    /** This account of the user reported the target before: only the mute is offered. */
    val already: Boolean,
    val sending: Boolean = false,
    val error: UiText? = null,
    /** A report that failed muted the account all the same: the sheet says so, and the tick is gone. */
    val muted: Boolean = false,
) {
    val canSend: Boolean get() = reason != null && !sending && !already
}

/**
 * One sheet's state and actions. [scope] is the sheet's own: leaving the sheet cancels the waiting here, never the sending,
 * which runs in [ReportActions]' scope. [onDone] gets the message for the snackbar once the sheet closed after a success
 * (a sent report, or the mute of a target reported before).
 */
class ReportSheetController(
    private val target: ReportTarget,
    private val backend: ReportBackend,
    private val scope: CoroutineScope,
    private val onDone: (UiText) -> Unit,
) {
    private val _state = MutableStateFlow<ReportSheetState?>(null)

    /** Null until the memory of reported targets was read: the sheet opens in its final form, not as a form that turns into «Already reported». */
    val state: StateFlow<ReportSheetState?> = _state.asStateFlow()

    /** Set by [cancel]: an answer that arrives after it shows nothing, also if [scope] is still alive. */
    private var left = false

    fun start() {
        scope.launch {
            val already = backend.alreadyReported(target)
            _state.value = ReportSheetState(target, showMute = backend.offersMute(target.account), already = already)
        }
    }

    fun pick(reason: ReportReason) = edit { it.copy(reason = reason) }

    /** At most [Report.MAX_COMMENT] code points: a longer paste is cut, as the report would cut it anyway. */
    fun comment(text: String) = edit {
        val cut = if (text.codePointCount(0, text.length) > Report.MAX_COMMENT) text.substring(0, text.offsetByCodePoints(0, Report.MAX_COMMENT)) else text
        it.copy(comment = cut)
    }

    fun setAlsoMute(on: Boolean) = edit { it.copy(alsoMute = on) }

    /** The choices are locked while a send or mute runs. */
    private fun edit(change: (ReportSheetState) -> ReportSheetState) = _state.update { s -> if (s == null || s.sending) s else change(s) }

    fun send() {
        val s = _state.value ?: return
        // the check and the flag in one step: a double tap lands here twice before the button is redrawn as disabled
        if (!s.canSend) return
        _state.value = s.copy(sending = true, error = null)
        val report = Report(target.account, target.noteId, s.reason!!, s.comment)
        scope.launch {
            when (val outcome = backend.send(report, alsoMute = s.showMute && s.alsoMute)) {
                is ReportOutcome.Sent -> {
                    if (left) return@launch
                    backend.close()
                    onDone(uiText(if (outcome.muted) R.string.report_sent_muted else R.string.report_sent))
                }
                // a mute that held stays and is named; nothing is left to mute, so the tick goes (a retry asks for none)
                is ReportOutcome.Failed -> _state.update {
                    it?.copy(sending = false, error = outcome.reason, muted = it.muted || outcome.muted, showMute = it.showMute && !outcome.muted)
                }
            }
        }
    }

    /** «Already reported»: the mute alone, then the sheet closes with «Account muted»; a refusal keeps it with the reason. */
    fun mute() {
        val s = _state.value ?: return
        if (!s.already || !s.showMute || s.sending) return
        _state.value = s.copy(sending = true, error = null)
        scope.launch {
            val failure = backend.muteOnly(target.account)
            if (failure == null) {
                if (!left) {
                    backend.close()
                    onDone(uiText(R.string.report_muted))
                }
            } else {
                _state.update { it?.copy(sending = false, error = failure) }
            }
        }
    }

    /** «Cancel», back or a swipe: the sheet goes at once, a running send goes on and is not reported here. */
    fun cancel() {
        left = true
        backend.close()
    }
}

/**
 * The one report sheet of the app, placed once at the navigation root: shown while [ReportActions.requests] holds a target,
 * whichever screen's menu asked. The snackbar for the result is its own, as the sheet closes before it shows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportHost(reports: ReportActions, slot: SnackbarSlot = SnackbarSlot.OVER_SYSTEM_BAR) {
    val target by reports.requests.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val hostScope = rememberCoroutineScope()
    val context = LocalContext.current
    target?.let { t ->
        key(t) {
            val sheetScope = rememberCoroutineScope()
            val controller = remember {
                ReportSheetController(t, reports, sheetScope, onDone = { m -> hostScope.launch { snackbar.showSnackbar(m.resolve(context)) } }).also { it.start() }
            }
            val state by controller.state.collectAsStateWithLifecycle()
            state?.let { s ->
                GuardedModalBottomSheet(onDismissRequest = controller::cancel, modifier = Modifier.testTag("report-sheet"), sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    ReportSheetContent(s, controller::pick, controller::comment, controller::setAlsoMute, controller::send, controller::mute, controller::cancel)
                }
            }
        }
    }
    // where the shown screen's own snackbars sit ([slot]), not a fixed lift that floats on screens without the tab bar
    RootSnackbarHost(snackbar, slot)
}

/** Stateless sheet content, testable without Hilt or a session. */
@Composable
fun ReportSheetContent(
    state: ReportSheetState,
    onPick: (ReportReason) -> Unit,
    onComment: (String) -> Unit,
    onAlsoMute: (Boolean) -> Unit,
    onSend: () -> Unit,
    onMute: () -> Unit,
    onCancel: () -> Unit,
) {
    val locked = state.sending
    // scrolls, so the field reaches the room above the keyboard on a small screen (the sheet pads for the keyboard itself)
    Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl)) {
        Text(
            stringResource(if (state.target.noteId != null) R.string.report_title_note else R.string.report_title_account),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }.testTag("report-title"),
        )
        Spacer(Modifier.height(Spacing.s))
        if (state.already) {
            Text(stringResource(R.string.report_already), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("report-already"))
        } else {
            Text(stringResource(R.string.report_explain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Spacing.s))
            Column(Modifier.selectableGroup()) {
                REASONS.forEach { (reason, label) ->
                    val selected = state.reason == reason
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = selected, enabled = !locked, role = Role.RadioButton, onClick = { onPick(reason) })
                            .testTag("report-reason-${reason.tag}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null, enabled = !locked)
                        Spacer(Modifier.width(Spacing.m))
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            Spacer(Modifier.height(Spacing.s))
            OutlinedTextField(
                value = state.comment, onValueChange = onComment, enabled = !locked,
                label = { Text(stringResource(R.string.report_comment)) },
                minLines = 2, maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                supportingText = { Text("${state.comment.codePointCount(0, state.comment.length)}/${Report.MAX_COMMENT}", Modifier.fillMaxWidth(), textAlign = TextAlign.End) },
                modifier = Modifier.fillMaxWidth().testTag("report-comment"),
                shape = MaterialTheme.shapes.medium,
            )
            if (state.showMute) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = state.alsoMute, enabled = !locked, role = Role.Checkbox, onValueChange = onAlsoMute)
                        .testTag("report-also-mute"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = state.alsoMute, onCheckedChange = null, enabled = !locked)
                    Spacer(Modifier.width(Spacing.m))
                    Text(stringResource(R.string.report_also_mute), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        state.error?.let { reason ->
            Spacer(Modifier.height(Spacing.s))
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("report-error")) {
                // a refused mute of a reported target is no report that failed: the reason alone
                if (!state.already) Text(stringResource(R.string.report_failed), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text(reason.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        if (state.muted) {
            Spacer(Modifier.height(Spacing.xs))
            Text(
                stringResource(R.string.report_muted), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("report-muted"),
            )
        }
        Spacer(Modifier.height(Spacing.l))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            // never locked: the sheet can be left while sending, the sending goes on
            TextButton(onClick = onCancel, modifier = Modifier.testTag("report-cancel")) { Text(stringResource(R.string.action_cancel)) }
            Spacer(Modifier.width(Spacing.s))
            if (!state.already) {
                val label = stringResource(if (state.error != null) R.string.report_retry else R.string.report_send)
                Button(onClick = onSend, enabled = state.canSend, shape = MaterialTheme.shapes.medium, modifier = Modifier.semantics { if (locked) contentDescription = label }.testTag("report-send")) {
                    if (locked) Progress() else Text(label)
                }
            } else if (state.showMute) {
                val label = stringResource(R.string.report_mute)
                Button(onClick = onMute, enabled = !locked, shape = MaterialTheme.shapes.medium, modifier = Modifier.semantics { if (locked) contentDescription = label }.testTag("report-mute")) {
                    if (locked) Progress() else Text(label)
                }
            }
        }
    }
}

@Composable
private fun Progress() = CircularProgressIndicator(Modifier.size(18.dp).testTag("report-sending"), strokeWidth = 2.dp)

private val REASONS = listOf(
    ReportReason.SPAM to R.string.report_reason_spam,
    ReportReason.ILLEGAL to R.string.report_reason_illegal,
    ReportReason.HARASSMENT to R.string.report_reason_harassment,
    ReportReason.OTHER to R.string.report_reason_other,
)

/** The tab bar's 60 dp and its divider. */
