package com.monostr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.report.ReportBackend
import com.monostr.app.ui.report.ReportOutcome
import com.monostr.app.ui.report.ReportSheetContent
import com.monostr.app.ui.report.ReportSheetController
import com.monostr.app.ui.report.ReportTarget
import com.monostr.nostr.model.Report
import com.monostr.nostr.model.ReportReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Backlog 132: the report sheet's reasons, tick, sending, failure and the field above the keyboard. */
@RunWith(AndroidJUnit4::class)
class ReportSheetTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val target = ReportTarget("a".repeat(64), "1".repeat(64))

    @After fun stop() = scope.cancel()

    /** Records the sends; [gate] holds one, [outcome] answers it. */
    private class FakeBackend(val offers: Boolean = true, val already: Boolean = false) : ReportBackend {
        val sends = ArrayList<Report>()
        var gate: CompletableDeferred<Unit>? = null
        var outcome: ReportOutcome = ReportOutcome.Sent(muted = true)
        override fun offersMute(account: String) = offers
        override suspend fun alreadyReported(target: ReportTarget) = already
        override suspend fun send(report: Report, alsoMute: Boolean): ReportOutcome { sends += report; gate?.await(); return outcome }
        override suspend fun muteOnly(account: String): UiText? = null
        override fun close() {}
    }

    private fun show(backend: FakeBackend, height: androidx.compose.ui.unit.Dp? = null) {
        val controller = ReportSheetController(target, backend, scope, onDone = {}).also { it.start() }
        rule.setContent {
            MaterialTheme {
                val state by controller.state.collectAsStateWithLifecycle()
                Box(if (height != null) Modifier.height(height) else Modifier) {
                    state?.let { s ->
                        ReportSheetContent(s, controller::pick, controller::comment, controller::setAlsoMute, controller::send, controller::mute, controller::cancel)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun sendIsOffUntilAReasonIsPicked() {
        show(FakeBackend())
        rule.onNodeWithText(ctx.getString(R.string.report_title_note)).assertIsDisplayed()
        rule.onNodeWithTag("report-send").assertIsNotEnabled()
        rule.onNodeWithTag("report-reason-spam").performClick()
        rule.onNodeWithTag("report-send").assertIsEnabled()
        rule.onNodeWithTag("report-also-mute").assertIsDisplayed()
    }

    @Test
    fun theTickIsAbsentWhenMutingIsNotOffered() {
        show(FakeBackend(offers = false))
        rule.onNodeWithTag("report-also-mute").assertDoesNotExist()
    }

    @Test
    fun aDoubleTapOnSendSendsOnce() {
        val backend = FakeBackend().apply { gate = CompletableDeferred() }
        show(backend)
        rule.onNodeWithTag("report-reason-harassment").performClick()
        rule.onNodeWithTag("report-send").performTouchInput { doubleClick() }
        rule.onNodeWithTag("report-send").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("report-sending").assertIsDisplayed()
        backend.gate!!.complete(Unit)
        rule.waitForIdle()
        assertEquals(1, backend.sends.size)
    }

    @Test
    fun aFailureKeepsTheSheetWithTryAgain() {
        val backend = FakeBackend().apply { outcome = ReportOutcome.Failed(uiText(R.string.send_blocked_tor), muted = false) }
        show(backend)
        rule.onNodeWithTag("report-reason-other").performClick()
        rule.onNodeWithTag("report-send").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("report-error").assertTextContains(ctx.getString(R.string.report_failed), substring = true)
        rule.onNodeWithTag("report-error").assertTextContains(ctx.getString(R.string.send_blocked_tor), substring = true)
        rule.onNodeWithTag("report-send").assertTextContains(ctx.getString(R.string.report_retry)).assertIsEnabled()
    }

    @Test
    fun aTargetReportedBeforeOffersTheMuteAlone() {
        show(FakeBackend(already = true))
        rule.onNodeWithText(ctx.getString(R.string.report_already)).assertIsDisplayed()
        rule.onNodeWithTag("report-send").assertDoesNotExist()
        rule.onNodeWithTag("report-reason-spam").assertDoesNotExist()
        rule.onNodeWithTag("report-mute").assertIsDisplayed().assertIsEnabled()
            .assertTextContains(ctx.getString(R.string.report_mute))
    }

    @Test
    fun aFailedReportWhoseMuteHeldSaysSoAndDropsTheTick() {
        val backend = FakeBackend().apply { outcome = ReportOutcome.Failed(uiText(R.string.send_blocked_tor), muted = true) }
        show(backend)
        rule.onNodeWithTag("report-also-mute").assertIsDisplayed()
        rule.onNodeWithTag("report-reason-spam").performClick()
        rule.onNodeWithTag("report-send").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("report-error").assertTextContains(ctx.getString(R.string.report_failed), substring = true)
        rule.onNodeWithTag("report-muted").assertIsDisplayed().assertTextContains(ctx.getString(R.string.report_muted))
        rule.onNodeWithTag("report-also-mute").assertDoesNotExist()
    }

    @Test
    fun theFieldStaysVisibleWithTheKeyboardOpen() {
        // about the room a small phone leaves above an open keyboard
        show(FakeBackend(), height = 320.dp)
        rule.onNodeWithTag("report-comment").performClick()
        rule.onNodeWithTag("report-comment").performTextInput("spam bot")
        rule.waitForIdle()
        rule.onNodeWithTag("report-comment").assertIsDisplayed().assertTextContains("8/${Report.MAX_COMMENT}", substring = true)
    }
}
