package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.ui.common.uiText
import com.monostr.app.ui.settings.MutedWordsController
import com.monostr.nostr.repo.ListOutcome
import kotlinx.coroutines.CompletableDeferred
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

@OptIn(ExperimentalCoroutinesApi::class)
class MutedWordsControllerTest {
    private fun TestScope.eager(): CoroutineScope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    @Test
    fun `add writes the normalized word and clears the field`() = runTest {
        val mute = FakeMute()
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("Free  Sats "); c.add(); runCurrent()
        assertEquals(listOf("Free  Sats "), mute.mutedWordCalls)
        assertEquals("", c.state.value.input)
        assertEquals(listOf("free sats"), c.state.value.words)
    }

    @Test
    fun `a blank field adds nothing`() = runTest {
        val mute = FakeMute()
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("   "); c.add(); runCurrent()
        assertTrue(mute.mutedWordCalls.isEmpty())
        assertFalse(c.state.value.canAdd)
    }

    @Test
    fun `a duplicate in another spelling is refused with the hint and nothing is written`() = runTest {
        val mute = FakeMute()
        mute.mutedWords.value = listOf("Airdrop ")
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("airdrop"); c.add(); runCurrent()
        assertTrue(mute.mutedWordCalls.isEmpty())
        assertEquals(uiText(R.string.muted_words_duplicate), c.state.value.hint)
        assertEquals("airdrop", c.state.value.input)
        c.setInput("airdro")
        assertNull(c.state.value.hint)
    }

    @Test
    fun `the 101st word is refused`() = runTest {
        val mute = FakeMute()
        mute.mutedWords.value = (1..100).map { "word$it" }
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        assertTrue(c.state.value.full)
        c.setInput("one more")
        assertFalse(c.state.value.canAdd)
        c.add(); runCurrent()
        assertTrue(mute.mutedWordCalls.isEmpty())
        assertEquals(uiText(R.string.muted_words_full), c.state.value.hint)
    }

    @Test
    fun `input is cut to 50 code points`() = runTest {
        val c = MutedWordsController(FakeMute(), eager())
        c.setInput("a".repeat(80))
        assertEquals(50, c.state.value.input.length)
        // an emoji is one code point: 50 of them are 100 chars and stay whole
        c.setInput("😀".repeat(60))
        assertEquals(50, c.state.value.input.codePointCount(0, c.state.value.input.length))
        assertEquals(100, c.state.value.input.length)
    }

    @Test
    fun `remove passes the stored value`() = runTest {
        val mute = FakeMute()
        mute.mutedWords.value = listOf("Airdrop", "casino")
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.remove("Airdrop"); runCurrent()
        assertEquals(listOf("Airdrop"), mute.unmutedWordCalls)
        assertEquals(listOf("casino"), c.state.value.words)
    }

    @Test
    fun `a failed write shows the message`() = runTest {
        val mute = FakeMute(outcome = ListOutcome.PublishFailed)
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("spam"); c.add(); runCurrent()
        assertEquals(uiText(R.string.error_send_failed), c.state.value.message)
        c.clearMessage()
        assertNull(c.state.value.message)
    }

    @Test
    fun `a failed add puts the typed text back, unless something new was typed`() = runTest {
        val mute = FakeMute(outcome = ListOutcome.PublishFailed)
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("Free Sats"); c.add(); runCurrent()
        assertEquals("Free Sats", c.state.value.input)
        mute.gate = CompletableDeferred()
        c.add(); runCurrent()
        assertEquals("", c.state.value.input)
        c.setInput("casino")
        mute.gate!!.complete(Unit); runCurrent()
        assertEquals("casino", c.state.value.input)
    }

    @Test
    fun `a word that is written counts once for the full list`() = runTest {
        val mute = FakeMute()
        mute.mutedWords.value = (1..98).map { "word$it" }
        mute.gate = CompletableDeferred()
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        // the list shows the 99th at once while its publish still runs: it must not count twice
        c.setInput("word99"); c.add(); runCurrent()
        c.setInput("word100"); c.add(); runCurrent()
        assertNull(c.state.value.hint)
        assertEquals(listOf("word99", "word100"), mute.mutedWordCalls)
    }

    @Test
    fun `input that grows past 50 code points in lower case says so`() = runTest {
        val c = MutedWordsController(FakeMute(), eager())
        c.start(); runCurrent()
        // the dotted capital I becomes two code points in lower case
        c.setInput("\u0130".repeat(50))
        assertFalse(c.state.value.canAdd)
        assertEquals(uiText(R.string.muted_words_too_long), c.state.value.hint)
        c.setInput("\u0130".repeat(20))
        assertNull(c.state.value.hint)
        assertTrue(c.state.value.canAdd)
    }

    @Test
    fun `an unreadable list is read-only`() = runTest {
        val mute = FakeMute(writable = false)
        val c = MutedWordsController(mute, eager())
        assertFalse(c.state.value.readOnly)
        c.start(); runCurrent()
        assertTrue(c.state.value.readOnly)
        c.setInput("spam")
        assertFalse(c.state.value.canAdd)
    }

    @Test
    fun `a second add of the same word while the write runs writes once`() = runTest {
        val mute = FakeMute()
        mute.gate = CompletableDeferred()
        val c = MutedWordsController(mute, eager())
        c.start(); runCurrent()
        c.setInput("spam"); c.add()
        c.setInput("Spam"); c.add(); runCurrent()
        assertEquals(1, mute.mutedWordCalls.size)
        mute.gate!!.complete(Unit); runCurrent()
        assertEquals(listOf("spam"), c.state.value.words)
    }
}
