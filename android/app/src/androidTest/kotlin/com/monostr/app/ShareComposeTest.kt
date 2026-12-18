package com.monostr.app

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.linkpreview.LinkPreview
import com.monostr.app.data.linkpreview.LinkPreviews
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.app.share.PendingShare
import com.monostr.app.share.SharedIntake
import com.monostr.app.share.SharedItem
import com.monostr.app.ui.compose.ComposeScreen
import com.monostr.app.ui.compose.ComposeViewModel
import com.monostr.app.ui.compose.ReceivedImages
import com.monostr.app.ui.media.LinkPreviewLoader
import com.monostr.app.ui.media.LocalLinkPreviewLoader
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaSettings
import com.monostr.nostr.repo.ListState
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Keys
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Share target: a share handed over in [SharedIntake.pending] shows up in the plain note composer as waiting tiles with one
 * «Upload», its text sits in the field, and the link preview is held back until the user edits the text.
 */
@RunWith(AndroidJUnit4::class)
class ShareComposeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()
    private val fetches = AtomicInteger()
    private var png: File? = null
    private var previewsDir: File? = null

    @Before fun clearPending() { SharedIntake.pending.value = null }

    @After fun restore() {
        SharedIntake.pending.value = null
        png?.delete()
        previewsDir?.deleteRecursively()
        runBlocking { runCatching { entry.session().logout() } }
    }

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

    private fun smallPng(): String {
        val dir = ReceivedImages.dir(ctx).also { it.mkdirs() }
        val file = File(dir, "share-test-${System.nanoTime()}.png").also { png = it }
        file.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        return ReceivedImages.source(file)
    }

    @Test
    fun anAttachedPictureStandsAboveTheQuotedNote() {
        reachFeed()
        // the composer reads the quoted note's id from its saved state, as the navigation route hands it over
        val extras = androidx.lifecycle.viewmodel.MutableCreationExtras(rule.activity.defaultViewModelCreationExtras).apply {
            set(androidx.lifecycle.DEFAULT_ARGS_KEY, android.os.Bundle().apply { putString("quote", "e".repeat(64)) })
        }
        val vm = ViewModelProvider(rule.activity.viewModelStore, rule.activity.defaultViewModelProviderFactory, extras)["quoting", ComposeViewModel::class.java]
        // a quote composer takes no shares itself: the waiting picture is handed to it directly, so nothing is uploaded
        vm.controller.offerShared(PendingShare(null, listOf(SharedItem(smallPng(), false)), false))
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalMediaSettings provides MediaSettings()) { MaterialTheme { ComposeScreen(onDone = {}, vm = vm) } }
            }
        }
        rule.waitUntil(15_000) { nodes("compose-attachment-waiting-0").isNotEmpty() && nodes("compose-quote").isNotEmpty() }
        val tile = nodes("compose-attachment-waiting-0").single().boundsInRoot
        val quote = nodes("compose-quote").single().boundsInRoot
        assertTrue("picture ends at ${tile.bottom}, quote starts at ${quote.top}", tile.bottom <= quote.top)
    }

    @Test
    fun aSharedPictureWaitsAndItsLinkIsHeldBackFromThePreviewUntilTheTextIsEdited() {
        reachFeed()
        val link = "https://example.org/a"
        SharedIntake.pending.value = PendingShare(link, listOf(SharedItem(smallPng(), false)), false)
        previewsDir = File(ctx.cacheDir, "share-lp-${System.nanoTime()}")
        val previews = LinkPreviews({ fetches.incrementAndGet(); LinkPreview(it, "Example title", null, false) }, previewsDir!!)
        val loader = LinkPreviewLoader(previews, MutableStateFlow(emptySet()), MutableStateFlow(ListState(loaded = true)))
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalMediaSettings provides MediaSettings(linkPreviews = true), LocalLinkPreviewLoader provides loader) {
                    MaterialTheme { ComposeScreen(onDone = {}) }
                }
            }
        }
        val vm = ViewModelProvider(rule.activity)[ComposeViewModel::class.java]

        rule.waitUntil(15_000) { nodes("compose-attachment-waiting-0").isNotEmpty() }
        assertTrue("a waiting picture has no play mark", nodes("compose-attachment-video-0").isEmpty())
        rule.waitUntil(5_000) { rule.onAllNodesWithText(link, substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(nodes("compose-upload-waiting").isNotEmpty())
        val disabled = hasTestTag("compose-send") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
        assertEquals("Post is off while a picture waits", 1, rule.onAllNodes(disabled).fetchSemanticsNodes().size)
        // longer than the preview's debounce: still nothing asked for, nothing shown
        Thread.sleep(2_000)
        rule.waitForIdle()
        assertTrue(nodes("compose-link-preview").isEmpty())
        assertEquals("no preview fetch before the user acted", 0, fetches.get())
        assertTrue(vm.controller.state.value.sharedTextHeld)

        rule.onNodeWithTag("compose-attachment-remove-0").performClick()
        rule.waitUntil(5_000) { nodes("compose-upload-waiting").isEmpty() }
        assertTrue(nodes("compose-attachment-waiting-0").isEmpty())
        Thread.sleep(2_000)
        rule.waitForIdle()
        assertTrue("the text is still the shared one: the card stays away", nodes("compose-link-preview").isEmpty())
        assertEquals(0, fetches.get())

        rule.onNodeWithTag("compose-text").performTextInput("!")
        rule.waitUntil(5_000) { !vm.controller.state.value.sharedTextHeld }
        assertFalse(vm.controller.state.value.sharedTextHeld)
        // the edit lets the preview go: now, and only now, it is fetched
        rule.waitUntil(10_000) { fetches.get() > 0 }
    }
}
