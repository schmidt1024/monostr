package com.monostr.app.ui

import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.profile.ProfileController
import com.monostr.app.ui.tips.TipDecorations
import com.monostr.nostr.model.AddressableEvent
import com.monostr.nostr.model.Article
import com.monostr.nostr.repo.ProfileSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import com.monostr.app.R
import com.monostr.app.data.ArticleDraft
import com.monostr.app.data.FileArticleDraftStore
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.profile.OwnArticleActions
import kotlinx.coroutines.Dispatchers
import java.io.File

/** Profile "Articles" tab (article reader task 6): visibility, the probe after the header, lazy list. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileArticlesTabTest {
    private val bob = "b".repeat(64)

    private fun article(d: String, at: Long, published: Long? = null): Article = Article.parse(
        AddressableEvent(d.padEnd(64, '0'), 30023, bob, d, at, listOfNotNull(listOf("d", d), listOf("title", "T $d"), published?.let { listOf("published_at", "$it") }), "text"),
    )!!

    private fun TestScope.eager(): CoroutineScope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
    @TempDir lateinit var dir: File

    private fun TestScope.controller(
        feed: FakeFeed, profiles: FakeProfiles = FakeProfiles(), relays: FakeAuthorRelays = FakeAuthorRelays(), authorRelaysOn: Boolean = false,
        self: String = "a".repeat(64), own: OwnArticleActions? = null,
    ): ProfileController {
        val scope = eager()
        val decorations = TipDecorations(FakeTips(), FakePendingTips(), FakeProfiles(), FakePublish(), scope) { 5_000 }
        return ProfileController(bob, self, feed, profiles, FakePublish(), decorations, BookmarkActions(FakeBookmarks(), scope), FakeCounts(), relays, { authorRelaysOn }, scope, refreshMs = 1_000, ownArticles = own)
    }

    private val drafts by lazy { FileArticleDraftStore(dir, Dispatchers.Unconfined) }
    private fun TestScope.own(publish: FakePublish = FakePublish(), uploader: FakeMediaUploader = FakeMediaUploader(), pictures: MutableList<String> = ArrayList()) =
        OwnArticleActions(bob, publish, drafts, uploader, background = eager(), afterDelete = { a -> pictures += a.event.identifier; null })

    @Test
    fun `tab hidden without articles`() = runTest {
        val feed = FakeFeed()
        val c = controller(feed)
        c.start(); runCurrent()
        assertFalse(c.state.value.hasArticles)
        assertFalse(ProfileSection.ARTICLES in c.state.value.tabs)
        c.close()
    }

    @Test
    fun `a stored article shows the tab at once without a probe`() = runTest {
        val feed = FakeFeed().apply { storedArticles = mapOf(bob to listOf(article("a", 10))) }
        val c = controller(feed)
        c.start(); runCurrent()
        assertTrue(c.state.value.hasArticles)
        assertEquals(ProfileSection.ARTICLES, c.state.value.tabs.last())
        assertFalse("probe" in feed.articleCalls)
        // the list itself waits for the tab
        assertNull(c.state.value.articles)
        c.close()
    }

    @Test
    fun `the probe runs once and only after the header loaded`() = runTest {
        val feed = FakeFeed().apply { fetchedArticles = mapOf(bob to listOf(article("a", 10))) }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val profiles = FakeProfiles().apply { getGate = gate }
        val c = controller(feed, profiles)
        c.start(); runCurrent()
        assertFalse("probe" in feed.articleCalls)
        assertFalse(c.state.value.hasArticles)
        gate.complete(Unit); runCurrent()
        assertEquals(1, feed.articleCalls.count { it == "probe" })
        assertTrue(c.state.value.hasArticles)
        c.close()
    }

    @Test
    fun `the list loads when the tab opens, newest published first, once`() = runTest {
        val feed = FakeFeed().apply {
            storedArticles = mapOf(bob to listOf(article("old", 500, published = 100), article("new", 50, published = 900)))
            fetchedArticles = mapOf(bob to listOf(article("mid", 400)))
        }
        val c = controller(feed)
        c.start(); runCurrent()
        assertEquals(0, feed.articleCalls.count { it.startsWith("list") })
        c.selectTab(ProfileSection.ARTICLES); runCurrent()
        assertEquals(listOf("new", "mid", "old"), c.state.value.articles!!.map { it.event.identifier })
        c.selectTab(ProfileSection.POSTS); c.selectTab(ProfileSection.ARTICLES); runCurrent()
        assertEquals(listOf("list:false", "list:true"), feed.articleCalls.filter { it.startsWith("list") })
        c.close()
    }

    @Test
    fun `the author's write relays are asked once when the own relays found nothing`() = runTest {
        val feed = FakeFeed()
        val relays = FakeAuthorRelays(mapOf(bob to listOf("wss://bob.example"))).apply {
            onArticles = { feed.storedArticles = mapOf(bob to listOf(article("a", 10))); true }
        }
        val c = controller(feed, relays = relays, authorRelaysOn = true)
        c.start(); runCurrent()
        assertEquals(listOf(listOf("wss://bob.example") to 1), relays.articleFetches)
        assertTrue(c.state.value.hasArticles)
        c.selectTab(ProfileSection.ARTICLES); runCurrent()
        assertEquals(2, relays.articleFetches.size)
        assertEquals(listOf("a"), c.state.value.articles!!.map { it.event.identifier })
        c.close()
    }

    @Test
    fun `no author relays are asked with the setting off`() = runTest {
        val feed = FakeFeed()
        val relays = FakeAuthorRelays(mapOf(bob to listOf("wss://bob.example")))
        val c = controller(feed, relays = relays)
        c.start(); runCurrent()
        c.selectTab(ProfileSection.ARTICLES); runCurrent()
        assertEquals(emptyList<Pair<List<String>, Int>>(), relays.articleFetches)
        c.close()
    }

    @Test
    fun `the own profile shows the articles tab without articles`() = runTest {
        val c = controller(FakeFeed(), self = bob)
        c.start(); runCurrent()
        assertFalse(c.state.value.hasArticles)
        assertTrue(ProfileSection.ARTICLES in c.state.value.tabs)
        c.close()
    }

    @Test
    fun `another profile shows it only with articles`() = runTest {
        val none = controller(FakeFeed())
        none.start(); runCurrent()
        assertFalse(ProfileSection.ARTICLES in none.state.value.tabs)
        none.close()
        val some = controller(FakeFeed().apply { storedArticles = mapOf(bob to listOf(article("a", 10))) })
        some.start(); runCurrent()
        assertTrue(ProfileSection.ARTICLES in some.state.value.tabs)
        some.close()
    }

    @Test
    fun `the drafts are read for the own profile only`() = runTest {
        drafts.save(bob, ArticleDraft("x", title = "Kept", updatedAt = 5))
        val other = controller(FakeFeed(), own = own())
        other.start(); other.resumed(); runCurrent()
        assertEquals(emptyList<ArticleDraft>(), other.state.value.drafts)
        other.close()
        val self = controller(FakeFeed(), self = bob, own = own())
        self.start(); runCurrent()
        // not at start: the screen asks once it is shown
        assertEquals(emptyList<ArticleDraft>(), self.state.value.drafts)
        self.resumed(); runCurrent()
        assertEquals(listOf("Kept"), self.state.value.drafts.map { it.title })
        self.close()
    }

    @Test
    fun `a delete removes the article, its draft and its pictures`() = runTest {
        val a = article("gone", 10)
        drafts.save(bob, ArticleDraft("gone", title = "Edit", body = "b", updatedAt = 5, baseEventId = a.event.id))
        val publish = FakePublish()
        val pictures = ArrayList<String>()
        val c = controller(FakeFeed().apply { storedArticles = mapOf(bob to listOf(a, article("kept", 20))) }, self = bob, own = own(publish, pictures = pictures))
        c.start(); c.resumed(); c.selectTab(ProfileSection.ARTICLES); runCurrent()
        c.deleteArticle(a); runCurrent()
        assertTrue("deletearticle:gone" in publish.calls)
        assertEquals(listOf("kept"), c.state.value.articles!!.map { it.event.identifier })
        assertEquals(emptyList<ArticleDraft>(), c.state.value.drafts)
        assertNull(drafts.load(bob, "gone"))
        assertEquals(listOf("gone"), pictures)
        assertEquals(uiText(R.string.note_deleted), c.state.value.message?.text)
        c.close()
    }

    @Test
    fun `a delete no relay accepted removes nothing`() = runTest {
        val a = article("stays", 10)
        drafts.save(bob, ArticleDraft("stays", title = "Edit", body = "b", updatedAt = 5, baseEventId = a.event.id))
        val pictures = ArrayList<String>()
        val c = controller(FakeFeed().apply { storedArticles = mapOf(bob to listOf(a)) }, self = bob, own = own(FakePublish(relaysOk = false), pictures = pictures))
        c.start(); c.resumed(); c.selectTab(ProfileSection.ARTICLES); runCurrent()
        c.deleteArticle(a); runCurrent()
        assertEquals(listOf("stays"), c.state.value.articles!!.map { it.event.identifier })
        assertEquals(listOf("stays"), c.state.value.drafts.map { it.identifier })
        assertEquals(emptyList<String>(), pictures)
        assertEquals(uiText(R.string.error_send_failed), c.state.value.message?.text)
        c.close()
    }

    @Test
    fun `discarding a draft removes it with its fresh pictures`() = runTest {
        val uploader = FakeMediaUploader()
        val upload = com.monostr.app.media.UploadedMedia("https://media.test", "https://media.test/${"1".repeat(64)}.jpg", "image/jpeg", "1".repeat(64), 1, 1, 1, null, true)
        drafts.save(bob, ArticleDraft("d1", title = "Draft", body = "![](${upload.url})", pictures = listOf(upload), updatedAt = 5))
        val c = controller(FakeFeed(), self = bob, own = own(uploader = uploader))
        c.start(); c.resumed(); runCurrent()
        c.discardDraft("d1"); runCurrent()
        assertEquals(emptyList<ArticleDraft>(), c.state.value.drafts)
        assertNull(drafts.load(bob, "d1"))
        assertEquals(listOf("1".repeat(64)), uploader.discarded)
    }
}
