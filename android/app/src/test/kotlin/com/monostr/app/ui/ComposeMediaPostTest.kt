package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.ui.common.uiText
import com.monostr.nostr.model.Note
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Backlog 135: the composer answers a picture or video post (and a comment under one) with a NIP-22 comment of the post as
 * it loaded; a root that does not load, loads as another kind or was withdrawn is refused, never answered with a kind 1.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeMediaPostTest {
    private val writer = "c".repeat(64)
    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `the composer answers a picture or video post with a comment and quotes it with a quote`() = runTest {
        for (kind in listOf(20, 21, 22)) {
            val pic = Note("8".repeat(64), writer, "view", 1000, kind, null, null, null, emptyList())
            val publish = FakePublish()
            val threads = FakeThreads(emptyMap(), mapOf(pic.id to pic))
            val reply = com.monostr.app.ui.compose.ComposeController(pic.id, threads, publish, eager())
            reply.start(); advanceUntilIdle()
            reply.send("hi"); advanceUntilIdle()
            assertEquals(listOf("comment:8888:-:hi"), publish.calls, "kind $kind")
            val quote = com.monostr.app.ui.compose.ComposeController(null, threads, publish, eager(), quoteId = pic.id)
            quote.start(); advanceUntilIdle()
            quote.send("look"); advanceUntilIdle()
            assertEquals(listOf("comment:8888:-:hi", "quote:8888:look"), publish.calls, "kind $kind")
            assertEquals(null, quote.state.value.error)
        }
    }

    @Test
    fun `an answer to a comment under a picture post is a comment of the post, from the thread or a notification alike`() = runTest {
        // a 1111 from another client under a kind 20, Reply on it: the post loads and is the root, the comment the parent
        val pic = Note("a".repeat(64), writer, "view", 1000, 20, null, null, null, emptyList())
        val comment = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, pic.id, null, emptyList(), commentRootId = pic.id, commentRootKind = 20, commentRootAuthor = writer)
        val publish = FakePublish()
        val c = com.monostr.app.ui.compose.ComposeController(comment.id, FakeThreads(emptyMap(), mapOf(pic.id to pic, comment.id to comment)), publish, eager())
        c.start(); advanceUntilIdle()
        c.send("thanks"); advanceUntilIdle()
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
        assertEquals(pic, publish.lastCommentRoot)
    }

    @Test
    fun `with the video post not loaded the comment's own tags give the root, never a kind 1`() = runTest {
        val postId = "a".repeat(64)
        val comment = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, postId, null, emptyList(), commentRootId = postId, commentRootKind = 22, commentRootAuthor = writer)
        val publish = FakePublish()
        val c = com.monostr.app.ui.compose.ComposeController(comment.id, FakeThreads(emptyMap(), mapOf(comment.id to comment)), publish, eager())
        c.start(); advanceUntilIdle()
        c.send("thanks"); advanceUntilIdle()
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
        val root = publish.lastCommentRoot!!
        assertEquals(Triple(postId, 22, writer), Triple(root.id, root.kind, root.author))
    }

    @Test
    fun `a comment whose post does not load and that names no root author is not answered, the text stays`() = runTest {
        val postId = "a".repeat(64)
        val comment = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, postId, null, emptyList(), commentRootId = postId, commentRootKind = 21)
        val publish = FakePublish()
        val c = com.monostr.app.ui.compose.ComposeController(comment.id, FakeThreads(emptyMap(), mapOf(comment.id to comment)), publish, eager())
        c.start(); advanceUntilIdle()
        c.send("thanks"); advanceUntilIdle()
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
        assertTrue(!c.state.value.sending && !c.state.value.done)
    }

    private val forger = "f".repeat(64)
    private fun TestScope.answer(comment: Note, threads: com.monostr.nostr.repo.ThreadRepository, publish: FakePublish): com.monostr.app.ui.compose.ComposeController {
        val c = com.monostr.app.ui.compose.ComposeController(comment.id, threads, publish, eager())
        c.start(); advanceUntilIdle()
        c.send("thanks"); advanceUntilIdle()
        return c
    }

    @Test
    fun `a comment claiming a picture post as root while that root loads as a kind 1 or a poll is not answered`() = runTest {
        // fix round 1: a stranger's 1111 with E = a kind 1 note (or a poll), K 20 and a P of its choice; the loaded root wins
        val plainNote = Note("a".repeat(64), writer, "hi", 1000, 1, null, null, null, emptyList())
        val poll = Note(
            "b".repeat(64), writer, "Lunch?", 1000, 1068, null, null, null, emptyList(),
            poll = com.monostr.nostr.model.Poll(listOf(com.monostr.nostr.model.PollOption("a", "Yes"), com.monostr.nostr.model.PollOption("b", "No")), false, null, emptyList()),
        )
        for (root in listOf(plainNote, poll)) {
            val forged = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, root.id, null, emptyList(), commentRootId = root.id, commentRootKind = 20, commentRootAuthor = forger)
            val publish = FakePublish()
            val c = answer(forged, FakeThreads(emptyMap(), mapOf(root.id to root, forged.id to forged)), publish)
            assertEquals(emptyList<String>(), publish.calls, "root kind ${root.kind}")
            assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
            assertTrue(!c.state.value.done)
        }
    }

    @Test
    fun `a loaded picture post gives the answer's root author, not the comment's P`() = runTest {
        val pic = Note("a".repeat(64), writer, "view", 1000, 20, null, null, null, emptyList())
        val comment = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, pic.id, null, emptyList(), commentRootId = pic.id, commentRootKind = 20, commentRootAuthor = forger)
        val publish = FakePublish()
        answer(comment, FakeThreads(emptyMap(), mapOf(pic.id to pic, comment.id to comment)), publish)
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
        assertEquals(writer, publish.lastCommentRoot!!.author)
    }

    @Test
    fun `a comment whose post its author withdrew is not answered`() = runTest {
        val postId = "a".repeat(64)
        val comment = Note("c".repeat(64), "d".repeat(64), "nice", 1100, 1111, null, postId, null, emptyList(), commentRootId = postId, commentRootKind = 20, commentRootAuthor = writer)
        val threads = object : com.monostr.nostr.repo.ThreadRepository by FakeThreads(emptyMap(), mapOf(comment.id to comment)) {
            override suspend fun withdrawn(id: String) = id == postId
        }
        val publish = FakePublish()
        val c = answer(comment, threads, publish)
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
        assertTrue(!c.state.value.done)
    }

    @Test
    fun `a kind 1068 whose options do not parse is still answered with a comment, never a kind 1 reply`() = runTest {
        val broken = Note("a".repeat(64), writer, "Lunch?", 1000, 1068, null, null, null, emptyList())
        val publish = FakePublish()
        val c = com.monostr.app.ui.compose.ComposeController(broken.id, FakeThreads(emptyMap(), mapOf(broken.id to broken)), publish, eager())
        c.start(); advanceUntilIdle()
        c.send("hm"); advanceUntilIdle()
        assertEquals(listOf("comment:aaaa:-:hm"), publish.calls)
    }
}
