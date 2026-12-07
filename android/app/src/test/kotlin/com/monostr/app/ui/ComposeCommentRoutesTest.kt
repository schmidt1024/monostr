package com.monostr.app.ui

import com.monostr.app.ui.compose.ComposeController
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.AddressableRepository
import com.monostr.nostr.repo.NostrPublishRepository
import com.monostr.nostr.repo.ThreadRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Filter
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Tag
import java.nio.file.Path

/**
 * Backlog 135, task 3 fix round 3: an answer to a comment under an article is the same comment from every route. Opened
 * with `replyTo` (a thread, a notification) the composer finds the article by the comment's `A` tag and sends what the
 * article screen's route sends; a comment whose root did not load is asked for once more when the user sends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeCommentRoutesTest {
    @TempDir lateinit var dir: Path
    private val me = Keys.generate()
    private val writer = Keys.generate()
    private val commenter = Keys.generate()
    private val writerHex = writer.publicKey().toHex()
    private val ref = AddressRef(30023, writerHex, "my-post")
    private val article = AddressableEvent("e".repeat(64), 30023, writerHex, "my-post", 1000, listOf(listOf("d", "my-post"), listOf("title", "My post")), "body")
    private val commentEvent = EventBuilder(Kind(1111u), "nice").tags(listOf(
        listOf("A", ref.coordinate), listOf("E", article.id), listOf("K", "30023"), listOf("P", writerHex),
        listOf("a", ref.coordinate), listOf("e", article.id), listOf("k", "30023"), listOf("p", writerHex),
    ).map { Tag.parse(it) }).signWithKeys(commenter)
    private val comment: Note = NoteMapper.note(commentEvent)!!

    private class Addresses(var result: AddressResult) : AddressableRepository {
        var asked = 0
        override fun cached(ref: AddressRef, allowForeign: Boolean): AddressResult? = null
        override suspend fun get(ref: AddressRef, allowForeign: Boolean): AddressResult { asked++; return result }
        override suspend fun newest(ref: AddressRef, timeoutMs: Long): com.monostr.nostr.model.AddressableEvent? = null
    }

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    /** The tags of the user's one kind 1111 in [e] (no relay here: it is stored for a resend), waited for in real time. */
    private suspend fun sentComment(e: NostrEngine): List<List<String>> = withContext(Dispatchers.IO) {
        val filter = Filter().kind(Kind(1111u)).author(me.publicKey())
        val end = System.currentTimeMillis() + 10_000
        while (e.query(filter).isEmpty() && System.currentTimeMillis() < end) Thread.sleep(50)
        e.query(filter).single().tags().toVec().map { it.asVec() }
    }

    @Test
    fun `an answer opened by replyTo on an article comment is the comment the article screen sends`() = runTest {
        val threads: ThreadRepository = FakeThreads(emptyMap(), mapOf(comment.id to comment))
        assertEquals(ref.coordinate, comment.articleParent?.coordinate, "fixture: the comment names its article")
        val viaReplyTo = runBlocking { NostrEngine.create(dir.resolve("a").toString(), LocalSigner(me.secretKey().toHex()), emptyList()) }
        val a = ComposeController(comment.id, threads, NostrPublishRepository(viaReplyTo), eager(), addresses = Addresses(AddressResult.Found(article)))
        a.start(); advanceUntilIdle()
        a.send("thanks"); advanceUntilIdle()

        val viaArticle = runBlocking { NostrEngine.create(dir.resolve("b").toString(), LocalSigner(me.secretKey().toHex()), emptyList()) }
        val b = ComposeController(null, threads, NostrPublishRepository(viaArticle), eager(), articleRef = ref, commentParentId = comment.id, addresses = Addresses(AddressResult.Found(article)))
        b.start(); advanceUntilIdle()
        b.send("thanks"); advanceUntilIdle()

        val tagsA = sentComment(viaReplyTo)
        assertEquals(sentComment(viaArticle), tagsA)
        // the article is the root, the comment the parent
        val root = listOf(listOf("A", ref.coordinate), listOf("E", article.id), listOf("K", "30023"), listOf("P", writerHex))
        val parent = listOf(listOf("e", comment.id), listOf("k", "1111"), listOf("p", comment.author))
        assertTrue(tagsA.containsAll(root + parent), "$tagsA")
        viaReplyTo.close(); viaArticle.close()
    }

    @Test
    fun `the article screen's answer to a comment on a comment has the article as root and that comment as parent`() = runTest {
        val replier = Keys.generate()
        val nestedEvent = EventBuilder(Kind(1111u), "agreed").tags(listOf(
            listOf("A", ref.coordinate), listOf("E", article.id), listOf("K", "30023"), listOf("P", writerHex),
            listOf("e", comment.id), listOf("k", "1111"), listOf("p", comment.author),
        ).map { Tag.parse(it) }).signWithKeys(replier)
        val nested = NoteMapper.note(nestedEvent)!!
        assertEquals(null, nested.articleParent, "fixture: the second level names the article only as root")
        val engine = runBlocking { NostrEngine.create(dir.resolve("n").toString(), LocalSigner(me.secretKey().toHex()), emptyList()) }
        val threads: ThreadRepository = FakeThreads(emptyMap(), mapOf(comment.id to comment, nested.id to nested))
        val c = ComposeController(null, threads, NostrPublishRepository(engine), eager(), articleRef = ref, commentParentId = nested.id, addresses = Addresses(AddressResult.Found(article)))
        c.start(); advanceUntilIdle()
        c.send("me too"); advanceUntilIdle()
        assertEquals(
            listOf(
                listOf("A", ref.coordinate), listOf("E", article.id), listOf("K", "30023"), listOf("P", writerHex),
                listOf("e", nested.id), listOf("k", "1111"), listOf("p", nested.author),
            ),
            sentComment(engine).filter { it[0] in setOf("A", "E", "K", "P", "a", "e", "k", "p") },
        )
        engine.close()
    }

    @Test
    fun `an article comment whose article loads only on the second try is sent then`() = runTest {
        val publish = FakePublish()
        val addresses = Addresses(AddressResult.Missing)
        val c = ComposeController(comment.id, FakeThreads(emptyMap(), mapOf(comment.id to comment)), publish, eager(), addresses = addresses)
        c.start(); advanceUntilIdle()
        addresses.result = AddressResult.Found(article)
        c.send("thanks"); advanceUntilIdle()
        assertEquals(listOf("comment:eeee:${comment.id.take(4)}:thanks"), publish.calls)
    }

    @Test
    fun `a poll comment whose poll loads only on the second try is sent then`() = runTest {
        val poll = Note(
            "a".repeat(64), writerHex, "Lunch?", 1000, 1068, null, null, null, emptyList(),
            poll = com.monostr.nostr.model.Poll(listOf(com.monostr.nostr.model.PollOption("a", "Yes"), com.monostr.nostr.model.PollOption("b", "No")), false, null, emptyList()),
        )
        val underPoll = Note("c".repeat(64), "d".repeat(64), "hm", 2000, 1111, null, poll.id, null, emptyList(), commentRootId = poll.id, commentRootKind = 1068)
        val known = HashMap(mapOf(underPoll.id to underPoll))
        val threads = object : ThreadRepository by FakeThreads(emptyMap(), emptyMap()) {
            override suspend fun note(id: String): Note? = known[id]
        }
        val publish = FakePublish()
        val c = ComposeController(underPoll.id, threads, publish, eager())
        c.start(); advanceUntilIdle()
        known[poll.id] = poll
        c.send("thanks"); advanceUntilIdle()
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
    }
}
