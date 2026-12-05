package com.monostr.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.ui.common.LocalQuoteLoader
import com.monostr.app.ui.common.QuoteCard
import com.monostr.app.ui.common.QuoteLoader
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.media.MediaSettings
import com.monostr.nostr.LocalSigner
import com.monostr.nostr.NostrEngine
import com.monostr.nostr.model.NoteMapper
import com.monostr.nostr.repo.NostrProfileRepository
import com.monostr.nostr.repo.NostrPublishRepository
import com.monostr.nostr.repo.NostrQuoteRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Nip19Event
import rust.nostr.sdk.Tag
import java.io.File

/**
 * Backlog 135: a quote of a picture post, once on the device through the real rust-nostr build and a real database: the
 * `nevent` it writes names kind 20 and decodes back to it, and the quote card of such a post shows its title, text and
 * picture. The JVM's libraries are not Android's (a regex flag the desktop accepted crashed this branch at start).
 */
@RunWith(AndroidJUnit4::class)
class MediaPostQuoteDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val me = Keys.generate()
    private val alice = Keys.generate()
    private val author = alice.publicKey().toHex()
    private val dir = File(ctx.cacheDir, "media-quote-${System.nanoTime()}").apply { mkdirs() }
    private val engine = runBlocking { NostrEngine.create(dir.absolutePath, LocalSigner(me.secretKey().toHex()), emptyList()) }

    // TEST-NET-1 address (RFC 5737): the picture stays «loading», nothing is fetched
    private val post = EventBuilder(Kind(20u), "the lake at dawn").tags(listOf(
        Tag.parse(listOf("title", "Alps in October")), Tag.parse(listOf("imeta", "url https://192.0.2.1/a.jpg", "m image/jpeg", "dim 1200x800")),
    )).signWithKeys(alice)
    private val postId = post.id().toHex()

    @Before fun store() {
        MediaReveals.resetForTests()
        runBlocking { engine.save(post) }
    }

    @After fun close() {
        runBlocking { engine.close() }
        dir.deleteRecursively()
    }

    @Test
    fun aQuoteOfAPicturePostWritesAnNeventOfKind20ThatDecodesBack() = runBlocking {
        val quote = engine.eventById(NostrPublishRepository(engine).quote("look", NoteMapper.note(post)!!).eventId)!!
        assertEquals(1, quote.kind().asU16().toInt())
        assertEquals(listOf(listOf("q", postId, "", author), listOf("p", author)), quote.tags().toVec().map { it.asVec() })
        val nevent = Nip19Event.fromNostrUri(quote.content().substringAfterLast("\n"))
        assertEquals(postId, nevent.eventId().toHex())
        assertEquals(author, nevent.author()?.toHex())
        assertEquals(20, nevent.kind()?.asU16()?.toInt())
        // and back through bech32 alone, as another client reads the link
        assertEquals(20, Nip19Event.fromBech32(nevent.toBech32()).kind()?.asU16()?.toInt())
    }

    @Test
    fun theQuoteCardOfAPicturePostShowsItsTitleTextAndPicture() {
        val loader = QuoteLoader(NostrQuoteRepository(engine), NostrProfileRepository(engine))
        rule.setContent {
            CompositionLocalProvider(LocalQuoteLoader provides loader, LocalMediaSettings provides MediaSettings(mediaOnTap = false)) {
                MaterialTheme { QuoteCard(postId, emptyList(), emptyMap(), onOpenNote = {}, onOpenProfile = {}) }
            }
        }
        val p8 = postId.take(8)
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("quote-media-$p8"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Alps in October", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("note-title", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("the lake at dawn", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("quote-media-$p8", useUnmergedTree = true).assertIsDisplayed()
    }
}
