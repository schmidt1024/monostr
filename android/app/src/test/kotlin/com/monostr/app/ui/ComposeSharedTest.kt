package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.data.DraftTargets
import com.monostr.app.data.Draft
import com.monostr.app.media.UploadedMedia
import com.monostr.app.media.VideoLimits
import com.monostr.app.share.PendingShare
import com.monostr.app.share.SharedItem
import com.monostr.app.ui.common.pluralText
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.compose.ComposeController
import com.monostr.nostr.PublishResult
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.PollVote
import com.monostr.nostr.repo.PollRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Share target: shared media waits on the note until «Upload», a shared text holds the link preview back until the first edit. */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeSharedTest {
    private val me = "e".repeat(64)
    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    private fun TestScope.controller(
        up: FakeMediaUploader = FakeMediaUploader(),
        released: MutableList<String> = ArrayList(),
        send: SendRig = SendRig(),
        drafts: FakeDraftStore? = null,
        polls: PollRepository? = null,
    ) = ComposeController(
        null, FakeThreads(emptyMap()), FakePublish(), eager(), uploader = up, release = { released += it },
        drafts = drafts, account = me, background = if (drafts != null) eager() else null, now = { 5_000L }, sendGate = send.send, polls = polls,
    )
    private fun pictures(vararg n: Int) = n.map { SharedItem("file:///s/$it", video = false) }
    private fun share(items: List<SharedItem>, text: String? = null, dropped: Boolean = false, unreadable: Boolean = false) =
        PendingShare(text, items, dropped || unreadable, unreadable)
    private fun media(n: Int) = UploadedMedia("https://media.test", "https://media.test/$n.jpg", "image/jpeg", n.toString().padStart(64, '0'), 1000, 400, 300, null, fresh = true)
    private val limit = uiText(R.string.compose_attach_limit)
    private val unreadable = uiText(R.string.compose_share_unreadable)

    @Test
    fun `a composer a share came into says so, another does not`() = runTest {
        val c = controller(FakeMediaUploader())
        c.start(); advanceUntilIdle()
        assertFalse(c.state.value.fromShare)
        c.offerShared(share(pictures(1))); advanceUntilIdle()
        assertTrue(c.state.value.fromShare)
    }

    @Test
    fun `a shared picture waits and the uploader hears nothing`() = runTest {
        val up = FakeMediaUploader()
        val c = controller(up)
        c.start(); c.offerShared(share(pictures(1, 2))); advanceUntilIdle()
        val s = c.state.value
        assertEquals(2, s.attachments.size)
        assertTrue(s.attachments.all { it.waiting && !it.uploading })
        assertTrue(s.hasWaiting)
        assertFalse(s.attachmentsReady)
        assertTrue(up.uploads.isEmpty())
    }

    @Test
    fun `upload starts every waiting tile through today's path`() = runTest {
        val up = FakeMediaUploader()
        val drafts = FakeDraftStore()
        val c = controller(up, drafts = drafts)
        c.start(); advanceUntilIdle()
        c.offerShared(share(pictures(1, 2))); advanceUntilIdle()
        c.uploadWaiting(); advanceUntilIdle()
        val s = c.state.value
        assertTrue(s.attachments.all { !it.waiting && it.uploaded != null })
        assertTrue(s.attachmentsReady)
        assertFalse(s.hasWaiting)
        assertEquals(2, up.uploads.size)
        c.saveDraftNow(); advanceUntilIdle()
        assertEquals(2, drafts.stored(me, DraftTargets.NOTE)!!.attachments.size)
    }

    @Test
    fun `a shared video goes through the video checks at upload`() = runTest {
        val up = FakeMediaUploader().apply { videoDurationMs = 121_001 }
        val c = controller(up)
        c.start(); c.offerShared(share(listOf(SharedItem("content://other/v", video = true)))); advanceUntilIdle()
        assertEquals(1, c.state.value.attachments.size)
        assertNull(c.state.value.error)
        assertTrue(up.videoUploads.isEmpty())
        c.uploadWaiting(); advanceUntilIdle()
        assertEquals(emptyList<Any>(), c.state.value.attachments)
        assertEquals(pluralText(R.plurals.compose_video_too_long, 2, 2), c.state.value.error)
        assertTrue(up.videoUploads.isEmpty())
    }

    @Test
    fun `a shared video within the limit is uploaded at upload`() = runTest {
        val up = FakeMediaUploader()
        val c = controller(up)
        c.start(); c.offerShared(share(listOf(SharedItem("content://other/v", video = true)))); advanceUntilIdle()
        c.uploadWaiting(); advanceUntilIdle()
        assertEquals(listOf("content://other/v"), up.videoUploads)
        val tile = c.state.value.attachments.single()
        assertTrue(tile.video && !tile.waiting && tile.uploaded != null)
    }

    @Test
    fun `room rules`() = runTest {
        val released = ArrayList<String>()
        val c = controller(released = released)
        c.start(); advanceUntilIdle()
        c.attach((1..19).map { "file:///r/$it" }); advanceUntilIdle()
        c.offerShared(share(pictures(1, 2, 3))); advanceUntilIdle()
        assertEquals(20, c.state.value.attachments.size)
        assertEquals(limit, c.state.value.error)
        assertEquals(listOf("file:///s/2", "file:///s/3"), released)

        // a poll takes no attachment
        val polls = object : PollRepository {
            override suspend fun votes(poll: Note): List<PollVote> = emptyList()
            override suspend fun vote(poll: Note, optionIds: List<String>) = error("not used")
            override suspend fun create(text: String, choices: List<String>, endsAt: Long, multiple: Boolean, noPreview: Boolean, lifetime: Long?): PublishResult = error("not used")
        }
        val r2 = ArrayList<String>()
        val p = controller(released = r2, polls = polls)
        p.start(); advanceUntilIdle()
        p.addPoll()
        p.offerShared(share(pictures(1, 2))); advanceUntilIdle()
        assertTrue(p.state.value.attachments.isEmpty())
        assertEquals(listOf("file:///s/1", "file:///s/2"), r2)

        // a video does not join a picture
        val r3 = ArrayList<String>()
        val v = controller(released = r3)
        v.start(); advanceUntilIdle()
        v.attach(listOf("file:///r/1")); advanceUntilIdle()
        v.offerShared(share(listOf(SharedItem("content://other/v", video = true)))); advanceUntilIdle()
        assertEquals(1, v.state.value.attachments.size)
        assertEquals(listOf("content://other/v"), r3)
    }

    @Test
    fun `a duplicate of a source on the note is taken once and not released`() = runTest {
        val released = ArrayList<String>()
        val c = controller(released = released)
        c.start(); advanceUntilIdle()
        c.offerShared(share(pictures(1, 1))); advanceUntilIdle()
        c.offerShared(share(pictures(1))); advanceUntilIdle()
        assertEquals(1, c.state.value.attachments.size)
        assertTrue(released.isEmpty())
        assertNull(c.state.value.error)
    }

    @Test
    fun `dropped by the intake is said`() = runTest {
        val c = controller()
        c.start(); c.offerShared(share(emptyList(), dropped = true)); advanceUntilIdle()
        assertEquals(limit, c.state.value.error)
    }

    @Test
    fun `a waiting tile is not in the draft`() = runTest {
        val drafts = FakeDraftStore()
        val c = controller(drafts = drafts)
        c.start(); advanceUntilIdle()
        c.offerShared(share(pictures(1))); advanceUntilIdle()
        c.onTextChange("words", 5)
        c.saveDraftNow(); advanceUntilIdle()
        assertTrue(drafts.saves.isNotEmpty())
        assertEquals("words", drafts.saves.last().text)
        assertTrue(drafts.saves.all { it.attachments.isEmpty() })
    }

    @Test
    fun `removing a waiting tile releases its copy and asks no server`() = runTest {
        val up = FakeMediaUploader()
        val released = ArrayList<String>()
        val c = controller(up, released)
        c.start(); c.offerShared(share(pictures(1))); advanceUntilIdle()
        c.removeAttachment(c.state.value.attachments.single().id)
        assertTrue(c.state.value.attachments.isEmpty())
        assertTrue(up.discarded.isEmpty())
        assertEquals(listOf("file:///s/1"), released)
    }

    @Test
    fun `leaving with waiting tiles`() = runTest {
        val up = FakeMediaUploader()
        val released = ArrayList<String>()
        val c = controller(up, released)
        c.start(); c.offerShared(share(pictures(1, 2))); advanceUntilIdle()
        c.discardUnsent()
        assertTrue(up.discarded.isEmpty())
        c.releaseSources()
        assertEquals(listOf("file:///s/1", "file:///s/2"), released)
    }

    @Test
    fun `the send gate refuses`() = runTest {
        val up = FakeMediaUploader()
        val released = ArrayList<String>()
        val send = SendRig(connected = false)
        val c = controller(up, released, send)
        c.start(); c.offerShared(share(pictures(1, 2))); advanceUntilIdle()
        c.uploadWaiting(); advanceUntilIdle()
        assertTrue(c.state.value.attachments.all { it.waiting })
        assertTrue(released.isEmpty())
        assertTrue(up.uploads.isEmpty())
        assertEquals(uiText(R.string.send_blocked_tor), c.state.value.error)
        send.connected.value = true
        c.uploadWaiting(); advanceUntilIdle()
        assertEquals(2, up.uploads.size)
        assertTrue(c.state.value.attachmentsReady)
    }

    @Test
    fun `a share after the draft was read joins it`() = runTest {
        val drafts = FakeDraftStore().apply { put(me, DraftTargets.NOTE, Draft("old words", sensitive = false, attachments = listOf(media(1)), updatedAt = 4_000)) }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        drafts.loadGate = gate
        val c = controller(drafts = drafts)
        c.start()
        c.offerShared(share(pictures(2), text = "a")); advanceUntilIdle()
        assertTrue(c.state.value.attachments.isEmpty()) // waits for the draft
        gate.complete(Unit); advanceUntilIdle()
        val s = c.state.value
        assertEquals(2, s.attachments.size)
        assertTrue(s.attachments[0].uploaded != null && !s.attachments[0].waiting)
        assertTrue(s.attachments[1].waiting)
        assertEquals("a", s.sharedText)
        assertTrue(s.sharedTextHeld)
    }

    @Test
    fun `a share without text holds nothing`() = runTest {
        val c = controller()
        c.start(); c.offerShared(share(pictures(1))); advanceUntilIdle()
        assertNull(c.state.value.sharedText)
        assertFalse(c.state.value.sharedTextHeld)
    }

    @Test
    fun `the first edit confirms the text`() = runTest {
        val c = controller()
        c.start(); c.offerShared(share(emptyList(), text = "a")); advanceUntilIdle()
        c.sharedApplied("x\na")
        assertNull(c.state.value.sharedText)
        c.onTextChange("x\na", 3)
        assertTrue(c.state.value.sharedTextHeld)
        c.onTextChange("x\na!", 4)
        assertFalse(c.state.value.sharedTextHeld)
    }

    @Test
    fun `a second share joins`() = runTest {
        val released = ArrayList<String>()
        val c = controller(released = released)
        c.start(); advanceUntilIdle()
        c.attach((1..18).map { "file:///r/$it" }); advanceUntilIdle()
        c.offerShared(share(pictures(1))); advanceUntilIdle()
        c.offerShared(share(pictures(2, 3))); advanceUntilIdle()
        assertEquals(20, c.state.value.attachments.size)
        assertEquals(listOf("file:///s/3"), released)
        assertEquals(limit, c.state.value.error)
    }

    @Test
    fun `a waiting video removed while its length is read asks nothing more`() = runTest {
        for (failure in listOf<Throwable?>(null, IllegalStateException("unreadable"))) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val up = FakeMediaUploader().apply { videoDurationMs = 121_001; durationGate = gate; durationFailure = failure }
            val released = ArrayList<String>()
            val c = controller(up, released)
            c.start(); c.offerShared(share(listOf(SharedItem("content://other/v", video = true)))); advanceUntilIdle()
            c.uploadWaiting(); advanceUntilIdle()
            c.removeAttachment(c.state.value.attachments.single().id)
            gate.complete(Unit); advanceUntilIdle()
            assertEquals(0, up.videoLimitsCalls, "no limits asked for a gone tile ($failure)")
            assertNull(c.state.value.error, "no error for a gone tile ($failure)")
            assertTrue(up.videoUploads.isEmpty())
            assertEquals(listOf("content://other/v"), released, "released once ($failure)")
        }
    }

    @Test
    fun `a second shared text joins an unapplied first`() = runTest {
        val c = controller()
        c.start(); advanceUntilIdle()
        c.offerShared(share(emptyList(), text = "one")); advanceUntilIdle()
        c.offerShared(share(emptyList(), text = "two")); advanceUntilIdle()
        assertEquals("one\ntwo", c.state.value.sharedText)
    }

    @Test
    fun `a new shared text is never taken for the user's edit before it is applied`() = runTest {
        val c = controller()
        c.start(); c.offerShared(share(emptyList(), text = "a")); advanceUntilIdle()
        c.sharedApplied("a")
        c.onTextChange("a", 1)
        c.offerShared(share(emptyList(), text = "b")); advanceUntilIdle()
        // the field is set to the joined text before sharedApplied: not the user's edit
        c.onTextChange("a\nb", 3)
        assertTrue(c.state.value.sharedTextHeld)
        c.sharedApplied("a\nb")
        c.onTextChange("a\nb!", 4)
        assertFalse(c.state.value.sharedTextHeld)
    }

    @Test
    fun `a share with something unreadable says so, not the limit`() = runTest {
        val c = controller()
        c.start(); c.offerShared(share(pictures(1), unreadable = true)); advanceUntilIdle()
        assertEquals(1, c.state.value.attachments.size)
        assertEquals(unreadable, c.state.value.error)
    }

    @Test
    fun `unreadable wins over the limit in one share`() = runTest {
        val c = controller()
        c.start(); advanceUntilIdle()
        c.attach((1..19).map { "file:///r/$it" }); advanceUntilIdle()
        c.offerShared(share(pictures(1, 2, 3), unreadable = true)); advanceUntilIdle()
        assertEquals(20, c.state.value.attachments.size)
        assertEquals(unreadable, c.state.value.error)
    }
}
