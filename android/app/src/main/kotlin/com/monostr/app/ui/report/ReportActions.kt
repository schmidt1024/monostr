package com.monostr.app.ui.report

import com.monostr.app.R
import com.monostr.app.net.SendGate
import com.monostr.app.session.AccountBusy
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.listFailure
import com.monostr.app.ui.common.offersMute
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.common.userMessage
import com.monostr.nostr.ClientTag
import com.monostr.nostr.model.Report
import com.monostr.nostr.repo.DmRelaysRepository
import com.monostr.nostr.repo.DmRepository
import com.monostr.nostr.repo.ListOutcome
import com.monostr.nostr.repo.MuteRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What can be reported: an account, or one of its notes. */
data class ReportTarget(val account: String, val noteId: String?) {
    /** The same key as [Report.key], so the memory of reported targets matches a sent report. */
    val key: String get() = if (noteId == null) account else "$account:$noteId"
}

/** How a [ReportActions.send] ended. */
sealed interface ReportOutcome {
    /** A relay of the project account took the wrap; the target is remembered. [muted]: a mute was asked for and the list took it. */
    data class Sent(val muted: Boolean) : ReportOutcome
    /** Nothing went out (or no relay took it); [reason] is the text to show. [muted] as for [Sent]: the mute stays either way. */
    data class Failed(val reason: UiText, val muted: Boolean) : ReportOutcome
}

/**
 * Backlog 132: a private report to the project account. Holds the sheet request ([requests]) and sends on [scope] (the engine's
 * background scope), so a sheet that is left while sending does not cancel the report. Building it reads nothing and starts nothing:
 * the store of reported targets is read only by [alreadyReported].
 */
class ReportActions(
    private val dm: DmRepository,
    private val dmRelays: DmRelaysRepository,
    private val sendGate: SendGate,
    private val mute: MuteRepository,
    private val store: ReportedStore,
    private val scope: CoroutineScope,
    private val ownPubkey: String,
    /** Whether the signer can encrypt with NIP-44; without it no report can be sent and none is offered. */
    private val canEncrypt: () -> Boolean,
    /** A report in flight holds an account switch back, as a DM send does. */
    private val busy: AccountBusy = AccountBusy(),
) : ReportBackend {
    private val _requests = MutableStateFlow<ReportTarget?>(null)

    /** The target whose sheet is to be shown; null while none is. */
    val requests: StateFlow<ReportTarget?> = _requests.asStateFlow()

    /** The sends running, by [Report.key]; guarded by itself. */
    private val running = HashMap<String, Deferred<ReportOutcome>>()

    /** Asks the sheet host to show the sheet for [target]. */
    fun open(target: ReportTarget) { _requests.value = target }

    /** The sheet was closed. */
    override fun close() { _requests.value = null }

    /** Whether «Report» is offered for [author]'s notes and profile: never for the user's own, never without NIP-44. */
    fun available(author: String): Boolean = author != ownPubkey && canEncrypt()

    /** Whether the sheet offers to mute [account] too: not when it is muted already or the mute list cannot be written. */
    override fun offersMute(account: String): Boolean = account !in mute.muted.value && offersMute(account, ownPubkey, mute.state.value)

    /** Whether this account of the user reported [target] already; false when the memory cannot be read. */
    override suspend fun alreadyReported(target: ReportTarget): Boolean = try {
        store.contains(target.key)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /**
     * Refuses at once while the send gate is closed (nothing is asked of the signer then, not even the mute). Otherwise
     * mutes the account first when [alsoMute] (whatever the report's outcome), then sends [report] as one gift wrap to the
     * project account's DM relays. Runs on [scope]: a caller cancelled meanwhile only stops waiting. A second call for the
     * same key while one runs waits for that one and gets its outcome (one wrap, its [alsoMute] is not looked at).
     */
    override suspend fun send(report: Report, alsoMute: Boolean): ReportOutcome {
        val key = report.key
        val job = synchronized(running) {
            running[key] ?: scope.async(start = CoroutineStart.LAZY) { busy.track { deliver(report, alsoMute) } }.also { started ->
                running[key] = started
                started.invokeOnCompletion { synchronized(running) { running.remove(key, started) } }
            }
        }
        job.start()
        return job.await()
    }

    /**
     * The sheet's mute for a target reported before: the same gate as a report's mute, on [scope] (a sheet left meanwhile does
     * not cut the list's write off). Null when the list took it, else the text to show.
     */
    override suspend fun muteOnly(account: String): UiText? {
        if (!sendGate.canSend.value) return uiText(R.string.send_blocked_tor)
        return scope.async {
            try {
                mute.mute(account).let { if (it == ListOutcome.Ok) null else listFailure(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.userMessage()
            }
        }.await()
    }

    private suspend fun deliver(report: Report, alsoMute: Boolean): ReportOutcome {
        // the gate first: the mute list's write has the signer encrypt (with Amber a prompt), for a mute that a closed gate
        // would only revert (MuteActions refuses the same way)
        if (!sendGate.canSend.value) return ReportOutcome.Failed(uiText(R.string.send_blocked_tor), muted = false)
        // A sheet left while sending and reopened before that send finished still offers «Send»: once that send recorded
        // the target, a second tap must not put a second wrap out (final review item 7). Unreadable memory: send.
        val recorded = alreadyReported(ReportTarget(report.account, report.noteId))
        // the mute before the report and whatever its outcome: the user asked for it; only the list's own answer counts
        val muted = alsoMute && try {
            mute.mute(report.account) == ListOutcome.Ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (recorded) return ReportOutcome.Sent(muted)
        val sent = try {
            dm.sendReport(report, dmRelays.dmRelays(ClientTag.PROJECT_PUBKEY))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ReportOutcome.Failed(e.userMessage(), muted)
        }
        if (!sent) return ReportOutcome.Failed(uiText(R.string.error_send_failed), muted)
        // the report is out: a memory that cannot be written only means the sheet may offer it again
        quietly { store.add(report.key) }
        return ReportOutcome.Sent(muted)
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // nothing to show: see the callers
        }
    }
}
