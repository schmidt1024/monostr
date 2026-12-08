package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.compose.ComposeController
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
 * Backlog 139: a comment (kind 1111) under a kind 1 note, as replies bridged from the Fediverse arrive, is answered with a
 * comment of that note as it loaded. A plain reply to the note stays a kind 1; a root that loads as something else or was
 * withdrawn is refused.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeCommentUnderNoteTest {
    private val writer = "c".repeat(64)
    private val stranger = "d".repeat(64)
    private val forger = "f".repeat(64)
    private val note = Note("a".repeat(64), writer, "hello", 1000, 1, null, null, null, emptyList())
    private fun bridged(rootAuthor: String? = writer, rootKind: Int = 1) =
        Note("c".repeat(64), stranger, "from afar", 1100, 1111, null, note.id, null, emptyList(), commentRootId = note.id, commentRootKind = rootKind, commentRootAuthor = rootAuthor)

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    private suspend fun TestScope.answer(target: Note, threads: com.monostr.nostr.repo.ThreadRepository, publish: FakePublish): ComposeController {
        val c = ComposeController(target.id, threads, publish, eager())
        c.start(); advanceUntilIdle()
        c.send("thanks"); advanceUntilIdle()
        return c
    }

    @Test
    fun `an answer to a comment under a note is a comment of the note as it loaded`() = runTest {
        val comment = bridged(rootAuthor = forger)
        val publish = FakePublish()
        val c = answer(comment, FakeThreads(emptyMap(), mapOf(note.id to note, comment.id to comment)), publish)
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
        // the loaded note, with its own author: never the comment's P
        assertEquals(note, publish.lastCommentRoot)
        assertEquals(null, c.state.value.error)
    }

    @Test
    fun `with the note not loaded the comment's own tags give the root`() = runTest {
        val comment = bridged()
        val publish = FakePublish()
        answer(comment, FakeThreads(emptyMap(), mapOf(comment.id to comment)), publish)
        assertEquals(listOf("comment:aaaa:cccc:thanks"), publish.calls)
        val root = publish.lastCommentRoot!!
        assertEquals(Triple(note.id, 1, writer), Triple(root.id, root.kind, root.author))
    }

    @Test
    fun `a plain reply to the note stays a kind 1 reply`() = runTest {
        val publish = FakePublish()
        answer(note, FakeThreads(emptyMap(), mapOf(note.id to note)), publish)
        assertEquals(1, publish.calls.size)
        assertTrue(publish.calls.single().startsWith("reply:"), publish.calls.toString())
    }

    @Test
    fun `a comment that names a picture post while its root loads as a note is not answered`() = runTest {
        val forged = bridged(rootKind = 20)
        val publish = FakePublish()
        val c = answer(forged, FakeThreads(emptyMap(), mapOf(note.id to note, forged.id to forged)), publish)
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
    }

    @Test
    fun `a comment that names a note while its root loads as a picture post is not answered`() = runTest {
        val pic = note.copy(kind = 20)
        val comment = bridged()
        val publish = FakePublish()
        val c = answer(comment, FakeThreads(emptyMap(), mapOf(pic.id to pic, comment.id to comment)), publish)
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
    }

    @Test
    fun `a comment whose note its author withdrew is not answered`() = runTest {
        val comment = bridged()
        val threads = object : com.monostr.nostr.repo.ThreadRepository by FakeThreads(emptyMap(), mapOf(comment.id to comment)) {
            override suspend fun withdrawn(id: String) = id == note.id
        }
        val publish = FakePublish()
        val c = answer(comment, threads, publish)
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
        assertTrue(!c.state.value.done)
    }

    @Test
    fun `a comment under a note that names no root author is not answered while the note is not loaded`() = runTest {
        val comment = bridged(rootAuthor = null)
        val publish = FakePublish()
        val c = answer(comment, FakeThreads(emptyMap(), mapOf(comment.id to comment)), publish)
        assertEquals(emptyList<String>(), publish.calls)
        assertEquals(uiText(R.string.compose_error_reply_target), c.state.value.error)
    }
}
