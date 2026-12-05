package com.monostr.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.app.ui.compose.ComposeController
import com.monostr.app.ui.compose.ComposeScreen
import com.monostr.app.ui.compose.ComposeViewModel
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.Note
import com.monostr.nostr.repo.NostrPublishRepository
import com.monostr.nostr.repo.ThreadRepository
import com.monostr.nostr.repo.ThreadView
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Keys
import java.io.File

/**
 * NIP-40 in the composer, on the device: the clock tool opens the sheet with its five rows and the hint, one tap picks a
 * lifetime and closes it; and a note sent with that lifetime is signed with the `expiration` tag. Nothing leaves the device: the
 * send runs on a private engine without relays, the sheet on the real composer without a send.
 */
@RunWith(AndroidJUnit4::class)
class ComposeExpirationDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()

    @After fun restore() { runBlocking { runCatching { entry.session().logout() } } }

    private fun reachFeed() {
        runBlocking { runCatching { entry.session().logout() } }
        rule.waitUntil(30_000) { nodes("login-secret").isNotEmpty() || nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        if (nodes("login-secret").isNotEmpty()) {
            rule.onNodeWithTag("login-secret").performTextInput(secret)
            rule.onNodeWithTag("login-secret-button").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(30_000) { nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        }
        if (nodes("setup-skip").isNotEmpty()) {
            rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
        }
        runBlocking { entry.drafts().expire(Keys.parse(secret).publicKey().toHex(), now = Long.MAX_VALUE) }
    }

    @Test
    fun theClockToolOpensTheSheetAndOneTapPicksAndClosesIt() {
        reachFeed()
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { ComposeScreen(onDone = {}) } } }
        val vm = ViewModelProvider(rule.activity)[ComposeViewModel::class.java]
        rule.waitUntil(15_000) { nodes("compose-expire").isNotEmpty() }
        assertNull(vm.controller.state.value.lifetime)
        assertTrue(nodes("compose-expire-sheet").isEmpty())
        // final review I4: no lifetime, no label
        assertTrue(nodes("compose-expire-value").isEmpty())

        rule.onNodeWithTag("compose-expire").performClick()
        rule.waitUntil(10_000) { nodes("compose-expire-sheet").isNotEmpty() }
        listOf("off", "3600", "86400", "604800", "2592000").forEach { assertEquals("row $it", 1, nodes("compose-expire-$it").size) }
        assertEquals(1, nodes("compose-expire-hint").size)

        rule.onNodeWithTag("compose-expire-86400").performClick()
        rule.waitUntil(10_000) { nodes("compose-expire-sheet").isEmpty() }
        assertEquals(86_400L, vm.controller.state.value.lifetime)
        // final review I4: the chosen lifetime is spelled out beside the clock, and said to TalkBack
        val day = ctx.getString(R.string.compose_expire_day)
        rule.onNodeWithTag("compose-expire-value").assertTextEquals(day)
        rule.onNodeWithContentDescription(ctx.getString(R.string.compose_expire_set, day)).assertExists()

        rule.onNodeWithTag("compose-expire").performClick()
        rule.waitUntil(10_000) { nodes("compose-expire-sheet").isNotEmpty() }
        rule.onNodeWithTag("compose-expire-off").performClick()
        rule.waitUntil(10_000) { nodes("compose-expire-sheet").isEmpty() }
        assertNull(vm.controller.state.value.lifetime)
        rule.waitUntil(5_000) { nodes("compose-expire-value").isEmpty() }
    }

    @Test
    fun aNoteSentWithALifetimeCarriesTheExpirationTag() = runBlocking {
        val me = Keys.generate()
        val dir = File(ctx.cacheDir, "expire-compose-${System.nanoTime()}").apply { mkdirs() }
        val engine = NostrEngine.create(dir.absolutePath, LocalSigner(me.secretKey().toHex()), emptyList())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val threads = object : ThreadRepository {
                override fun observe(noteId: String): Flow<ThreadView> = emptyFlow()
                override suspend fun note(id: String): Note? = null
            }
            val controller = ComposeController(null, threads, NostrPublishRepository(engine), scope)
            controller.setLifetime(86_400)
            val before = System.currentTimeMillis() / 1000
            controller.send("gone tomorrow")
            val end = System.currentTimeMillis() + 15_000
            // no relay: the signed event is stored for a resend, and the composer says so
            while (!controller.state.value.pendingResend && !controller.state.value.done && System.currentTimeMillis() < end) Thread.sleep(50)
            val event = engine.query(rust.nostr.sdk.Filter().kind(rust.nostr.sdk.Kind(1u)).author(me.publicKey())).single()
            val expiry = event.tags().toVec().map { it.asVec() }.single { it[0] == "expiration" }[1].toLong()
            assertTrue("expires a day after sending, was ${expiry - before}", expiry in before + 86_400..before + 86_400 + 30)
        } finally {
            scope.cancel()
            engine.close()
            dir.deleteRecursively()
        }
    }
}
