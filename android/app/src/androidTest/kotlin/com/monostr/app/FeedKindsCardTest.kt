package com.monostr.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.feed.NoteUi
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.media.MediaSettings
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.NoteMedia
import com.monostr.nostr.model.Poll
import com.monostr.nostr.model.PollOption
import com.monostr.nostr.model.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Backlog 135: the note card draws a picture post with its title and gallery (Reply, Repost and Quote offered), a generic repost of an article as the
 * reposted line above the article's card (no actions of its own: a tap goes to the article, not to the kind 16), and a
 * generic repost of a poll as the poll card. Stateless: the card with fakes, no session, no relay.
 */
@RunWith(AndroidJUnit4::class)
class FeedKindsCardTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()

    @Before fun resetReveals() { MediaReveals.resetForTests() }

    private fun set(ui: NoteUi, detail: Boolean = false, onOpen: () -> Unit = {}, onLike: () -> Unit = {}, onRepost: () -> Unit = {}, opened: MutableList<String> = ArrayList()) {
        val uris = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        rule.setContent {
            CompositionLocalProvider(LocalMediaSettings provides MediaSettings(mediaOnTap = false), LocalUriHandler provides uris) {
                MaterialTheme { NoteCard(ui, onOpen = onOpen, onOpenProfile = {}, onReply = {}, onLike = onLike, onRepost = onRepost, detail = detail) }
            }
        }
    }

    // TEST-NET-1 addresses (RFC 5737): the pictures stay «loading», nothing is fetched
    private val picture = Note(
        "1".repeat(64), alice, "A walk", 1000, 20, null, null, null, emptyList(),
        media = listOf(NoteMedia("https://192.0.2.1/a.jpg", NoteMedia.Kind.IMAGE), NoteMedia("https://192.0.2.1/b.jpg", NoteMedia.Kind.IMAGE)),
        title = "Alps in October with a title far too long for one line of a narrow card, it goes on and on and on",
    )

    @Test
    fun aPicturePostShowsItsTitleInOneLineAndItsGallery() {
        set(NoteUi(picture, Profile.empty(alice), Profile.empty(alice)))
        rule.onNodeWithTag("note-title", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(picture.title!!, useUnmergedTree = true).assertIsDisplayed()
        val title = rule.onNodeWithTag("note-title", useUnmergedTree = true).fetchSemanticsNode()
        val text = rule.onNodeWithTag("note-text-11111111", useUnmergedTree = true).fetchSemanticsNode()
        // above the text
        assertTrue(title.boundsInRoot.bottom <= text.boundsInRoot.top)
        // exactly one line, cut with an ellipsis (the title is longer than the card is wide)
        val layout = layoutOf(title)
        assertEquals(1, layout.lineCount)
        assertTrue(layout.hasVisualOverflow)
        rule.onNodeWithTag("note-media-11111111-0").assertIsDisplayed()
        assertEquals(1, nodes("note-media-11111111-1").size)
    }

    private fun layoutOf(node: androidx.compose.ui.semantics.SemanticsNode): androidx.compose.ui.text.TextLayoutResult {
        val results = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    fun aPicturePostOffersReplyRepostQuoteLikeTipAndBookmark() {
        set(NoteUi(picture, Profile.empty(alice), Profile.empty(alice)))
        for (action in listOf("reply", "repost", "like", "tip", "bookmark")) assertEquals(action, 1, nodes("note-$action-11111111").size)
        rule.onNodeWithTag("note-repost-11111111").performClick()
        rule.onNodeWithTag("action-repost").assertIsDisplayed()
        rule.onNodeWithTag("action-quote").assertIsDisplayed()
    }

    @Test
    fun aTitleTheTextAlreadyStartsWithIsNotShownTwice() {
        val caption = picture.copy(title = "Alps in October", content = "Alps in October\nwith snow", displayContent = "  Alps in October\nwith snow")
        set(NoteUi(caption, Profile.empty(alice), Profile.empty(alice)))
        assertEquals(0, nodes("note-title").size)
        assertEquals(1, nodes("note-text-11111111").size)
    }

    @Test
    fun aCommentUnderAPicturePostOffersReply() {
        val underMedia = Note("5".repeat(64), bob, "nice", 1100, 1111, null, picture.id, null, emptyList(), commentRootId = picture.id, commentRootKind = 20)
        set(NoteUi(underMedia, Profile.empty(bob), Profile.empty(bob)))
        assertEquals(1, nodes("note-like-55555555").size)
        assertEquals(1, nodes("note-reply-55555555").size)
    }

    @Test
    fun aCommentUnderANoteOffersReply() {
        // backlog 139: a reply bridged from the Fediverse, a 1111 whose root is a kind 1 note
        val underNote = Note("7".repeat(64), bob, "from afar", 1100, 1111, null, "4".repeat(64), null, emptyList(), commentRootId = "4".repeat(64), commentRootKind = 1, commentRootAuthor = alice)
        set(NoteUi(underNote, Profile.empty(bob), Profile.empty(bob)))
        assertEquals(1, nodes("note-like-77777777").size)
        assertEquals(1, nodes("note-reply-77777777").size)
    }

    @Test
    fun aCommentThatNamesNoRootOffersNoReply() {
        val loose = Note("9".repeat(64), bob, "lost", 1100, 1111, null, null, null, emptyList())
        set(NoteUi(loose, Profile.empty(bob), Profile.empty(bob)))
        assertEquals(1, nodes("note-like-99999999").size)
        assertEquals(0, nodes("note-reply-99999999").size)
    }

    @Test
    fun aCommentUnderAPollOffersReply() {
        val underPoll = Note("6".repeat(64), bob, "pizza!", 1100, 1111, null, "3".repeat(64), null, emptyList(), commentRootId = "3".repeat(64), commentRootKind = 1068)
        set(NoteUi(underPoll, Profile.empty(bob), Profile.empty(bob)))
        assertEquals(1, nodes("note-reply-66666666").size)
    }

    /** Android's regex engine (ICU) is not the desktop JDK's: the title is mapped here, on the device, where a flag it does not know would throw. */
    @Test
    fun aSignedPictureEventMapsWithItsTitleTidiedOnTheDevice() {
        val keys = rust.nostr.sdk.Keys.generate()
        val event = rust.nostr.sdk.EventBuilder(rust.nostr.sdk.Kind(20u), "a view").tags(
            listOf(listOf("title", "  Alps in\u00A0October\n\u2028at  dawn "), listOf("imeta", "url https://192.0.2.1/a.jpg", "m image/jpeg")).map { rust.nostr.sdk.Tag.parse(it) },
        ).signWithKeys(keys)
        val note = com.monostr.nostr.model.NoteMapper.note(event)
        assertEquals("Alps in October at dawn", note?.title)
    }

    @Test
    fun aNoteWithoutATitleShowsNoTitleRow() {
        set(NoteUi(picture.copy(title = null), Profile.empty(alice), Profile.empty(alice)))
        assertEquals(0, nodes("note-title").size)
    }

    @Test
    fun anArticleRepostShowsTheRepostedLineAndTheArticleCardWithoutActions() {
        val repost = Note("2".repeat(64), bob, "", 1100, 16, null, null, null, emptyList(), addressRef = AddressRef(30023, alice, "my-article"))
        var opened = 0
        var acted = 0
        val uris = ArrayList<String>()
        set(NoteUi(repost, Profile.empty(bob).copy(name = "bobby"), Profile.empty(bob)), onOpen = { opened++ }, onLike = { acted++ }, onRepost = { acted++ }, opened = uris)
        rule.onNodeWithText(ctx.getString(R.string.note_reposted_by, "bobby"), useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("repost-address", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(1, nodes("address-card-my-artic").size)
        assertEquals(0, nodes("note-repost-missing-22222222").size)
        // no action row and no counts of the kind 16's own
        assertEquals(0, nodes("note-like-22222222").size)
        assertEquals(0, nodes("note-repost-22222222").size)
        assertEquals(0, nodes("note-reply-22222222").size)
        // a tap opens the article as the card of a quoted naddr does (no reader here: its web link), never the kind 16's thread
        rule.onNodeWithTag("address-card-my-artic", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(0, opened)
        assertEquals(0, acted)
        assertEquals(1, uris.size)
        assertTrue(uris.single(), uris.single().contains("naddr1"))
    }

    @Test
    fun anArticleRepostInTheDetailViewIsTheSameCard() {
        val repost = Note("2".repeat(64), bob, "", 1100, 16, null, null, null, emptyList(), addressRef = AddressRef(30023, alice, "my-article"))
        set(NoteUi(repost, Profile.empty(bob).copy(name = "bobby"), Profile.empty(bob)), detail = true)
        rule.onNodeWithTag("repost-address", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, nodes("note-like-22222222").size)
        assertEquals(0, nodes("note-repost-missing-22222222").size)
    }

    @Test
    fun aGenericRepostOfAPollShowsThePollCard() {
        val poll = Note(
            "3".repeat(64), alice, "Lunch?", 1000, 1068, null, null, null, emptyList(),
            poll = Poll(listOf(PollOption("o1", "Pizza"), PollOption("o2", "Soup")), multiple = false, endsAt = null, relays = emptyList()),
        )
        val repost = Note("4".repeat(64), bob, "", 1100, 16, null, null, poll, emptyList(), repostedId = poll.id, repostedKind = 1068)
        set(NoteUi(repost, Profile.empty(bob).copy(name = "bobby"), Profile.empty(alice)))
        rule.onNodeWithText(ctx.getString(R.string.note_reposted_by, "bobby"), useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("poll-33333333").assertIsDisplayed()
        rule.onNodeWithText("Pizza", useUnmergedTree = true).assertIsDisplayed()
        // the poll is the original: its actions stay
        assertEquals(1, nodes("note-like-33333333").size)
    }
}
