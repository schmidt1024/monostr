package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.report.ReportBackend
import com.monostr.app.ui.report.ReportOutcome
import com.monostr.app.ui.report.ReportSheetController
import com.monostr.app.ui.report.ReportSheetState
import com.monostr.app.ui.report.ReportTarget
import com.monostr.nostr.model.Report
import com.monostr.nostr.model.ReportReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
class ReportSheetControllerTest {
    private val alice = "a".repeat(64)
    private val note = "1".repeat(64)
    private val target = ReportTarget(alice, note)

    /** Records what the sheet asks; [gate] holds a send, [outcome] answers it from the asked-for mute. */
    private class FakeBackend(var offers: Boolean = true, var already: Boolean = false) : ReportBackend {
        val sends = ArrayList<Pair<Report, Boolean>>()
        var gate: CompletableDeferred<Unit>? = null
        var outcome: (Boolean) -> ReportOutcome = { ReportOutcome.Sent(muted = it) }
        val mutes = ArrayList<String>()
        var muteFailure: UiText? = null
        var closed = 0
        override fun offersMute(account: String) = offers
        override suspend fun alreadyReported(target: ReportTarget) = already
        override suspend fun send(report: Report, alsoMute: Boolean): ReportOutcome { sends += report to alsoMute; gate?.await(); return outcome(alsoMute) }
        override suspend fun muteOnly(account: String): UiText? { mutes += account; return muteFailure }
        override fun close() { closed++ }
    }

    private fun TestScope.sheetScope(): CoroutineScope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(testScheduler))

    private class Rig(val backend: FakeBackend, val controller: ReportSheetController, val shown: MutableList<UiText>) {
        val state: ReportSheetState get() = controller.state.value!!
    }

    private fun TestScope.rig(backend: FakeBackend = FakeBackend(), scope: CoroutineScope = sheetScope()): Rig {
        val shown = ArrayList<UiText>()
        val c = ReportSheetController(target, backend, scope, onDone = { shown += it })
        c.start()
        runCurrent()
        return Rig(backend, c, shown)
    }

    @Test
    fun `nothing is shown until the memory was read, then no reason is picked and the tick is set`() = runTest {
        val c = ReportSheetController(target, FakeBackend(), sheetScope(), onDone = {})
        assertNull(c.state.value)
        c.start(); runCurrent()
        val s = c.state.value!!
        assertNull(s.reason)
        assertTrue(s.alsoMute)
        assertTrue(s.showMute)
        assertFalse(s.already)
    }

    @Test
    fun `Send only with a reason`() = runTest {
        val r = rig()
        assertFalse(r.state.canSend)
        r.controller.send(); runCurrent()
        assertTrue(r.backend.sends.isEmpty())
        r.controller.pick(ReportReason.HARASSMENT)
        assertTrue(r.state.canSend)
        assertFalse(ReportSheetState(target, ReportReason.SPAM, showMute = true, already = false, sending = true).canSend)
        assertFalse(ReportSheetState(target, ReportReason.SPAM, showMute = true, already = true).canSend)
    }

    @Test
    fun `the comment is cut at 280 code points`() = runTest {
        val r = rig()
        val long = "🥝".repeat(300) // a kiwi is two chars, one code point
        r.controller.comment(long)
        assertEquals(Report.MAX_COMMENT, r.state.comment.codePointCount(0, r.state.comment.length))
        r.controller.comment("short")
        assertEquals("short", r.state.comment)
    }

    @Test
    fun `the report carries the target, reason and comment`() = runTest {
        val r = rig()
        r.controller.pick(ReportReason.ILLEGAL)
        r.controller.comment("see the picture")
        r.controller.send(); runCurrent()
        assertEquals(listOf(Report(alice, note, ReportReason.ILLEGAL, "see the picture") to true), r.backend.sends.toList())
    }

    @Test
    fun `without the tick on offer nothing is muted, although the tick's state is true`() = runTest {
        val r = rig(FakeBackend(offers = false))
        assertFalse(r.state.showMute)
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        assertEquals(false, r.backend.sends.single().second)
    }

    @Test
    fun `the tick taken off sends without a mute`() = runTest {
        val r = rig()
        r.controller.pick(ReportReason.SPAM)
        r.controller.setAlsoMute(false)
        r.controller.send(); runCurrent()
        assertEquals(false, r.backend.sends.single().second)
        assertEquals(listOf(uiText(R.string.report_sent)), r.shown.toList())
    }

    @Test
    fun `success closes the sheet and names the mute only when it held`() = runTest {
        val muted = rig()
        muted.controller.pick(ReportReason.SPAM)
        muted.controller.send(); runCurrent()
        assertEquals(1, muted.backend.closed)
        assertEquals(listOf(uiText(R.string.report_sent_muted)), muted.shown.toList())

        // asked for, but the mute list refused it: the message does not claim it
        val refused = rig(FakeBackend().apply { outcome = { ReportOutcome.Sent(muted = false) } })
        refused.controller.pick(ReportReason.SPAM)
        refused.controller.send(); runCurrent()
        assertEquals(listOf(uiText(R.string.report_sent)), refused.shown.toList())
    }

    @Test
    fun `while sending the sheet shows it and its choices are locked, a second Send sends nothing`() = runTest {
        val r = rig(FakeBackend().apply { gate = CompletableDeferred() })
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        assertTrue(r.state.sending)
        assertFalse(r.state.canSend)
        r.controller.send(); runCurrent()
        r.controller.pick(ReportReason.OTHER)
        r.controller.comment("changed")
        r.controller.setAlsoMute(false)
        assertEquals(ReportReason.SPAM, r.state.reason)
        assertEquals("", r.state.comment)
        assertTrue(r.state.alsoMute)
        r.backend.gate!!.complete(Unit); runCurrent()
        assertEquals(1, r.backend.sends.size)
    }

    @Test
    fun `failure keeps the sheet with the reason, ready to try again`() = runTest {
        val reason = uiText(R.string.send_blocked_tor)
        val r = rig(FakeBackend().apply { outcome = { ReportOutcome.Failed(reason, muted = false) } })
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        assertEquals(reason, r.state.error)
        assertFalse(r.state.sending)
        assertTrue(r.state.canSend)
        assertEquals(0, r.backend.closed)
        assertTrue(r.shown.isEmpty())
        // a second try clears the old reason while it runs
        r.backend.outcome = { ReportOutcome.Sent(muted = it) }
        r.controller.send(); runCurrent()
        assertEquals(2, r.backend.sends.size)
        assertEquals(1, r.backend.closed)
    }

    @Test
    fun `a failed report whose mute held drops the tick and says the account is muted`() = runTest {
        val reason = uiText(R.string.error_send_failed)
        val r = rig(FakeBackend().apply { outcome = { ReportOutcome.Failed(reason, muted = it) } })
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        assertEquals(reason, r.state.error)
        assertTrue(r.state.muted)
        assertFalse(r.state.showMute)
        // the try again asks for no second mute, and the account stays named as muted
        r.controller.send(); runCurrent()
        assertEquals(listOf(true, false), r.backend.sends.map { it.second })
        assertTrue(r.state.muted)
        assertFalse(r.state.showMute)
    }

    @Test
    fun `a failed report whose mute did not hold keeps the tick and claims no mute`() = runTest {
        val reason = uiText(R.string.error_send_failed)
        val r = rig(FakeBackend().apply { outcome = { ReportOutcome.Failed(reason, muted = false) } })
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        assertEquals(reason, r.state.error)
        assertFalse(r.state.muted)
        assertTrue(r.state.showMute)
        assertTrue(r.state.alsoMute)
    }

    @Test
    fun `a target reported before offers the mute alone`() = runTest {
        val r = rig(FakeBackend(already = true))
        assertTrue(r.state.already)
        r.controller.pick(ReportReason.SPAM)
        assertFalse(r.state.canSend)
        r.controller.send(); runCurrent()
        assertTrue(r.backend.sends.isEmpty())
        r.controller.mute(); runCurrent()
        assertEquals(listOf(alice), r.backend.mutes.toList())
        assertEquals(1, r.backend.closed)
        assertEquals(listOf(uiText(R.string.report_muted)), r.shown.toList())
    }

    @Test
    fun `a refused mute of a reported target keeps the sheet with the reason`() = runTest {
        val reason = uiText(R.string.mute_read_only)
        val r = rig(FakeBackend(already = true).apply { muteFailure = reason })
        r.controller.mute(); runCurrent()
        assertEquals(reason, r.state.error)
        assertFalse(r.state.sending)
        assertEquals(0, r.backend.closed)
        assertTrue(r.shown.isEmpty())
        // not offered (muted already, read-only list): the mute does nothing
        val none = rig(FakeBackend(offers = false, already = true))
        none.controller.mute(); runCurrent()
        assertTrue(none.backend.mutes.isEmpty())
    }

    @Test
    fun `a sheet left while sending shows nothing later`() = runTest {
        val backend = FakeBackend().apply { gate = CompletableDeferred() }
        val r = rig(backend)
        r.controller.pick(ReportReason.SPAM)
        r.controller.send(); runCurrent()
        r.controller.cancel()
        assertEquals(1, backend.closed)
        backend.gate!!.complete(Unit); runCurrent()
        assertTrue(r.shown.isEmpty())
        assertEquals(1, backend.closed)
    }
}
