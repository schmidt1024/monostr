package com.monostr.app.ui

import com.monostr.app.data.Draft
import com.monostr.app.data.DraftTargets
import com.monostr.app.ui.compose.ComposeController
import com.monostr.nostr.PublishResult
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.PollVote
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.AddressableRepository
import com.monostr.nostr.repo.PollRepository
import com.monostr.nostr.repo.ThreadRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** NIP-40 in the composer: the lifetime a note gets is chosen per note, never remembered, and kept only by the draft of its target. */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeExpirationTest {
    private val me = "e".repeat(64)
    private val parent = Note("b".repeat(64), "c".repeat(64), "hi", 1000, 1, null, null, null, emptyList())

    private class FakePolls : PollRepository {
        val lifetimes = ArrayList<Long?>()
        override suspend fun votes(poll: Note): List<PollVote> = emptyList()
        override suspend fun vote(poll: Note, optionIds: List<String>) = error("not used")
        override suspend fun create(text: String, choices: List<String>, endsAt: Long, multiple: Boolean, noPreview: Boolean, lifetime: Long?): PublishResult {
            lifetimes += lifetime
            return PublishResult("p".repeat(64), 1068, listOf("wss://r"), emptyMap())
        }
    }

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `the default is no lifetime and a note sends none`() = runTest {
        val publish = FakePublish()
        val c = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        assertNull(c.state.value.lifetime)
        c.send("hello"); advanceUntilIdle()
        assertEquals(listOf<Long?>(null), publish.lifetimes)
    }

    @Test
    fun `a chosen lifetime goes with a new note`() = runTest {
        val publish = FakePublish()
        val c = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        c.setLifetime(86_400)
        assertEquals(86_400L, c.state.value.lifetime)
        c.send("hello"); advanceUntilIdle()
        assertEquals(listOf<Long?>(86_400L), publish.lifetimes)
    }

    @Test
    fun `it goes with a reply and a quote`() = runTest {
        val publish = FakePublish()
        val threads = FakeThreads(emptyMap(), mapOf(parent.id to parent))
        val r = ComposeController(parent.id, threads, publish, eager())
        r.start(); advanceUntilIdle()
        r.setLifetime(3_600); r.send("answer"); advanceUntilIdle()
        val q = ComposeController(null, threads, publish, eager(), quoteId = parent.id)
        q.start(); advanceUntilIdle()
        q.setLifetime(604_800); q.send("look"); advanceUntilIdle()
        assertEquals(listOf("reply:bbbb:answer", "quote:bbbb:look"), publish.calls)
        assertEquals(listOf<Long?>(3_600L, 604_800L), publish.lifetimes)
    }

    @Test
    fun `it goes with every comment route`() = runTest {
        val author = "a".repeat(64)
        val ref = AddressRef(30023, author, "my-post")
        val event = AddressableEvent("d".repeat(64), 30023, author, "my-post", 1000, listOf(listOf("d", "my-post"), listOf("title", "T")), "body")
        val addresses = object : AddressableRepository {
            override fun cached(ref: AddressRef, allowForeign: Boolean): AddressResult? = AddressResult.Found(event)
            override suspend fun get(ref: AddressRef, allowForeign: Boolean): AddressResult = AddressResult.Found(event)
            override suspend fun newest(ref: AddressRef, timeoutMs: Long): com.monostr.nostr.model.AddressableEvent? = null
        }
        val publish = FakePublish()
        // under an article
        val onArticle = ComposeController(null, FakeThreads(emptyMap()), publish, eager(), articleRef = ref, addresses = addresses)
        onArticle.start(); advanceUntilIdle()
        onArticle.setLifetime(3_600); onArticle.send("one"); advanceUntilIdle()
        // an answer to a poll
        val poll = Note(
            "a".repeat(64), author, "Lunch?", 1000, 1068, null, null, null, emptyList(),
            poll = com.monostr.nostr.model.Poll(listOf(com.monostr.nostr.model.PollOption("a", "Yes"), com.monostr.nostr.model.PollOption("b", "No")), false, null, emptyList()),
        )
        val toPoll = ComposeController(poll.id, FakeThreads(emptyMap(), mapOf(poll.id to poll)), publish, eager())
        toPoll.start(); advanceUntilIdle()
        toPoll.setLifetime(86_400); toPoll.send("two"); advanceUntilIdle()
        // an answer to a comment under a poll (root found by the comment's tags)
        val underPoll = Note("c".repeat(64), "d".repeat(64), "hm", 2000, 1111, null, poll.id, null, emptyList(), commentRootId = poll.id, commentRootKind = 1068)
        val threads: ThreadRepository = object : ThreadRepository by FakeThreads(emptyMap(), emptyMap()) {
            override suspend fun note(id: String): Note? = mapOf(underPoll.id to underPoll, poll.id to poll)[id]
        }
        val toComment = ComposeController(underPoll.id, threads, publish, eager())
        toComment.start(); advanceUntilIdle()
        toComment.setLifetime(604_800); toComment.send("three"); advanceUntilIdle()
        assertEquals(3, publish.calls.size, publish.calls.toString())
        assertTrue(publish.calls.all { it.startsWith("comment:") })
        assertEquals(listOf<Long?>(3_600L, 86_400L, 604_800L), publish.lifetimes)
    }

    @Test
    fun `it goes with a poll`() = runTest {
        val polls = FakePolls()
        val c = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager(), polls = polls)
        c.addPoll(); c.setChoice(0, "a"); c.setChoice(1, "b")
        c.setLifetime(2_592_000)
        c.send("Which?"); advanceUntilIdle()
        assertEquals(listOf<Long?>(2_592_000L), polls.lifetimes)
    }

    @Test
    fun `the next composer starts without a lifetime`() = runTest {
        val publish = FakePublish()
        val first = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        first.setLifetime(3_600); first.send("one"); advanceUntilIdle()
        val second = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        assertNull(second.state.value.lifetime)
        second.send("two"); advanceUntilIdle()
        assertEquals(listOf<Long?>(3_600L, null), publish.lifetimes)
    }

    @Test
    fun `a value that is no choice leaves none`() = runTest {
        val c = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager())
        c.setLifetime(12_345)
        assertNull(c.state.value.lifetime)
        c.setLifetime(3_600); c.setLifetime(0)
        assertNull(c.state.value.lifetime)
        c.setLifetime(3_600); c.setLifetime(null)
        assertNull(c.state.value.lifetime)
    }

    @Test
    fun `the draft keeps the lifetime and a reopened composer has it`() = runTest {
        val drafts = FakeDraftStore()
        val c = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager(), drafts = drafts, account = me, background = eager(), now = { 5_000L })
        c.start(); advanceUntilIdle()
        c.onTextChange("half", 4)
        c.setLifetime(3_600)
        c.saveDraftNow(); advanceUntilIdle()
        assertEquals(3_600L, drafts.stored(me, DraftTargets.NOTE)!!.lifetime)

        val again = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager(), drafts = drafts, account = me, background = eager(), now = { 6_000L })
        again.start(); advanceUntilIdle()
        assertEquals(3_600L, again.state.value.lifetime)
        assertEquals("half", again.state.value.restoredText)
    }

    @Test
    fun `a lifetime alone is no draft, an unknown stored one restores none`() = runTest {
        assertTrue(Draft("", lifetime = 3_600, updatedAt = 1).isEmpty)
        val drafts = FakeDraftStore().apply { put(me, DraftTargets.NOTE, Draft("text", lifetime = 12_345, updatedAt = 4_000)) }
        val c = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager(), drafts = drafts, account = me, background = eager(), now = { 5_000L })
        c.start(); advanceUntilIdle()
        assertEquals("text", c.state.value.restoredText)
        assertNull(c.state.value.lifetime)
    }

    @Test
    fun `final review M1, a choice made before the draft is read wins, also Off`() = runTest {
        val drafts = FakeDraftStore().apply {
            put(me, DraftTargets.NOTE, Draft("text", lifetime = 3_600, updatedAt = 4_000))
            loadGate = kotlinx.coroutines.CompletableDeferred()
        }
        val c = ComposeController(null, FakeThreads(emptyMap()), FakePublish(), eager(), drafts = drafts, account = me, background = eager(), now = { 5_000L })
        c.start(); advanceUntilIdle()
        c.setLifetime(null) // the user chose Off while the disk was still reading
        drafts.loadGate!!.complete(Unit); advanceUntilIdle()
        assertEquals("text", c.state.value.restoredText)
        assertNull(c.state.value.lifetime)
    }

    @Test
    fun `an old draft without the field reads as no lifetime`() {
        val draft = Json { ignoreUnknownKeys = true }.decodeFromString(Draft.serializer(), """{"text":"old","updatedAt":3}""")
        assertNull(draft.lifetime)
    }

    @Test
    fun `a pending resend sends the stored event and nothing else`() = runTest {
        val publish = FakePublish(relaysOk = false)
        val c = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        c.setLifetime(3_600)
        c.send("hello"); advanceUntilIdle()
        assertTrue(c.state.value.pendingResend)
        assertEquals(listOf<Long?>(3_600L), publish.lifetimes)
        c.setLifetime(86_400) // ignored: the signed event stays as it is
        assertEquals(3_600L, c.state.value.lifetime)
        publish.relaysOk = true
        c.send("hello"); advanceUntilIdle()
        assertEquals(2, publish.calls.size, publish.calls.toString())
        assertTrue(publish.calls[1].startsWith("resend:"))
        assertEquals(listOf<Long?>(3_600L), publish.lifetimes)
    }

    @Test
    fun `the lifetime cannot change while sending`() = runTest {
        val publish = FakePublish().apply { gate = kotlinx.coroutines.CompletableDeferred() }
        val c = ComposeController(null, FakeThreads(emptyMap()), publish, eager())
        c.setLifetime(3_600)
        c.send("hello")
        assertTrue(c.state.value.sending)
        c.setLifetime(86_400)
        assertEquals(3_600L, c.state.value.lifetime)
        publish.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf<Long?>(3_600L), publish.lifetimes)
    }
}
