package com.monostr.app.ui.article

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import com.monostr.app.R
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.ArticleDraftStore
import com.monostr.app.media.UploadException
import com.monostr.app.ui.FakeMediaUploader
import com.monostr.app.ui.FakePublish
import com.monostr.app.ui.common.uiText
import com.monostr.nostr.NOTE_NOT_IN_DATABASE
import com.monostr.nostr.SigningRejectedException
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.ArticleBase
import com.monostr.nostr.model.ArticleInput
import com.monostr.nostr.model.ArticleTags
import com.monostr.nostr.repo.AddressResult
import com.monostr.nostr.repo.AddressableRepository
import com.monostr.nostr.repo.PublishRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArticleEditorControllerTest {
    private val me = "e".repeat(64)

    private class Store : ArticleDraftStore {
        val files = HashMap<Pair<String, String>, ArticleDraft>()
        /** pubkey to draft, every save in order. */
        val saves = ArrayList<Pair<String, ArticleDraft>>()
        override suspend fun list(pubkey: String) = files.filterKeys { it.first == pubkey }.values.sortedByDescending { it.updatedAt }
        override suspend fun load(pubkey: String, identifier: String) = if (failLoad) throw java.io.IOException("unreadable") else files[pubkey to identifier]
        /** The next save throws, as a full disk would. */
        var failNext = false
        /** Every load throws while set. */
        var failLoad = false
        /** Every save throws while set. */
        var failing = false
        override suspend fun save(pubkey: String, draft: ArticleDraft) {
            if (failing) throw java.io.IOException("disk full")
            if (failNext) {
                failNext = false
                throw java.io.IOException("disk full")
            }
            saves += pubkey to draft
            if (draft.isEmpty) files.remove(pubkey to draft.identifier) else files[pubkey to draft.identifier] = draft
        }
        override suspend fun remove(pubkey: String, identifier: String) {
            files.remove(pubkey to identifier)
        }
        override suspend fun removeAll(pubkey: String) = list(pubkey).also { files.keys.removeAll { it.first == pubkey } }
    }

    private class Addresses(val newest: AddressableEvent? = null, val stored: AddressableEvent? = null, val failNewest: Boolean = false) : AddressableRepository {
        var newestCalls = 0
        var cachedCalls = 0
        var getCalls = 0
        val storedAsked = ArrayList<AddressRef>()
        override fun cached(ref: AddressRef, allowForeign: Boolean): AddressResult? = null.also { cachedCalls++ }
        override suspend fun get(ref: AddressRef, allowForeign: Boolean): AddressResult = AddressResult.Missing.also { getCalls++ }
        override suspend fun newest(ref: AddressRef, timeoutMs: Long): AddressableEvent? {
            newestCalls++
            if (failNewest) throw IllegalStateException("database closed")
            return newest
        }
        override suspend fun stored(ref: AddressRef): AddressResult {
            storedAsked += ref
            return stored?.takeIf { it.identifier == ref.identifier }?.let { AddressResult.Found(it) } ?: AddressResult.Missing
        }
    }

    /** Remembers what [article] was given; [reject] plays a signer that says no. */
    private class Capture(val inner: FakePublish = FakePublish(), var reject: Boolean = false) : PublishRepository by inner {
        var input: ArticleInput? = null
        var base: ArticleBase? = null
        /** The stored event a resend names is gone from the database (pruned, replaced, reset). */
        var eventGone = false
        override suspend fun article(input: ArticleInput, base: ArticleBase?) =
            if (reject) throw SigningRejectedException() else inner.article(input, base).also { this.input = input; this.base = base }
        override suspend fun resend(eventId: String) =
            if (eventGone) throw IllegalArgumentException(NOTE_NOT_IN_DATABASE) else inner.resend(eventId)
    }

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

    private fun TestScope.editor(
        store: Store = Store(),
        publish: PublishRepository = FakePublish(),
        uploader: FakeMediaUploader = FakeMediaUploader(),
        addresses: Addresses = Addresses(),
        identifier: String? = null,
        editOf: AddressRef? = null,
        scope: CoroutineScope = eager(),
        writes: CoroutineScope? = null,
    ) = ArticleEditorController(me, identifier, editOf, store, publish, addresses, uploader, scope, now = { 5_000L }, writes = writes)

    private fun ArticleEditorController.type(title: String, body: String) {
        setTitle(title)
        this.body.setTextAndPlaceCursorAtEnd(body)
        bodyChanged()
    }

    private fun url(n: Int) = "https://media.test/${n.toString().padStart(64, '0')}.jpg"
    private fun sha(n: Int) = n.toString().padStart(64, '0')

    @Test
    fun `a change is saved after two seconds and not before`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(1_900)
        runCurrent()
        assertTrue(store.saves.isEmpty())
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, store.saves.size)
        val (pubkey, draft) = store.saves.single()
        assertEquals(me, pubkey)
        assertEquals("Title", draft.title)
        assertEquals("Hello", draft.body)
        assertEquals(5_000L, draft.updatedAt)
    }

    @Test
    fun `leave saves at once and reports a kept draft`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals(listOf("Hello"), store.saves.map { it.second.body })
        advanceUntilIdle()
        assertEquals(1, store.saves.size)
    }

    @Test
    fun `leave without a change notice saves what the body holds`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(2_100)
        runCurrent()
        // a key and back within one frame: the body's change notice has not arrived yet
        c.body.setTextAndPlaceCursorAtEnd("Hello there")
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals("Hello there", store.files[me to c.identifier]?.body)
    }

    @Test
    fun `a body change notice without a content change writes no file`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(1, store.saves.size)
        // what a cursor move reports: the state changed, the text did not
        c.bodyChanged()
        c.bodyChanged()
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(1, store.saves.size)
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals(1, store.saves.size)
    }

    @Test
    fun `an undo of the same length is saved`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(2_100)
        runCurrent()
        c.body.setTextAndPlaceCursorAtEnd("Hallo")
        c.bodyChanged()
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals("Hallo", store.files[me to c.identifier]?.body)
    }

    @Test
    fun `leaving after a same-length change saves it`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(2_100)
        runCurrent()
        c.body.setTextAndPlaceCursorAtEnd("Jello")
        c.bodyChanged()
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals("Jello", store.files[me to c.identifier]?.body)
        assertEquals(2, store.saves.size)
    }

    @Test
    fun `a draft emptied after a save loses its file`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Hello")
        advanceTimeBy(2_100)
        runCurrent()
        c.type("", "")
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `leave with nothing typed keeps nothing`() = runTest {
        val store = Store()
        val c = editor(store)
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        advanceUntilIdle()
        assertTrue(store.saves.isEmpty())
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `publish is refused without title or body and while a picture uploads`() = runTest {
        val publish = FakePublish()
        val uploader = FakeMediaUploader()
        val c = editor(publish = publish, uploader = uploader)
        c.body.setTextAndPlaceCursorAtEnd("Body only")
        c.bodyChanged()
        assertFalse(c.ui.value.canPublish)
        c.publish()
        c.body.setTextAndPlaceCursorAtEnd("  ")
        c.bodyChanged()
        c.setTitle("Title only")
        assertFalse(c.ui.value.canPublish)
        c.publish()
        c.body.setTextAndPlaceCursorAtEnd("Body")
        c.bodyChanged()
        assertTrue(c.ui.value.canPublish)
        uploader.gate = CompletableDeferred()
        c.addPicture("content://p/1")
        assertNotNull(c.ui.value.uploading)
        assertFalse(c.ui.value.canPublish)
        c.publish()
        advanceUntilIdle()
        assertTrue(publish.calls.isEmpty())
        uploader.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(c.ui.value.uploading)
        assertTrue(c.ui.value.canPublish)
    }

    @Test
    fun `a body above 65536 bytes asks first and sends after the confirmation`() = runTest {
        val publish = FakePublish().apply { articleBytes = ArticleTags.WARN_BYTES + 1 }
        val c = editor(publish = publish)
        c.type("Long", "x")
        c.publish()
        advanceUntilIdle()
        assertTrue(c.ui.value.sizeWarning)
        assertFalse(c.ui.value.sending)
        assertTrue(publish.calls.isEmpty())
        c.publish(confirmedSize = true)
        advanceUntilIdle()
        assertFalse(c.ui.value.sizeWarning)
        assertEquals(1, publish.calls.count { it.startsWith("article:") })
        assertNotNull(c.ui.value.published)
    }

    @Test
    fun `a send no relay accepted keeps the draft and remembers the event`() = runTest {
        val store = Store()
        val publish = FakePublish(relaysOk = false)
        val c = editor(store, publish)
        c.type("Title", "Body")
        c.publish()
        advanceUntilIdle()
        val s = c.ui.value
        assertEquals(uiText(R.string.article_notice_offline), s.message)
        assertFalse(s.sending)
        assertNull(s.published)
        val kept = store.files.values.single()
        assertEquals("1".padStart(64, '0'), kept.pendingEventId)
        assertEquals(kept.contentHash(), kept.pendingHash)
        assertEquals("Body", kept.body)
    }

    @Test
    fun `publish again without a change resends the same event`() = runTest {
        val store = Store()
        val publish = FakePublish(relaysOk = false)
        val c = editor(store, publish)
        c.type("Title", "Body")
        c.publish()
        advanceUntilIdle()
        publish.relaysOk = true
        c.publish()
        advanceUntilIdle()
        assertEquals(1, publish.calls.count { it.startsWith("article:") })
        assertEquals(listOf("resend:0001"), publish.calls.filter { it.startsWith("resend:") })
        assertNotNull(c.ui.value.published)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `publish again after a change signs a new event`() = runTest {
        val publish = FakePublish(relaysOk = false)
        val c = editor(publish = publish)
        c.type("Title", "Body")
        c.publish()
        advanceUntilIdle()
        c.body.setTextAndPlaceCursorAtEnd("Body, better")
        c.bodyChanged()
        c.publish()
        advanceUntilIdle()
        assertEquals(2, publish.calls.count { it.startsWith("article:") })
        assertTrue(publish.calls.none { it.startsWith("resend:") })
    }

    @Test
    fun `two quick taps send once`() = runTest {
        val publish = FakePublish().apply { gate = CompletableDeferred() }
        val c = editor(publish = publish)
        c.type("Title", "Body")
        c.publish()
        assertTrue(c.ui.value.sending)
        c.publish()
        publish.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, publish.calls.count { it.startsWith("article:") })
    }

    @Test
    fun `a successful publish removes the draft and discards pictures the text no longer names, and keeps those it names`() = runTest {
        val store = Store()
        val uploader = FakeMediaUploader()
        val publish = Capture()
        val c = editor(store, publish, uploader)
        c.setTitle("Pictures")
        c.addPicture("content://p/1")
        c.addPicture("content://p/2")
        c.setCover("content://p/3")
        c.setCover("content://p/4")
        // the second picture's line is taken out again
        c.body.setTextAndPlaceCursorAtEnd(c.body.text.toString().replace("![](${url(2)})", "") + "words")
        c.bodyChanged()
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertTrue(store.files.isNotEmpty())
        c.publish()
        advanceUntilIdle()
        assertEquals(listOf(sha(2), sha(3)), uploader.discarded.sorted())
        assertTrue(store.files.isEmpty())
        val id = publish.input!!.identifier
        assertEquals(PublishedArticle(AddressRef(30023, me, id), firstPublish = true), c.ui.value.published)
        assertEquals(url(4), publish.input!!.image)
        assertNull(publish.base)
    }

    @Test
    fun `a first publish names the repository's hints in the published address`() = runTest {
        val inner = FakePublish().apply { hints = listOf("wss://hint.example.com") }
        val publish = Capture(inner)
        val c = editor(publish = publish)
        c.type("Hinted", "Body")
        c.publish()
        advanceUntilIdle()
        val id = publish.input!!.identifier
        assertEquals(PublishedArticle(AddressRef(30023, me, id, listOf("wss://hint.example.com")), firstPublish = true), c.ui.value.published)
        // asked once, with the relays that accepted the event
        assertEquals(listOf(listOf("wss://r")), inner.hintsAsked)
    }

    @Test
    fun `a failing hint lookup still publishes, without hints`() = runTest {
        val inner = FakePublish().apply { failHints = true }
        val publish = Capture(inner)
        val c = editor(publish = publish)
        c.type("Unhinted", "Body")
        c.publish()
        advanceUntilIdle()
        val id = publish.input!!.identifier
        assertEquals(PublishedArticle(AddressRef(30023, me, id), firstPublish = true), c.ui.value.published)
        assertFalse(c.ui.value.sending)
    }

    @Test
    fun `a rejected signature keeps the draft and remembers nothing`() = runTest {
        val store = Store()
        val publish = Capture(reject = true)
        val c = editor(store, publish)
        c.type("Title", "Body")
        assertEquals(LeaveOutcome.SAVED, c.leave())
        val before = store.files.values.single()
        c.publish()
        advanceUntilIdle()
        assertEquals(uiText(R.string.error_signing_rejected), c.ui.value.message)
        assertFalse(c.ui.value.sending)
        assertNull(c.ui.value.published)
        assertEquals(before, store.files.values.single())
        assertNull(store.files.values.single().pendingEventId)
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertNull(store.files.values.single().pendingEventId)
    }

    @Test
    fun `edit loads the newest version and keeps its unknown tags on publish`() = runTest {
        val ref = AddressRef(30023, me, "old-article")
        val tags = listOf(
            listOf("d", "old-article"), listOf("title", "Old title"), listOf("published_at", "1000"),
            listOf("image", "https://elsewhere.test/cover.png"), listOf("t", "monero"), listOf("zap", "f".repeat(64), "wss://r", "1"),
        )
        val event = AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, tags, "Old body")
        val addresses = Addresses(event)
        val publish = Capture()
        val c = editor(publish = publish, addresses = addresses, editOf = ref)
        advanceUntilIdle()
        assertEquals(1, addresses.newestCalls)
        val s = c.ui.value
        assertTrue(s.isEdit)
        assertEquals("Old title", s.title)
        assertEquals("monero", s.hashtags)
        assertEquals("https://elsewhere.test/cover.png", s.cover)
        assertEquals("Old body", c.body.text.toString())
        c.setTitle("New title")
        c.publish()
        advanceUntilIdle()
        assertEquals(ArticleBase(tags, 2_000), publish.base)
        val input = publish.input!!
        assertEquals("old-article", input.identifier)
        assertEquals("https://elsewhere.test/cover.png", input.image)
        assertTrue(listOf("zap", "f".repeat(64), "wss://r", "1") in ArticleTags.build(input, publish.base, 9_999))
        assertEquals(PublishedArticle(ref, firstPublish = false), c.ui.value.published)
    }

    @Test
    fun `an edit whose article is not found says so and takes no text`() = runTest {
        val c = editor(addresses = Addresses(newest = null), editOf = AddressRef(30023, me, "gone"))
        advanceUntilIdle()
        val s = c.ui.value
        assertFalse(s.loading)
        assertTrue(s.missing)
        assertEquals(uiText(R.string.article_missing), s.message)
        c.setTitle("Typed")
        assertEquals("", c.ui.value.title)
        // the screen shows the page instead of the snackbar; a cleared message keeps it
        c.messageShown()
        assertTrue(c.ui.value.missing)
    }

    @Test
    fun `a found article or a new one is not missing`() = runTest {
        val event = AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, listOf(listOf("d", "old-article")), "Body")
        val edit = editor(addresses = Addresses(event), editOf = AddressRef(30023, me, "old-article"))
        val fresh = editor()
        advanceUntilIdle()
        assertFalse(edit.ui.value.missing)
        assertFalse(fresh.ui.value.missing)
    }

    @Test
    fun `the preview dates an edit by its published_at and a new article by now`() = runTest {
        val tags = listOf(listOf("d", "old-article"), listOf("published_at", "1000"))
        val event = AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, tags, "Body")
        val edit = editor(addresses = Addresses(event), editOf = AddressRef(30023, me, "old-article"))
        val fresh = editor()
        advanceUntilIdle()
        assertEquals(1_000L, edit.preview().publishedAt)
        assertEquals(5_000L, fresh.preview().publishedAt)
    }

    @Test
    fun `building the preview asks no repository for what the body names`() = runTest {
        val addresses = Addresses()
        val c = editor(addresses = addresses)
        advanceUntilIdle()
        val naddr = AddressRef(30023, rust.nostr.sdk.Keys.generate().publicKey().toHex(), "named").toBech32()
        val note = rust.nostr.sdk.EventId.parse("e".repeat(64)).toBech32()
        c.type("Title", "Intro\n\nnostr:$naddr\n\nnostr:$note")
        val doc = PreviewDoc.of(c.preview())
        assertEquals(0, addresses.getCalls)
        assertEquals(0, addresses.cachedCalls)
        assertEquals(0, addresses.newestCalls)
        // the two paragraphs the reader draws as cards; the preview draws them inert, from the text alone
        val paragraphs = doc.blocks.filterIsInstance<MdBlock.Paragraph>()
        assertNull(cardReference(paragraphs[0]))
        assertEquals(listOf("nostr:$naddr", "nostr:$note"), paragraphs.drop(1).map { cardReference(it)?.text })
    }

    @Test
    fun `an edit opened and left after a change notice without a change saves nothing and says nothing`() = runTest {
        val store = Store()
        val event = AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, listOf(listOf("d", "old-article"), listOf("title", "Old")), "Old body")
        val c = editor(store, addresses = Addresses(event), editOf = AddressRef(30023, me, "old-article"))
        advanceUntilIdle()
        // what a tap into the text reports
        c.bodyChanged()
        advanceTimeBy(2_100)
        runCurrent()
        assertTrue(store.saves.isEmpty())
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        assertTrue(store.saves.isEmpty())
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a draft route whose file is gone but whose article is stored opens as an edit of it and publishes with its published_at`() = runTest {
        val tags = listOf(listOf("d", "sent-one"), listOf("title", "Sent"), listOf("published_at", "1000"))
        val event = AddressableEvent("a".repeat(64), 30023, me, "sent-one", 2_000, tags, "Sent body")
        val addresses = Addresses(stored = event)
        val store = Store()
        val publish = Capture()
        val c = editor(store, publish, addresses = addresses, identifier = "sent-one")
        advanceUntilIdle()
        assertEquals(listOf(AddressRef(30023, me, "sent-one")), addresses.storedAsked)
        assertEquals(0, addresses.newestCalls)
        assertTrue(c.ui.value.isEdit)
        assertEquals("Sent", c.ui.value.title)
        assertEquals("Sent body", c.body.text.toString())
        // the restored screen writes nothing until the author changes something
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        assertTrue(store.saves.isEmpty())
        c.setTitle("Sent, better")
        c.publish()
        advanceUntilIdle()
        assertEquals(ArticleBase(tags, 2_000), publish.base)
        assertTrue(listOf("published_at", "1000") in ArticleTags.build(publish.input!!, publish.base, 9_999))
        assertEquals(PublishedArticle(AddressRef(30023, me, "sent-one"), firstPublish = false), c.ui.value.published)
    }

    @Test
    fun `a new article asks no database for its fresh identifier`() = runTest {
        val addresses = Addresses()
        editor(addresses = addresses)
        advanceUntilIdle()
        assertTrue(addresses.storedAsked.isEmpty())
    }

    @Test
    fun `a throwing newest opens the stored version`() = runTest {
        val tags = listOf(listOf("d", "old-article"), listOf("title", "Stored title"), listOf("published_at", "1000"))
        val event = AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, tags, "Stored body")
        val c = editor(addresses = Addresses(stored = event, failNewest = true), editOf = AddressRef(30023, me, "old-article"))
        advanceUntilIdle()
        assertFalse(c.ui.value.loading)
        assertFalse(c.ui.value.missing)
        assertTrue(c.ui.value.isEdit)
        assertEquals("Stored title", c.ui.value.title)
        assertEquals("Stored body", c.body.text.toString())
    }

    @Test
    fun `a throwing draft read opens nothing and writes nothing`() = runTest {
        val store = Store().apply { failLoad = true }
        val c = editor(store, identifier = "kept")
        advanceUntilIdle()
        assertFalse(c.ui.value.loading)
        assertTrue(c.ui.value.missing)
        c.setTitle("Typed")
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        assertTrue(store.saves.isEmpty())
    }

    @Test
    fun `edit with an existing draft opens the draft and asks no relay`() = runTest {
        val ref = AddressRef(30023, me, "old-article")
        val store = Store().apply {
            files[me to "old-article"] = ArticleDraft("old-article", title = "Draft title", body = "Draft body", updatedAt = 4_000, baseEventId = "a".repeat(64), baseTags = listOf(listOf("d", "old-article")), baseCreatedAt = 2_000)
        }
        val addresses = Addresses(AddressableEvent("a".repeat(64), 30023, me, "old-article", 2_000, emptyList(), "Relay body"))
        val c = editor(store, addresses = addresses, editOf = ref)
        advanceUntilIdle()
        assertEquals(0, addresses.newestCalls)
        assertEquals("Draft title", c.ui.value.title)
        assertEquals("Draft body", c.body.text.toString())
        assertTrue(c.ui.value.isEdit)
    }

    @Test
    fun `a failed upload inserts nothing and says so`() = runTest {
        val uploader = FakeMediaUploader().apply { failure = UploadException.Network(RuntimeException("down")) }
        val c = editor(uploader = uploader)
        c.type("Title", "Body")
        c.addPicture("content://p/1")
        advanceUntilIdle()
        assertEquals("Body", c.body.text.toString())
        assertEquals(uiText(R.string.upload_error_network), c.ui.value.message)
        assertNull(c.ui.value.uploading)
        assertTrue(c.ui.value.canPublish)
    }

    @Test
    fun `a picture lands on its own line at the cursor`() = runTest {
        val c = editor()
        c.type("Title", "abc def")
        c.body.edit { selection = TextRange(3) }
        c.addPicture("content://p/1")
        advanceUntilIdle()
        assertEquals("abc\n![](${url(1)})\n def", c.body.text.toString())
    }

    @Test
    fun `a save still pending when the controller's scope is cancelled writes to its own account or not at all`() = runTest {
        val store = Store()
        val scope = eager()
        val c = editor(store, scope = scope, writes = eager())
        c.type("Title", "Unsaved words")
        advanceTimeBy(1_000)
        scope.cancel()
        advanceUntilIdle()
        assertTrue(store.saves.all { it.first == me })
        assertEquals(listOf("Unsaved words"), store.saves.map { it.second.body })
    }

    @Test
    fun `a failed write keeps the change for the next save`() = runTest {
        val store = Store().apply { failNext = true }
        val c = editor(store)
        c.type("Title", "Body")
        assertEquals(LeaveOutcome.FAILED, c.leave())
        assertTrue(store.files.isEmpty())
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals("Body", store.files.values.single().body)
    }

    @Test
    fun `leave after a failing store reports failed and keeps dirty`() = runTest {
        val store = Store()
        val c = editor(store)
        c.type("Title", "Saved")
        advanceTimeBy(2_100)
        runCurrent()
        store.failing = true
        c.body.setTextAndPlaceCursorAtEnd("Saved and more")
        c.bodyChanged()
        assertEquals(LeaveOutcome.FAILED, c.leave())
        assertEquals(uiText(R.string.article_draft_save_failed), c.ui.value.message)
        assertEquals("Saved", store.files.values.single().body)
        // the text is still held: once the disk takes it again, leaving writes it
        store.failing = false
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertEquals("Saved and more", store.files.values.single().body)
    }

    @Test
    fun `leave of a reopened, untouched draft reports nothing to say`() = runTest {
        val store = Store().apply { files[me to "kept"] = ArticleDraft("kept", title = "Kept", body = "Body", updatedAt = 4_000) }
        val c = editor(store, identifier = "kept")
        advanceUntilIdle()
        c.bodyChanged()
        assertEquals(LeaveOutcome.NOTHING, c.leave())
        assertTrue(store.saves.isEmpty())
    }

    @Test
    fun `a failing autosave says so once, not every two seconds`() = runTest {
        val store = Store().apply { failing = true }
        val c = editor(store)
        c.type("Title", "Body")
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(uiText(R.string.article_draft_save_failed), c.ui.value.message)
        c.messageShown()
        c.body.setTextAndPlaceCursorAtEnd("Body more")
        c.bodyChanged()
        advanceTimeBy(2_100)
        runCurrent()
        assertNull(c.ui.value.message)
    }

    @Test
    fun `the editor's own changes do nothing while a send runs`() = runTest {
        val publish = FakePublish().apply { gate = CompletableDeferred() }
        val uploader = FakeMediaUploader()
        val c = editor(publish = publish, uploader = uploader)
        c.type("Title", "Body")
        c.publish()
        assertTrue(c.ui.value.sending)
        c.setTitle("Other")
        c.setSummary("Summary")
        c.setHashtags("tag")
        c.format(MarkdownEdits::bold)
        c.addPicture("content://p/1")
        c.setCover("content://p/2")
        c.removeCover()
        c.discard()
        assertEquals("Title", c.ui.value.title)
        assertEquals("", c.ui.value.summary)
        assertEquals("", c.ui.value.hashtags)
        assertEquals("Body", c.body.text.toString())
        assertTrue(uploader.uploads.isEmpty())
        publish.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNotNull(c.ui.value.published)
        assertEquals("Title", c.preview().title)
    }

    @Test
    fun `text typed during a send that succeeds stays as an edit draft of the sent event`() = runTest {
        val store = Store()
        val inner = FakePublish().apply { gate = CompletableDeferred() }
        val publish = Capture(inner)
        val c = editor(store, publish)
        c.type("Title", "Body")
        c.publish()
        c.body.setTextAndPlaceCursorAtEnd("Body and more")
        c.bodyChanged()
        inner.gate!!.complete(Unit)
        advanceUntilIdle()
        val id = publish.input!!.identifier
        assertEquals(PublishedArticle(AddressRef(30023, me, id), firstPublish = true), c.ui.value.published)
        val kept = store.files.values.single()
        assertEquals("Body and more", kept.body)
        assertEquals("1".padStart(64, '0'), kept.baseEventId)
        assertNotNull(kept.baseTags)
        assertTrue(listOf("d", id) in kept.baseTags!!)
        assertNull(kept.pendingEventId)
        assertNull(kept.pendingHash)
        assertTrue(c.ui.value.isEdit)
        assertEquals(LeaveOutcome.SAVED, c.leave())
    }

    @Test
    fun `an unchanged publish whose stored event is gone signs a new one`() = runTest {
        val store = Store()
        val inner = FakePublish(relaysOk = false)
        val publish = Capture(inner)
        val c = editor(store, publish)
        c.type("Title", "Body")
        c.publish()
        advanceUntilIdle()
        assertNotNull(store.files.values.single().pendingEventId)
        inner.relaysOk = true
        publish.eventGone = true
        c.publish()
        advanceUntilIdle()
        assertEquals(2, inner.calls.count { it.startsWith("article:") })
        assertNotNull(c.ui.value.published)
        assertNull(c.ui.value.message)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a pending event that is gone is forgotten even when the new signature is refused`() = runTest {
        val store = Store()
        val inner = FakePublish(relaysOk = false)
        val publish = Capture(inner)
        val c = editor(store, publish)
        c.type("Title", "Body")
        c.publish()
        advanceUntilIdle()
        publish.eventGone = true
        publish.reject = true
        c.publish()
        advanceUntilIdle()
        assertEquals(uiText(R.string.error_signing_rejected), c.ui.value.message)
        assertEquals(LeaveOutcome.SAVED, c.leave())
        assertNull(store.files.values.single().pendingEventId)
        assertNull(store.files.values.single().pendingHash)
    }
}
