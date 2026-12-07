package com.monostr.app.ui

import com.monostr.app.ui.common.NoteDeletions
import com.monostr.app.ui.common.NoteVisibility
import com.monostr.app.ui.common.PowFilter
import com.monostr.app.ui.common.WordMute
import com.monostr.app.ui.feed.NoteUi
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Poll
import com.monostr.nostr.model.PollOption
import com.monostr.nostr.model.Profile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WordMuteTest {
    private val own = "e".repeat(64)
    private val friend = "b".repeat(64)
    private val stranger = "c".repeat(64)
    private val other = "d".repeat(64)
    private fun ui(n: Note) = NoteUi(n, Profile.empty(n.author), Profile.empty(n.repostOf?.author ?: n.author))

    private val words = MutableStateFlow(listOf("casino"))
    private val follows = MutableStateFlow<Set<String>?>(setOf(friend))
    private val mute = WordMute(words, follows, own)
    private val muted = MutableStateFlow<Set<String>>(emptySet())
    private val v = NoteVisibility(NoteDeletions(), muted, words = mute)

    private val spam = note('1', author = stranger, content = "Best casino in town")
    private val clean = note('2', author = stranger, content = "Good morning")
    private val fromFriend = note('3', author = friend, content = "That casino closed")
    private val fromMe = note('4', author = own, content = "I hate the casino ads")

    private fun ids(l: List<NoteUi>) = l.map { it.note.id.first() }

    @Test
    fun `a stranger's note with a muted word is hidden, a followed account's and an own one stay`() {
        assertEquals("casino", mute.hit(spam))
        assertNull(mute.hit(clean))
        assertNull(mute.hit(fromFriend))
        assertNull(mute.hit(fromMe))
        assertEquals(listOf('2', '3', '4'), ids(v.visible(listOf(spam, clean, fromFriend, fromMe).map(::ui))))
    }

    @Test
    fun `nothing is hidden while the follow list is unknown`() {
        val unknown = WordMute(words, MutableStateFlow(null), own)
        assertNull(unknown.hit(spam))
        val vis = NoteVisibility(NoteDeletions(), muted, words = unknown)
        assertEquals(listOf('1', '2'), ids(vis.visible(listOf(spam, clean).map(::ui))))
        assertTrue(vis.wordHidden(listOf(spam, clean).map(::ui)).isEmpty())
    }

    @Test
    fun `with an empty word list nothing is hidden`() {
        assertNull(WordMute.OFF.hit(spam))
        assertNull(WordMute.OFF.hitText("n1", stranger, "casino"))
        val list = listOf(spam, clean).map(::ui)
        assertEquals(list, NoteVisibility(NoteDeletions(), muted).visible(list))
        words.value = emptyList()
        assertEquals(list, v.visible(list))
        assertTrue(v.wordHidden(list).isEmpty())
    }

    @Test
    fun `a repost by a followed account stays, a stranger's repost of a stranger's hit is hidden, a stranger's repost of a followed account's note stays`() {
        val byFriend = repostOf(spam, by = friend, createdAt = 5)
        val byStranger = repostOf(spam, by = other, createdAt = 6)
        val ofFriend = repostOf(fromFriend, by = other, createdAt = 7)
        val ofMine = repostOf(fromMe, by = other, createdAt = 8)
        assertNull(mute.hit(byFriend))
        assertEquals("casino", mute.hit(byStranger))
        assertNull(mute.hit(ofFriend))
        assertNull(mute.hit(ofMine))
        assertEquals(listOf('5', '7', '8'), v.visible(listOf(byFriend, byStranger, ofFriend, ofMine).map(::ui)).map { it.note.id.last() })
    }

    @Test
    fun `a repost whose original is missing stays`() {
        val bare = Note("9".repeat(64), stranger, "casino", 10, 6, null, null, null, emptyList(), repostedId = spam.id)
        assertNull(mute.hit(bare))
    }

    @Test
    fun `a poll is judged by its options too`() {
        val poll = note('5', author = stranger, content = "Where tonight?")
            .copy(kind = 1068, poll = Poll(listOf(PollOption("a", "Home"), PollOption("b", "The casino")), false, null, emptyList()))
        assertEquals("casino", mute.hit(poll))
        val plain = poll.copy(id = "6".repeat(64), poll = Poll(listOf(PollOption("a", "Home"), PollOption("b", "Bar")), false, null, emptyList()))
        assertNull(mute.hit(plain))
    }

    @Test
    fun `a poll's note and its notification text are remembered apart, in either order`() {
        val options = Poll(listOf(PollOption("a", "Home"), PollOption("b", "The casino")), false, null, emptyList())
        val poll = note('7', author = stranger, content = "Where tonight?").copy(kind = 1068, poll = options)
        assertNull(mute.hitText(poll.id, stranger, poll.content))
        assertEquals("casino", mute.hit(poll))
        val other = note('8', author = stranger, content = "Where tonight?").copy(kind = 1068, poll = options)
        assertEquals("casino", mute.hit(other))
        assertNull(mute.hitText(other.id, stranger, other.content))
    }

    @Test
    fun `a note without text stays`() {
        assertNull(mute.hit(note('7', author = stranger, content = "")))
        assertNull(mute.hitText("n2", stranger, null))
        assertNull(mute.hitText("n3", stranger, ""))
    }

    @Test
    fun `hitText applies the same rule to a bare author and text`() {
        assertEquals("casino", mute.hitText("n4", stranger, "a casino"))
        assertNull(mute.hitText("n5", friend, "a casino"))
        assertNull(mute.hitText("n6", own, "a casino"))
        assertNull(mute.hitText("n7", stranger, "a cafe"))
        assertNull(WordMute(words, MutableStateFlow(null), own).hitText("n8", stranger, "a casino"))
    }

    @Test
    fun `keep stays`() {
        val list = listOf(spam, clean).map(::ui)
        assertEquals(listOf('1', '2'), ids(v.visible(list, keep = spam.id)))
        assertFalse(spam.id in v.wordHidden(list, keep = spam.id))
        assertTrue(spam.id in v.wordHidden(list))
    }

    @Test
    fun `wordHidden leaves out notes an account mute already hides`() {
        muted.value = setOf(stranger)
        assertTrue(v.wordHidden(listOf(spam, clean).map(::ui)).isEmpty())
    }

    @Test
    fun `removing the word brings the note back and changes fires`() = runTest {
        val list = listOf(spam, clean).map(::ui)
        assertEquals(listOf('2'), ids(v.visible(list)))
        val fired = ArrayList<Unit>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { v.changes.collect { fired += it } }
        words.value = emptyList()
        assertEquals(1, fired.size)
        assertEquals(listOf('1', '2'), ids(v.visible(list)))
        // a new word list must not reuse what the old one remembered
        words.value = listOf("morning")
        assertEquals(listOf('1'), ids(v.visible(list)))
        job.cancel()
    }

    @Test
    fun `a follow brings the note back, an unfollow hides it, changes fires both times`() = runTest {
        val list = listOf(spam).map(::ui)
        assertEquals(emptyList<Char>(), ids(v.visible(list)))
        val fired = ArrayList<Unit>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { v.changes.collect { fired += it } }
        follows.value = setOf(friend, stranger)
        assertEquals(listOf('1'), ids(v.visible(list)))
        follows.value = setOf(friend)
        assertEquals(emptyList<Char>(), ids(v.visible(list)))
        assertEquals(2, fired.size)
        job.cancel()
    }

    @Test
    fun `visibleAnyPow does not apply the word rule`() =
        assertEquals(listOf('1', '2'), ids(v.visibleAnyPow(listOf(spam, clean).map(::ui))))

    @Test
    fun `withoutThreadMute keeps the word rule`() =
        assertEquals(listOf('2'), ids(v.withoutThreadMute().visible(listOf(spam, clean).map(::ui))))

    @Test
    fun `a note the proof of work filter hides is no word placeholder, powKeep makes it one`() {
        val pow = NoteVisibility(NoteDeletions(), muted, MutableStateFlow(PowFilter(20, emptySet())), words = mute)
        val list = listOf(spam, clean).map(::ui)
        assertTrue(pow.wordHidden(list).isEmpty())
        assertEquals(setOf(spam.id), pow.wordHidden(list, powKeep = setOf(spam.id)).keys)
    }

    @Test
    fun `wordHidden names the first entry that hit`() {
        words.value = listOf("casino", "airdrop")
        val n = note('8', author = stranger, content = "airdrop casino")
        val hidden = v.wordHidden(listOf(ui(n), ui(clean)))
        assertEquals(setOf(n.id), hidden.keys)
        assertEquals("casino", hidden.getValue(n.id).word)
        assertEquals(n, hidden.getValue(n.id).note.note)
    }

    @Test
    fun `a muted word only in a picture post's title hides it and is named`() {
        val stranger = "9".repeat(64)
        val pic = Note("6".repeat(64), stranger, "a nice view", 1000, 20, null, null, null, emptyList(), title = "Casino night")
        val words = WordMute(MutableStateFlow(listOf("casino")), MutableStateFlow(emptySet()), "e".repeat(64))
        val v = NoteVisibility(NoteDeletions(), MutableStateFlow(emptySet()), words = words)
        assertTrue(v.visible(listOf(ui(pic))).isEmpty())
        assertEquals("casino", v.wordHidden(listOf(ui(pic)))[pic.id]?.word)
    }

    // backlog 137: comment and passage are judged together, by the same rule as a note
    private val secret = WordMute(MutableStateFlow(listOf("secret")), follows, own)

    @Test
    fun `a muted word in the passage hides a highlight`() {
        assertEquals("secret", secret.hit(highlight('1', stranger, passage = "the secret is out", comment = "good read")))
    }

    @Test
    fun `in the comment too`() {
        assertEquals("secret", secret.hit(highlight('1', stranger, passage = "the plan is out", comment = "a secret plan")))
    }

    @Test
    fun `a word split across the comment's end and the passage's start is no hit`() {
        assertNull(secret.hit(highlight('1', stranger, passage = "ret of it", comment = "the sec")))
        assertNull(secret.hit(highlight('2', stranger, passage = "nothing here", comment = null)))
    }

    @Test
    fun `a followed author's highlight stays`() {
        assertNull(secret.hit(highlight('1', friend, passage = "the secret is out", comment = "a secret")))
    }

    @Test
    fun `a stranger's kind 16 of a highlight is judged by its passage`() {
        val h = highlight('1', other, passage = "the secret is out")
        assertEquals("secret", secret.hit(genericRepostOf(h, by = stranger, createdAt = 5)))
        assertNull(secret.hit(genericRepostOf(h, by = friend, createdAt = 6)))
        val vis = NoteVisibility(NoteDeletions(), muted, words = secret)
        assertEquals(emptyList<Char>(), ids(vis.visible(listOf(ui(h), ui(genericRepostOf(h, by = stranger, createdAt = 5))))))
    }

    @Test
    fun `a plain note is judged by its content as before`() {
        assertEquals("secret", secret.hit(note('1', author = stranger, content = "a secret")))
        // a kind 1's displayContent is its content without media urls: never judged on its own
        assertNull(secret.hit(note('2', author = stranger, content = "hello").copy(displayContent = "secret")))
    }
}
