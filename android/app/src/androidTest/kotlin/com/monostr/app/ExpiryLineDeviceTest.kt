package com.monostr.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.feed.NoteUi
import com.monostr.nostr.model.Note
import com.monostr.nostr.model.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** NIP-40: the card says when a note disappears; a note without expiration has no such line. Stateless: the card with fakes. */
@RunWith(AndroidJUnit4::class)
class ExpiryLineDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val alice = "a".repeat(64)
    private fun nodes() = rule.onAllNodes(hasTestTag("note-expiry"), useUnmergedTree = true).fetchSemanticsNodes()

    private fun note(expiresAt: Long?) = Note("1".repeat(64), alice, "hello", 1000, 1, null, null, null, emptyList(), expiresAt = expiresAt)

    private fun set(expiresAt: Long?, detail: Boolean) {
        rule.setContent {
            MaterialTheme { NoteCard(NoteUi(note(expiresAt), Profile.empty(alice), Profile.empty(alice)), onOpen = {}, onOpenProfile = {}, onReply = {}, onLike = {}, onRepost = {}, detail = detail) }
        }
    }

    private fun text(): String =
        rule.onNodeWithTag("note-expiry", useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }

    @Test fun aListCardShowsWhenItDisappears() {
        set(System.currentTimeMillis() / 1000 + 7200, detail = false)
        rule.onNodeWithTag("note-expiry", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(text(), text().startsWith("Disappears in"))
    }

    @Test fun theFocusedNoteShowsItToo() {
        set(System.currentTimeMillis() / 1000 + 7200, detail = true)
        rule.onNodeWithTag("note-expiry", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(text(), text().startsWith("Disappears in"))
    }

    @Test fun anExpiredNoteSaysExpired() {
        set(System.currentTimeMillis() / 1000 - 10, detail = false)
        assertEquals("Expired", text())
    }

    @Test fun aNoteWithoutExpirationHasNoLine() {
        set(null, detail = false)
        rule.waitForIdle()
        assertEquals(0, nodes().size)
    }
}
