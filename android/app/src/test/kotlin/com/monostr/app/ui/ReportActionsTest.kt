package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.net.SendGate
import com.monostr.app.session.AccountBusy
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.report.ReportActions
import com.monostr.app.ui.report.ReportOutcome
import com.monostr.app.ui.report.ReportTarget
import com.monostr.app.ui.report.ReportedStore
import com.monostr.nostr.ClientTag
import com.monostr.nostr.SigningRejectedException
import com.monostr.nostr.model.Report
import com.monostr.nostr.model.ReportReason
import com.monostr.nostr.net.NetworkGate
import com.monostr.nostr.net.NetworkMode
import com.monostr.nostr.repo.ListOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReportActionsTest {
    private val me = "e".repeat(64)
    private val alice = "a".repeat(64)
    private val note = "1".repeat(64)
    private val projectRelays = listOf("wss://inbox.project.example", "wss://relay.monostr.com")
    private val report = Report(alice, note, ReportReason.SPAM)

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(testScheduler))

    /** Keeps the keys in memory, in the order added. */
    private class MemoryStore : ReportedStore {
        val keys = ArrayList<String>()
        var reads = 0
        override suspend fun contains(key: String): Boolean { reads++; return key in keys }
        override suspend fun add(key: String) { keys += key }
    }

    private class Rig(
        val dm: FakeDmRepository = FakeDmRepository(),
        val mute: FakeMute = FakeMute(),
        val store: MemoryStore = MemoryStore(),
    )

    private val closedGate = SendGate(NetworkGate().apply { set(NetworkMode.Tor(1, 2)) }, { false }, flowOf(false))

    private fun TestScope.actions(rig: Rig, gate: SendGate = SendGate.OPEN, canEncrypt: () -> Boolean = { true }, scope: CoroutineScope = eager(), busy: AccountBusy = AccountBusy()) =
        ReportActions(rig.dm, FakeDmRelays(peers = mapOf(ClientTag.PROJECT_PUBKEY to projectRelays)), gate, rig.mute, rig.store, scope, me, canEncrypt, busy)

    @Test
    fun `a sent report is one wrap to the project's DM relays and is remembered`() = runTest {
        val rig = Rig()
        val outcome = actions(rig).send(report, alsoMute = false)
        assertEquals(ReportOutcome.Sent(muted = false), outcome)
        assertEquals(listOf(report to projectRelays), rig.dm.reports.toList())
        assertEquals(listOf(report.key), rig.store.keys)
        assertTrue(actions(rig).alreadyReported(ReportTarget(alice, note)))
        assertFalse(actions(rig).alreadyReported(ReportTarget(alice, null)))
        assertTrue(rig.mute.muted.value.isEmpty())
    }

    @Test
    fun `the mute goes before the sending`() = runTest {
        val rig = Rig(mute = FakeMute().apply { gate = CompletableDeferred() })
        val result = async { actions(rig).send(report, alsoMute = true) }
        runCurrent()
        assertEquals(setOf(alice), rig.mute.muted.value)
        assertTrue(rig.dm.reports.isEmpty())
        rig.mute.gate!!.complete(Unit); runCurrent()
        assertEquals(ReportOutcome.Sent(muted = true), result.await())
        assertEquals(1, rig.dm.reports.size)
    }

    @Test
    fun `the mute stays when the sending fails, and a failed mute does not stop the report`() = runTest {
        val failing = Rig(dm = FakeDmRepository().apply { reportResult = false })
        assertEquals(ReportOutcome.Failed(uiText(R.string.error_send_failed), muted = true), actions(failing).send(report, alsoMute = true))
        assertEquals(setOf(alice), failing.mute.muted.value)

        // the mute list's own outcome decides: a refused write is no mute, though the report went out
        val muteFails = Rig(mute = FakeMute(outcome = ListOutcome.PublishFailed))
        assertEquals(ReportOutcome.Sent(muted = false), actions(muteFails).send(report, alsoMute = true))
        assertTrue(muteFails.mute.muted.value.isEmpty())
        val muteRejected = Rig(mute = FakeMute(outcome = ListOutcome.Rejected), dm = FakeDmRepository().apply { reportResult = false })
        assertEquals(ReportOutcome.Failed(uiText(R.string.error_send_failed), muted = false), actions(muteRejected).send(report, alsoMute = true))
    }

    @Test
    fun `a target recorded meanwhile is not sent a second time, the asked-for mute still happens`() = runTest {
        // the sheet was left while sending, reopened before that send finished, and «Send» tapped after it finished
        val rig = Rig().apply { store.keys += report.key }
        assertEquals(ReportOutcome.Sent(muted = true), actions(rig).send(report, alsoMute = true))
        assertTrue(rig.dm.reports.isEmpty())
        assertEquals(setOf(alice), rig.mute.muted.value)
        assertEquals(listOf(report.key), rig.store.keys)

        val noMute = Rig().apply { store.keys += report.key }
        assertEquals(ReportOutcome.Sent(muted = false), actions(noMute).send(report, alsoMute = false))
        assertTrue(noMute.dm.reports.isEmpty())
        assertTrue(noMute.mute.muted.value.isEmpty())
    }

    @Test
    fun `a closed send gate asks nothing of the signer, no mute and no send`() = runTest {
        val rig = Rig()
        val outcome = actions(rig, gate = closedGate).send(report, alsoMute = true)
        assertEquals(ReportOutcome.Failed(uiText(R.string.send_blocked_tor), muted = false), outcome)
        assertTrue(rig.dm.reports.isEmpty())
        // FakeMute flips the set at once on any write: an empty set means mute() was never called
        assertTrue(rig.mute.muted.value.isEmpty())
        assertTrue(rig.store.keys.isEmpty())
    }

    @Test
    fun `a running report keeps an account switch waiting`() = runTest {
        val busy = AccountBusy()
        val rig = Rig(dm = FakeDmRepository().apply { reportGate = CompletableDeferred() })
        val a = actions(rig, busy = busy)
        val result = async { a.send(report, alsoMute = false) }
        runCurrent()
        assertTrue(busy.busy.value)
        rig.dm.reportGate!!.complete(Unit); runCurrent()
        assertEquals(ReportOutcome.Sent(muted = false), result.await())
        assertFalse(busy.busy.value)
    }

    @Test
    fun `no relay took the wrap, or the signer refused, is failed and not remembered`() = runTest {
        val rig = Rig(dm = FakeDmRepository().apply { reportResult = false })
        assertEquals(ReportOutcome.Failed(uiText(R.string.error_send_failed), muted = false), actions(rig).send(report, alsoMute = false))
        assertTrue(rig.store.keys.isEmpty())

        val refused = Rig(dm = FakeDmRepository().apply { reportError = SigningRejectedException() })
        assertEquals(ReportOutcome.Failed(uiText(R.string.error_signing_rejected), muted = false), actions(refused).send(report, alsoMute = false))
        assertTrue(refused.store.keys.isEmpty())

        val broken = Rig(dm = FakeDmRepository().apply { reportError = IllegalStateException("tor leg") })
        assertEquals(ReportOutcome.Failed(uiText(R.string.error_send_failed), muted = false), actions(broken).send(report, alsoMute = false))
    }

    @Test
    fun `two sends of one target at once are one wrap, and both get its outcome`() = runTest {
        val rig = Rig(dm = FakeDmRepository().apply { reportGate = CompletableDeferred() })
        val a = actions(rig)
        val first = async { a.send(report, alsoMute = false) }
        val second = async { a.send(report.copy(comment = "again"), alsoMute = false) }
        runCurrent()
        rig.dm.reportGate!!.complete(Unit); runCurrent()
        assertEquals(ReportOutcome.Sent(muted = false), first.await())
        assertEquals(ReportOutcome.Sent(muted = false), second.await())
        assertEquals(1, rig.dm.reports.size)
        // once it ended and recorded the target, a new send for the key puts no second wrap out (final review item 7)
        assertEquals(ReportOutcome.Sent(muted = false), a.send(report, alsoMute = false))
        assertEquals(1, rig.dm.reports.size)
    }

    @Test
    fun `a sheet left while sending does not cancel the sending`() = runTest {
        val rig = Rig(dm = FakeDmRepository().apply { reportGate = CompletableDeferred() })
        val a = actions(rig)
        val sheet = eager()
        var outcome: ReportOutcome? = null
        sheet.launch { outcome = a.send(report, alsoMute = false) }
        runCurrent()
        sheet.cancel()
        rig.dm.reportGate!!.complete(Unit); runCurrent()
        assertNull(outcome)
        assertEquals(1, rig.dm.reports.size)
        assertEquals(listOf(report.key), rig.store.keys)
    }

    @Test
    fun `the mute alone, for a target reported before, follows the same gate and names a refusal`() = runTest {
        val rig = Rig()
        assertNull(actions(rig).muteOnly(alice))
        assertEquals(setOf(alice), rig.mute.muted.value)
        assertTrue(rig.dm.reports.isEmpty())

        val gated = Rig()
        assertEquals(uiText(R.string.send_blocked_tor), actions(gated, gate = closedGate).muteOnly(alice))
        assertTrue(gated.mute.muted.value.isEmpty())

        val readOnly = Rig(mute = FakeMute(outcome = ListOutcome.Unsupported))
        assertEquals(uiText(R.string.mute_read_only), actions(readOnly).muteOnly(alice))
    }

    @Test
    fun `available only for others and only when the signer can NIP-44`() = runTest {
        assertTrue(actions(Rig()).available(alice))
        assertFalse(actions(Rig()).available(me))
        assertFalse(actions(Rig(), canEncrypt = { false }).available(alice))
    }

    @Test
    fun `the mute is offered only for an account not muted yet and a list that can be written`() = runTest {
        assertTrue(actions(Rig()).offersMute(alice))
        assertFalse(actions(Rig(mute = FakeMute(initial = setOf(alice)))).offersMute(alice))
        val readOnly = FakeMute(writable = false).apply { ensureLoaded(interactive = false) }
        assertFalse(actions(Rig(mute = readOnly)).offersMute(alice))
        // not loaded yet: the write loads it first, as the note menu's mute does
        assertTrue(actions(Rig(mute = FakeMute(writable = false))).offersMute(alice))
        assertFalse(actions(Rig()).offersMute(me))
    }

    @Test
    fun `building it reads nothing and starts nothing`() = runTest {
        val rig = Rig()
        val scope = eager()
        actions(rig, scope = scope)
        runCurrent()
        assertEquals(0, rig.store.reads)
        assertTrue(scope.coroutineContext[Job]!!.children.none())
    }

    @Test
    fun `open and close drive the sheet request`() = runTest {
        val a = actions(Rig())
        assertNull(a.requests.value)
        a.open(ReportTarget(alice, note))
        assertEquals(ReportTarget(alice, note), a.requests.value)
        a.close()
        assertNull(a.requests.value)
    }

    @Test
    fun `a target's key is the report's key`() {
        assertEquals(Report(alice, note, ReportReason.OTHER).key, ReportTarget(alice, note).key)
        assertEquals(Report(alice, null, ReportReason.OTHER).key, ReportTarget(alice, null).key)
    }
}
