package com.monostr.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.data.MentionSettingsStore
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.app.session.SessionState
import com.monostr.app.ui.common.UiText
import com.monostr.app.work.AccountNotifications
import com.monostr.app.work.MentionCheckDeps
import com.monostr.app.work.MentionNotification
import com.monostr.app.work.MentionNotifier
import com.monostr.app.work.OpenToken
import com.monostr.app.work.checkMentions
import com.monostr.nostr.LocalSigner
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Contact
import rust.nostr.sdk.Event
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Metadata

/**
 * Backlog 138 on a device: the background check's reply and mention part posts real notifications (hidden sender and text by
 * default), a tap opens the note's thread in the account it belongs to, the exported activity refuses forged or malformed
 * targets, and the notifications go when the Notifications tab opens or the account is removed. The check is called directly
 * ([checkMentions], real [MentionNotifier]); the relay is a [LoopbackRelay] that answers every request with nothing, so the
 * silent mute load counts as loaded (a relay answered: there is no list) and nothing leaves the emulator.
 */
@RunWith(AndroidJUnit4::class)
class MentionNotificationTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun grantNotifications() {
            if (Build.VERSION.SDK_INT >= 33) {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        private const val OTHER_CHANNEL = "mention-test-other"
    }

    @get:Rule val rule = createEmptyComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private val settings: MentionSettingsStore get() = EntryPointAccessors.fromApplication(ctx, MentionCheckDeps::class.java).mentionSettings()
    private val manager get() = ctx.getSystemService(NotificationManager::class.java)
    private fun has(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun active(): String? = (entry.session().state.value as? SessionState.Active)?.ready?.pubkey

    private val me = Keys.generate()
    private val pk get() = me.publicKey().toHex()
    private lateinit var relay: LoopbackRelay

    @Before fun loggedIn() {
        manager.cancelAll()
        MainActivity.pendingOpen.value = null
        relay = LoopbackRelay()
        runBlocking {
            runCatching { entry.session().logout() }
            entry.session().loginLocal(LocalSigner(me.secretKey().toHex()))
            entry.session().applyRelays(listOf(relay.url))
        }
    }

    @After fun out() {
        runBlocking { runCatching { entry.session().logout() } }
        manager.cancelAll()
        MainActivity.pendingOpen.value = null
        relay.close()
    }

    // ---- setup and the check ----

    private fun now() = System.currentTimeMillis() / 1000

    /**
     * What a run needs to be ready: the own follow list stored (following [followed]), the own note the replies answer, a floor
     * an hour back (a login set it to now) and no notified ids yet. Returns the own note.
     */
    private fun prepare(owner: Keys, vararg followed: Keys): Event {
        val ready = entry.session().requireReady()
        val mine = EventBuilder.textNote("my question ${System.nanoTime()}").signWithKeys(owner)
        runBlocking {
            ready.engine.save(EventBuilder.contactList(followed.map { Contact(it.publicKey(), null, null) }).signWithKeys(owner))
            ready.engine.save(mine)
            // the login set the floor to now; setMarks never moves it back, the plain setter does
            settings.setFloor(now() - 3_600)
        }
        return mine
    }

    private fun replyTo(note: Event, from: Keys, text: String = "the answer ${System.nanoTime()}"): Event {
        val reply = EventBuilder.textNoteReply(text, note, null, null).signWithKeys(from)
        runBlocking { entry.session().requireReady().engine.save(reply) }
        return reply
    }

    /** One run of the reply and mention part as the worker makes it (the tip part fetched nothing: it asks the relay itself). */
    private fun check(posted: MutableList<MentionNotification>? = null): Boolean = runBlocking {
        val ready = entry.session().requireReady()
        val notifier = MentionNotifier(ctx)
        checkMentions(ctx, entry.session(), ready, settings, readAt = { 0L }, powBits = { 0 }, refreshed = false) { account, n ->
            posted?.add(n)
            notifier.show(account, n)
        }
    }

    private fun mentions(account: String = pk): List<StatusBarNotification> =
        manager.activeNotifications.filter { it.tag == AccountNotifications.mentionTag(account) }

    /** The system posts and cancels on its own thread: what [manager] lists follows a moment later. */
    private fun eventually(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("not within 5 s: $what")
            Thread.sleep(100)
        }
    }

    private fun title(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun text(n: StatusBarNotification) = n.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun id8(e: Event) = e.id().toHex().take(8)

    private fun waitForFeed() {
        rule.waitUntil(60_000) { has("fab-compose") || has("setup-skip") }
        if (has("setup-skip")) {
            rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(15_000) { has("fab-compose") }
        }
    }

    // ---- posting and the tap ----

    @Test
    fun aReplyFromAFollowedAccountIsPostedHiddenAndOpensItsThread() {
        val alice = Keys.generate()
        val mine = prepare(me, alice)
        val reply = replyTo(mine, alice)
        assertTrue("the run asks for no retry", check())
        eventually("one notification posted") { mentions().isNotEmpty() }
        val posted = mentions()
        assertEquals("one notification for the one reply: $posted", 1, posted.size)
        val n = posted.single()
        assertEquals(ctx.getString(R.string.notif_mention_new_reply), title(n))
        assertEquals(ctx.getString(R.string.notif_dm_tap), text(n))
        // a second run notifies nothing again (the same notification id would only replace it, so the run's posts are counted)
        val again = mutableListOf<MentionNotification>()
        assertTrue(check(again))
        assertEquals("not posted again", emptyList<MentionNotification>(), again)
        assertEquals(1, mentions().size)

        ActivityScenario.launch(MainActivity::class.java).use {
            waitForFeed()
            n.notification.contentIntent.send()
            rule.waitUntil(30_000) { has("thread-list") && has("note-time-${id8(reply)}") }
            assertNull("the target was consumed", MainActivity.pendingOpen.value)
        }
    }

    @Test
    fun aStrangerIsSilentByDefaultAndPostedUnderEveryone() {
        val stranger = Keys.generate()
        val mine = prepare(me, Keys.generate())
        replyTo(mine, stranger)
        val silent = mutableListOf<MentionNotification>()
        assertTrue(check(silent))
        assertEquals("«People you follow» is the default: a stranger is silent", emptyList<MentionNotification>(), silent)
        assertEquals(0, mentions().size)
        runBlocking { settings.setMode(MentionNotifyMode.EVERYONE) }
        assertTrue(check())
        eventually("posted under «Everyone»") { mentions().isNotEmpty() }
        val n = mentions().single()
        assertEquals(ctx.getString(R.string.notif_mention_new_reply), title(n))
        assertEquals(ctx.getString(R.string.notif_dm_tap), text(n))
    }

    @Test
    fun withBothSwitchesOnTheNameAndTheTextShow() {
        val alice = Keys.generate()
        val mine = prepare(me, alice)
        runBlocking {
            entry.session().requireReady().engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-n"}""")).signWithKeys(alice))
            settings.setShowSender(true)
            settings.setShowText(true)
        }
        replyTo(mine, alice, "the answer is 42")
        assertTrue(check())
        eventually("posted") { mentions().isNotEmpty() }
        val n = mentions().single()
        assertEquals(ctx.getString(R.string.notif_mention_replied, "alice-n"), title(n))
        assertEquals("the answer is 42", text(n))
    }

    // ---- when they go ----

    @Test
    fun openingTheNotificationsScreenCancelsThem() {
        val alice = Keys.generate()
        replyTo(prepare(me, alice), alice)
        assertTrue(check())
        eventually("posted") { mentions().size == 1 }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForFeed()
            assertEquals("the feed alone leaves it", 1, mentions().size)
            rule.onNodeWithTag("tab-notifications").performClick()
            rule.waitUntil(30_000) { has("notifications-refresh") }
            rule.waitUntil(10_000) { mentions().isEmpty() }
        }
    }

    @Test
    fun returningToTheNotificationsScreenCancelsThem() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForFeed()
            rule.onNodeWithTag("tab-notifications").performClick()
            rule.waitUntil(30_000) { has("notifications-refresh") }
            // a run while the screen stays in the back stack posts one; the screen was entered before it
            scenario.moveToState(Lifecycle.State.CREATED)
            MentionNotifier(ctx).show(pk, MentionNotification("1".repeat(64), UiText.Res(R.string.notif_mention_new_reply), UiText.Res(R.string.notif_dm_tap), 1))
            eventually("posted") { mentions().size == 1 }
            scenario.moveToState(Lifecycle.State.RESUMED)
            rule.waitUntil(10_000) { mentions().isEmpty() }
        }
    }

    @Test
    fun removingTheAccountCancelsThem() {
        val alice = Keys.generate()
        replyTo(prepare(me, alice), alice)
        assertTrue(check())
        eventually("posted") { mentions().size == 1 }
        // another account's mention stays
        val other = Keys.generate().publicKey().toHex()
        MentionNotifier(ctx).show(other, MentionNotification("a".repeat(64), UiText.Plain("other"), UiText.Plain("other"), 7))
        eventually("the other account's posted") { mentions(other).size == 1 }
        runBlocking { entry.session().removeAccount(pk) }
        eventually("the removed account's gone") { mentions().isEmpty() }
        Thread.sleep(1_000)
        assertEquals(1, mentions(other).size)
    }

    /** Review of the tap-target task: [AccountNotifications.cancelMentions] takes only that account's mentions. */
    @Test
    fun cancelMentionsLeavesOtherAccountsAndTheSameAccountsMessagesAndTips() {
        val other = Keys.generate().publicKey().toHex()
        val notifier = MentionNotifier(ctx)
        notifier.show(pk, MentionNotification("a".repeat(64), UiText.Plain("mine"), UiText.Plain("mine"), 1))
        notifier.show(other, MentionNotification("b".repeat(64), UiText.Plain("other"), UiText.Plain("other"), 1))
        manager.createNotificationChannel(NotificationChannel(OTHER_CHANNEL, "test", NotificationManager.IMPORTANCE_LOW))
        fun plain() = NotificationCompat.Builder(ctx, OTHER_CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle("x").build()
        manager.notify(AccountNotifications.dmTag(pk), 1, plain())
        manager.notify(AccountNotifications.tipTag(pk), 1, plain())
        // the system's own group summary (ranker_group, from four notifications of one app on) is not ours
        fun tags() = manager.activeNotifications.map { it.tag }.filter { it != null && it.contains('.') }.toSet()
        val all = setOf(AccountNotifications.mentionTag(pk), AccountNotifications.mentionTag(other), AccountNotifications.dmTag(pk), AccountNotifications.tipTag(pk))
        eventually("all four posted, ${tags()}") { tags() == all }

        AccountNotifications.cancelMentions(ctx, pk)
        eventually("the own mention gone") { AccountNotifications.mentionTag(pk) !in tags() }
        Thread.sleep(1_000)
        assertEquals(all - AccountNotifications.mentionTag(pk), tags())
    }

    // ---- the exported activity ----

    private fun withExtras(note: Any?, token: String?, account: String?): Intent {
        val intent = Intent(ctx, MainActivity::class.java)
        when (note) {
            null -> Unit
            is String -> intent.putExtra(MainActivity.EXTRA_OPEN_NOTE, note)
            is Int -> intent.putExtra(MainActivity.EXTRA_OPEN_NOTE, note)
            is ByteArray -> intent.putExtra(MainActivity.EXTRA_OPEN_NOTE, note)
            else -> error("unsupported $note")
        }
        if (token != null) intent.putExtra(MainActivity.EXTRA_OPEN_TOKEN, token)
        if (account != null) intent.putExtra(MainActivity.EXTRA_ACCOUNT, account)
        return intent
    }

    private val targetKeys = listOf(
        MainActivity.EXTRA_OPEN_NOTE, MainActivity.EXTRA_OPEN_NOTIFICATIONS, MainActivity.EXTRA_OPEN_DM,
        MainActivity.EXTRA_OPEN_MESSAGES, MainActivity.EXTRA_OPEN_TOKEN,
    )

    /** Launched with [intent]: the feed shows and stays (no thread, no Notifications tab), and no target extra is left on the intent. */
    private fun opensOnlyTheApp(label: String, intent: Intent) {
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitForFeed()
            // a target would be taken within a frame or two of the feed; give it time
            Thread.sleep(3_000)
            rule.waitForIdle()
            assertFalse("$label: no thread", has("thread-list"))
            assertFalse("$label: not the Notifications tab", has("notifications-refresh") || has("notifications-list"))
            assertTrue("$label: the feed stays", has("fab-compose"))
            var left: List<String> = emptyList()
            scenario.onActivity { activity -> left = targetKeys.filter { activity.intent.hasExtra(it) } }
            assertEquals("$label: extras left on the intent", emptyList<String>(), left)
            assertNull("$label: nothing pending", MainActivity.pendingOpen.value)
        }
    }

    @Test
    fun aForgedIntentOpensNothing() {
        val alice = Keys.generate()
        val reply = replyTo(prepare(me, alice), alice)
        val id = reply.id().toHex()
        opensOnlyTheApp("no token", withExtras(id, token = null, account = pk))
        opensOnlyTheApp("a wrong token", withExtras(id, token = "0".repeat(32), account = pk))
        opensOnlyTheApp("the right token, «zz» as id", withExtras("zz", token = OpenToken.get(ctx), account = pk))
    }

    /** Review of the tap-target task: a good token does not carry a malformed account or note id. */
    @Test
    fun aMalformedAccountOrNoteOpensOnlyTheApp() {
        val alice = Keys.generate()
        val id = replyTo(prepare(me, alice), alice).id().toHex()
        val token = OpenToken.get(ctx)
        opensOnlyTheApp("an uppercase account", withExtras(id, token, pk.uppercase()))
        opensOnlyTheApp("a short account", withExtras(id, token, pk.take(63)))
        opensOnlyTheApp("no account", withExtras(id, token, account = null))
        opensOnlyTheApp("an uppercase note id", withExtras(id.uppercase(), token, pk))
        opensOnlyTheApp("a 63-character note id", withExtras(id.take(63), token, pk))
        opensOnlyTheApp("a note id as an int", withExtras(42, token, pk))
        opensOnlyTheApp("a note id as bytes", withExtras(id.toByteArray(), token, pk))
    }

    /** Review of the tap-target task: only a boolean `true` opens the Notifications tab. */
    @Test
    fun aWronglyTypedNotificationsFlagOpensNothing() {
        val token = OpenToken.get(ctx)
        opensOnlyTheApp("«true» as a String", withExtras(null, token, pk).putExtra(MainActivity.EXTRA_OPEN_NOTIFICATIONS, "true"))
        opensOnlyTheApp("1 as an int", withExtras(null, token, pk).putExtra(MainActivity.EXTRA_OPEN_NOTIFICATIONS, 1))
        // the control: the same intent with a boolean opens the tab
        ActivityScenario.launch<MainActivity>(withExtras(null, token, pk).putExtra(MainActivity.EXTRA_OPEN_NOTIFICATIONS, true)).use {
            rule.waitUntil(60_000) { has("notifications-refresh") || has("setup-skip") }
            if (has("setup-skip")) rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(30_000) { has("notifications-refresh") }
        }
    }

    /** Review of the tap-target task: a recreated activity still holds its launch intent; the consumed target does not open again. */
    @Test
    fun aRecreationAfterAConsumedTargetDoesNotOpenItAgain() {
        val alice = Keys.generate()
        val reply = replyTo(prepare(me, alice), alice)
        val intent = withExtras(reply.id().toHex(), OpenToken.get(ctx), pk)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            rule.waitUntil(60_000) { has("thread-list") || has("setup-skip") }
            if (has("setup-skip")) rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(30_000) { has("thread-list") && has("note-time-${id8(reply)}") }
            androidx.test.espresso.Espresso.pressBack()
            waitForFeed()
            rule.waitUntil(10_000) { !has("thread-list") }
            scenario.recreate()
            waitForFeed()
            Thread.sleep(3_000)
            rule.waitForIdle()
            assertFalse("the thread does not open again", has("thread-list"))
            assertNull(MainActivity.pendingOpen.value)
        }
    }

    // ---- two accounts ----

    @Test
    fun aNotificationOfTheOtherAccountSwitchesFirst() {
        val alice = Keys.generate()
        val reply = replyTo(prepare(me, alice), alice)
        assertTrue(check())
        eventually("posted") { mentions().size == 1 }
        val n = mentions().single()

        // B signs in and runs; A's notification stays
        val keyB = Keys.generate()
        val pkB = keyB.publicKey().toHex()
        runBlocking {
            entry.session().loginLocal(LocalSigner(keyB.secretKey().toHex()))
            entry.session().applyRelays(listOf(relay.url))
        }
        assertEquals(pkB, active())
        assertEquals(1, mentions().size)

        ActivityScenario.launch(MainActivity::class.java).use {
            waitForFeed()
            n.notification.contentIntent.send()
            rule.waitUntil(30_000) { active() == pk }
            // the fresh activity of A opens the note's thread
            rule.waitUntil(60_000) { has("thread-list") && has("note-time-${id8(reply)}") || has("setup-skip") }
            if (has("setup-skip")) rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(30_000) { has("thread-list") && has("note-time-${id8(reply)}") }
            assertNull(MainActivity.pendingOpen.value)
        }
    }
}
