package com.monostr.app

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.monostr.app.data.MediaServer
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.app.session.SessionState
import com.monostr.app.share.ShareActivity
import com.monostr.app.share.ShareReader
import com.monostr.app.share.SharedIntake
import com.monostr.app.ui.compose.ReceivedImages
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Share target (spec 2026-12-03 «Receiving», «Into the composer»): a real share intent reaches [ShareActivity], which hands it
 * to the composer of the running account, or drops it at the login screen. Shares of files come from [ShareTestSender] in the
 * test APK, another uid, whose provider Monostr can read only through the share's grant.
 */
@RunWith(AndroidJUnit4::class)
class ShareTargetTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val me = Keys.parse(secret)
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testPackage get() = InstrumentationRegistry.getInstrumentation().context.packageName
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()
    private fun texts(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes()
    private fun tiles() = rule.onAllNodes(SemanticsMatcher("a tile") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("compose-attachment-") == true }).fetchSemanticsNodes()
    private val limit get() = ctx.getString(R.string.compose_attach_limit)
    private val unreadable get() = ctx.getString(R.string.compose_share_unreadable)

    private val server = MockWebServer()
    private val received get() = ReceivedImages.dir(ctx)
    private var own: File? = null

    private val puts = AtomicInteger()

    @Before fun setUp() {
        SharedIntake.pending.value = null
        SharedIntake.loginHint.value = false
        // a Blossom server that takes every upload; the shares must reach it only after «Upload»
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                "PUT" -> {
                    puts.incrementAndGet()
                    val bytes = request.body.readByteArray()
                    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                    val base = server.url("/").toString().trimEnd('/')
                    MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json")
                        .setBody("""{"url":"$base/$hash.jpg","sha256":"$hash","size":${bytes.size},"type":"image/jpeg","uploaded":1}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After fun tearDown() {
        ShareReader.limitMs = 8_000L
        MainActivity.pendingOpen.value = null
        SharedIntake.pending.value = null
        SharedIntake.loginHint.value = false
        own?.delete()
        runBlocking {
            runCatching { entry.uiSettings().setMediaServer(MediaServer.DEFAULT) }
            runCatching { entry.session().logout() }
        }
        runCatching { server.shutdown() }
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
        // the uploader is this server: it must hear nothing of a share before «Upload»
        runBlocking { entry.uiSettings().setMediaServer(server.url("/").toString().trimEnd('/')) }
        // drafts of earlier tests (left composers) must not show up here
        runBlocking { entry.drafts().expire(me.publicKey().toHex(), now = Long.MAX_VALUE) }
    }

    private fun fieldText(): String =
        rule.onNodeWithTag("compose-text").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /**
     * Runs [start] and waits until [ShareActivity] is destroyed and MainActivity resumed again: while the share's window is on
     * top the compose rule finds no hierarchy and fails at once instead of waiting.
     */
    private fun whileSharing(start: () -> Unit) {
        val gone = CountDownLatch(1)
        val watch = ActivityLifecycleCallback { activity, stage -> if (activity is ShareActivity && stage == Stage.DESTROYED) gone.countDown() }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watch)
        try {
            start()
            assertTrue("ShareActivity finished", gone.await(20, TimeUnit.SECONDS))
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watch)
        }
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            var resumed = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { it is MainActivity }
            }
            if (resumed) break
            Thread.sleep(100)
        }
        rule.waitForIdle()
    }

    /** Starts [ShareActivity] from Monostr's own uid, as any app may: it is exported. */
    private fun shareDirect(intent: Intent) = whileSharing {
        ctx.startActivity(intent.setClass(ctx, ShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun shareText(text: String) = shareDirect(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text))

    /** Another app shares its files [names] (of [ShareTestProvider]) with a read grant. */
    private fun shareFiles(type: String, vararg names: String) = whileSharing {
        val sender = Intent().setClassName(testPackage, ShareTestSender::class.java.name)
            .putStringArrayListExtra(ShareTestSender.EXTRA_NAMES, arrayListOf(*names))
            .putExtra(ShareTestSender.EXTRA_TYPE, type)
            .putExtra(ShareTestSender.EXTRA_TARGET, ctx.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(sender)
    }

    private fun waitForComposer() = rule.waitUntil(20_000) { nodes("compose-text").isNotEmpty() }

    @Test
    fun aTextShareOpensTheComposerWithTheText() {
        reachFeed()
        shareText("shared words https://example.org/x")
        waitForComposer()
        rule.waitUntil(10_000) { fieldText() == "shared words https://example.org/x" }
        assertTrue(tiles().isEmpty())
        assertNull(SharedIntake.pending.value)
    }

    /** Backlog 128: ✕ in a composer a share came into sends Monostr's task behind the sharing app; from the feed's button it does not. */
    @Test
    fun closingAShareComposerLeavesMonostrAndClosingAnOwnOneDoesNot() {
        reachFeed()
        rule.onNodeWithTag("fab-compose").performClick()
        waitForComposer()
        rule.onNodeWithTag("compose-close").performClick()
        rule.waitUntil(10_000) { nodes("fab-compose").isNotEmpty() }
        assertTrue(rule.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))

        shareText("shared words")
        waitForComposer()
        rule.waitUntil(10_000) { fieldText() == "shared words" }
        rule.onNodeWithTag("compose-close").performClick()
        val until = System.currentTimeMillis() + 10_000
        while (rule.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && System.currentTimeMillis() < until) Thread.sleep(100)
        assertFalse(rule.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
    }

    @Test
    fun aPictureShareOpensTheComposerWithOneWaitingTileAndAsksNoServer() {
        reachFeed()
        shareFiles("image/png", "pic.png")
        waitForComposer()
        rule.waitUntil(15_000) { nodes("compose-attachment-waiting-0").isNotEmpty() }
        assertTrue(nodes("compose-attachment-waiting-1").isEmpty())
        Thread.sleep(2_000)
        assertEquals("the media server heard nothing before «Upload»", 0, server.requestCount)
        assertTrue("still waiting", nodes("compose-upload-waiting").isNotEmpty())
    }

    /** Pixel round: a picture shared without a read grant cannot be read; that is said, not the limit. */
    @Test
    fun aPictureWithoutAReadGrantSaysItCouldNotBeRead() {
        reachFeed()
        // Monostr's own uid starts the share: the test provider gives it no bytes without a grant. A clip of its own keeps
        // startActivity from moving the stream into a clip with a read grant, which this uid may not give
        shareDirect(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, ShareTestProvider.uri("pic.png"))
            .also { it.clipData = android.content.ClipData.newPlainText(null, "") })
        waitForComposer()
        rule.waitUntil(10_000) { texts(unreadable).isNotEmpty() }
        assertTrue(texts(limit).isEmpty())
        assertTrue(tiles().isEmpty())
    }

    @Test
    fun aShareOfMonostrsOwnFilesAttachesNothingAndSaysSo() {
        reachFeed()
        val shared = File(ctx.cacheDir, "shared").also { it.mkdirs() }
        own = File(shared, "own-${System.nanoTime()}.png").also { f ->
            f.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val authority = "${ctx.packageName}.files"
        val uris = arrayListOf(
            Uri.parse("content://$authority/shared/${own!!.name}"),
            // the resolver reads «0@» as the user to ask: the same own provider behind another authority string
            Uri.parse("content://0@$authority/shared/${own!!.name}"),
            Uri.fromFile(own),
        )
        val before = received.list().orEmpty().toSet()
        shareDirect(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris))
        waitForComposer()
        rule.waitUntil(10_000) { texts(limit).isNotEmpty() }
        assertTrue(tiles().isEmpty())
        assertEquals("", fieldText())
        assertEquals("no copy of an own file", before, received.list().orEmpty().toSet())
    }

    @Test
    fun aHostileShareNeverCrashesAndAttachesNothing() {
        reachFeed()
        // a provider that throws when asked the type, and one that throws when opened
        shareFiles("image/*", "bad-type", "bad-open")
        waitForComposer()
        // neither could be read: that is said, not the limit
        rule.waitUntil(10_000) { texts(unreadable).isNotEmpty() }
        assertTrue(texts(limit).isEmpty())
        assertTrue(tiles().isEmpty())
        // extras of the wrong shape: each still opens Monostr, nothing is attached
        val hostile = listOf(
            Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, "content://sharetest.files/pic.png"),
            Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, 42),
            Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, Intent(Intent.ACTION_VIEW)),
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, 42),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putExtra(Intent.EXTRA_STREAM, ShareTestProvider.uri("pic.png")),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList((0 until 2_000).map { Uri.parse("content://nobody.here/$it") })),
            Intent(Intent.ACTION_SEND),
            Intent("com.example.WHATEVER"),
        )
        for (intent in hostile) {
            shareDirect(intent)
            rule.waitUntil(10_000) { SharedIntake.pending.value == null }
            Thread.sleep(500)
            rule.waitForIdle()
            assertTrue(tiles().isEmpty())
        }
        assertTrue("Monostr is still there", nodes("compose-text").isNotEmpty())
    }

    @Test
    fun aShareOverTheReplyComposerOpensAPlainOneAndBackReturnsToTheReply() {
        reachFeed()
        val ready = entry.session().requireReady()
        val note = EventBuilder.textNote("share reply target ${System.nanoTime()}").signWithKeys(me)
        runBlocking { ready.engine.save(note) }
        rule.onNodeWithTag("feed-profile").performClick()
        val reply = "note-reply-${note.id().toHex().take(8)}"
        rule.waitUntil(20_000) { nodes(reply).isNotEmpty() }
        rule.onNodeWithTag(reply).performClick()
        waitForComposer()
        rule.onNodeWithTag("compose-text").performTextInput("my reply")
        rule.waitUntil(5_000) { fieldText() == "my reply" }

        shareText("shared over a reply")
        rule.waitUntil(15_000) { fieldText().also { Log.i("ShareTargetTest", "plain field: [$it]") } == "shared over a reply" }
        // the first back would only close the keyboard
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
        rule.waitUntil(15_000) { nodes("compose-text").isNotEmpty() && fieldText().also { Log.i("ShareTargetTest", "reply field: [$it]") } == "my reply" }
    }

    @Test
    fun aShareWhileLoggedOutIsDroppedAndTheLoginScreenSaysSo() {
        runBlocking { runCatching { entry.session().logout() } }
        rule.waitUntil(30_000) { nodes("login-secret").isNotEmpty() }
        val before = received.list().orEmpty().toSet()
        shareFiles("image/png", "pic.png")
        rule.waitUntil(15_000) { texts(ctx.getString(R.string.login_share_hint)).isNotEmpty() }
        assertNull(SharedIntake.pending.value)
        assertTrue(entry.session().state.value is SessionState.LoggedOut)
        assertEquals("the copy is deleted", before, received.list().orEmpty().toSet())
    }

    @Test
    fun aShareJoinsTheDraftOfThePlainNote() {
        reachFeed()
        rule.onNodeWithTag("fab-compose").performClick()
        waitForComposer()
        rule.onNodeWithTag("compose-text").performTextInput("draft words")
        rule.waitUntil(5_000) { fieldText() == "draft words" }
        // the first back would only close the keyboard
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
        rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() && nodes("compose-text").isEmpty() }

        shareText("shared words")
        waitForComposer()
        rule.waitUntil(15_000) { fieldText().also { Log.i("ShareTargetTest", "draft field: [$it]") } == "draft words\nshared words" }
    }

    /**
     * Spec «Receiving», videos: the read grant ends with ShareActivity, so the intent that brings MainActivity forward hands it on.
     * The video's source must still be readable after ShareActivity is destroyed; without any grant it is not.
     */
    @Test
    fun aSharedVideoStaysReadableAfterTheShareActivityIsGone() {
        reachFeed()
        val video = ShareTestProvider.uri("video.mp4")
        try {
            ctx.contentResolver.openInputStream(video)?.close()
            fail("the test provider must not be readable without a grant")
        } catch (e: SecurityException) {
            // as with a gallery: only the share's grant opens it
        }
        // returns once ShareActivity is destroyed
        shareFiles("video/mp4", "video.mp4")
        waitForComposer()
        rule.waitUntil(15_000) { nodes("compose-attachment-waiting-0").isNotEmpty() }
        // a waiting video says it is a video: its play mark beside the «not uploaded» one
        assertTrue("play mark on the waiting video", nodes("compose-attachment-video-0").isNotEmpty())
        // the revocation of ShareActivity's own grant may follow its destruction a moment later
        Thread.sleep(2_000)
        val bytes = ctx.contentResolver.openInputStream(video)!!.use { it.readBytes() }
        assertEquals(ShareTestProvider.VIDEO_BYTES, bytes.size)
        assertNull(SharedIntake.pending.value)
    }

    /** Final review I1: a plain composer under a chat must not take the share unseen; it comes back to the top with it. */
    @Test
    fun aShareWhileAChatCoversThePlainComposerEndsInThatComposer() {
        reachFeed()
        rule.onNodeWithTag("fab-compose").performClick()
        waitForComposer()
        // a DM notification tap pushes a chat over the composer
        MainActivity.pendingOpen.value = com.monostr.app.work.PendingOpen(me.publicKey().toHex(), Keys.generate().publicKey().toHex(), messages = false)
        rule.waitUntil(15_000) { nodes("compose-text").isEmpty() }
        rule.waitForIdle()

        shareText("shared over a chat")
        rule.waitUntil(15_000) { nodes("compose-text").isNotEmpty() && fieldText().also { Log.i("ShareTargetTest", "field: [$it]") } == "shared over a chat" }
        assertNull(SharedIntake.pending.value)
        // exactly one composer: back leaves it for the feed, not for an empty second one or the chat
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        pressBackSayingFocus()
        rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
        assertTrue(nodes("compose-text").isEmpty())
    }

    /** Final review I3: another activity of the app on top of MainActivity; the share must not start a second MainActivity. */
    @Test
    fun aShareWhileAnotherActivityIsOnTopStartsNoSecondMainActivity() = shareUnderACover(reRoot = false)

    /**
     * The same with a task whose root intent is not the launcher's: an account switch (MainActivity.restartFresh) or a cold
     * start from a notification roots it with a plain intent to MainActivity.
     */
    @Test
    fun aShareUnderACoverOfATaskNotRootedByTheLauncherStartsNoSecondMainActivity() = shareUnderACover(reRoot = true)

    /** Rooted like a cold start from a DM or tip notification: a plain intent to MainActivity with its own data URI. */
    @Test
    fun aShareUnderACoverOfATaskRootedByANotificationStartsNoSecondMainActivity() = shareUnderACover(reRoot = true, data = "monostr-test:root")

    private fun shareUnderACover(reRoot: Boolean, data: String? = null) {
        reachFeed()
        val mains = java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.app.Activity, Boolean>())
        val resumed = java.util.concurrent.atomic.AtomicReference<android.app.Activity?>(rule.activity)
        val count = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.CREATED) synchronized(mains) { mains += activity }
            if (activity is MainActivity && stage == Stage.RESUMED) resumed.set(activity)
        }
        mains += rule.activity
        var cover: android.app.Activity? = null
        val covered = CountDownLatch(1)
        val watchCover = ActivityLifecycleCallback { activity, stage ->
            if (activity.javaClass == androidx.activity.ComponentActivity::class.java && stage == Stage.RESUMED) { cover = activity; covered.countDown() }
        }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(count)
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watchCover)
        try {
            if (reRoot) {
                val first = rule.activity
                val root = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                data?.let { root.data = Uri.parse(it) }
                ctx.startActivity(root)
                rule.waitUntil(20_000) { first.isDestroyed && resumed.get().let { it !== first && it?.isDestroyed == false } }
                rule.waitUntil(30_000) { nodes("fab-compose").isNotEmpty() }
                assertEquals("re-rooted: one MainActivity", 1, synchronized(mains) { mains.count { !it.isDestroyed } })
            }
            // the debug build's plain ComponentActivity (ui-test-manifest), in Monostr's task like the signer or a picker
            val main = resumed.get()!!
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                main.startActivity(Intent().setClassName(ctx.packageName, androidx.activity.ComponentActivity::class.java.name))
            }
            assertTrue("cover shown", covered.await(10, TimeUnit.SECONDS))
            val gone = CountDownLatch(1)
            val watch = ActivityLifecycleCallback { activity, stage -> if (activity is ShareActivity && stage == Stage.DESTROYED) gone.countDown() }
            ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watch)
            ctx.startActivity(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "shared under a cover")
                .setClass(ctx, ShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue("ShareActivity finished", gone.await(20, TimeUnit.SECONDS))
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watch)
            Thread.sleep(3_000)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals("one MainActivity", 1, synchronized(mains) { mains.count { !it.isDestroyed } })
            assertTrue("the cover is still on top", cover?.isFinishing == false)
            // the cover goes: the composer opens with the share
            InstrumentationRegistry.getInstrumentation().runOnMainSync { cover?.finish() }
            rule.waitUntil(20_000) { nodes("compose-text").isNotEmpty() && fieldText() == "shared under a cover" }
            assertEquals("still one MainActivity", 1, synchronized(mains) { mains.count { !it.isDestroyed } })
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(count)
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watchCover)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { cover?.takeIf { !it.isFinishing }?.finish() }
        }
    }

    /** Final review I2: a provider that blocks past the bound; Monostr opens all the same, says so, and keeps no late copy. */
    @Test
    fun aProviderThatBlocksPastTheBoundStillOpensMonostrAndLeavesNoCopy() {
        reachFeed()
        ShareReader.limitMs = 1_500L
        val before = received.list().orEmpty().toSet()
        val started = System.currentTimeMillis()
        shareFiles("image/png", "slow.png")
        assertTrue("opened within the bound, not after the provider", System.currentTimeMillis() - started < ShareTestProvider.SLOW_MS)
        waitForComposer()
        rule.waitUntil(10_000) { texts(unreadable).isNotEmpty() }
        assertTrue(tiles().isEmpty())
        // the provider answers late: what the read still copies then is released
        Thread.sleep(ShareTestProvider.SLOW_MS + 2_000)
        assertEquals("no copy left", before, received.list().orEmpty().toSet())
        assertTrue(tiles().isEmpty())
    }

    /** «Upload»: the media server hears nothing before the tap, one upload after it, and Post can go. */
    @Test
    fun uploadSendsTheWaitingPictureAndPostBecomesPossible() {
        reachFeed()
        shareFiles("image/png", "pic.png")
        waitForComposer()
        rule.waitUntil(15_000) { nodes("compose-attachment-waiting-0").isNotEmpty() }
        Thread.sleep(2_000)
        assertEquals("nothing before «Upload»", 0, server.requestCount)
        val disabled = hasTestTag("compose-send") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
        assertEquals(1, rule.onAllNodes(disabled).fetchSemanticsNodes().size)
        rule.onNodeWithTag("compose-upload-waiting").performClick()
        rule.waitUntil(20_000) { puts.get() == 1 && rule.onAllNodes(disabled).fetchSemanticsNodes().isEmpty() }
        assertTrue(nodes("compose-attachment-waiting-0").isEmpty())
        assertTrue(nodes("compose-send").isNotEmpty())
        Thread.sleep(1_000)
        assertEquals("one upload", 1, puts.get())
    }
}
