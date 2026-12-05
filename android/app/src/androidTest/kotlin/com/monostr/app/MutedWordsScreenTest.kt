package com.monostr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.ui.settings.MutedWordsContent
import com.monostr.app.ui.settings.MutedWordsController
import com.monostr.nostr.model.MutedWords
import com.monostr.nostr.repo.ListOutcome
import com.monostr.nostr.repo.ListState
import com.monostr.nostr.repo.MuteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Backlog 130: the Muted words page adds, refuses a duplicate, removes, and is read-only when the list cannot be written. */
@RunWith(AndroidJUnit4::class)
class MutedWordsScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun stop() = scope.cancel()

    /** Only the word part of the list is real; the rest is never asked by this page. */
    private class WordsOnly(writable: Boolean) : MuteRepository {
        override val muted = MutableStateFlow<Set<String>>(emptySet())
        override val mutedThreads = MutableStateFlow<Set<String>>(emptySet())
        override val mutedWords = MutableStateFlow<List<String>>(emptyList())
        override val mutedNewestFirst: Flow<List<String>> = emptyFlow()
        override val mutedThreadsNewestFirst: Flow<List<String>> = emptyFlow()
        override val state: StateFlow<ListState> = MutableStateFlow(ListState(writable = writable, loaded = true))
        override suspend fun ensureLoaded(interactive: Boolean) {}
        override suspend fun mute(pubkey: String) = ListOutcome.Ok
        override suspend fun unmute(pubkey: String) = ListOutcome.Ok
        override suspend fun muteThread(rootId: String) = ListOutcome.Ok
        override suspend fun unmuteThread(rootId: String) = ListOutcome.Ok
        override suspend fun muteWord(text: String): ListOutcome { mutedWords.value = listOf(MutedWords.normalize(text)!!) + mutedWords.value; return ListOutcome.Ok }
        override suspend fun unmuteWord(stored: String): ListOutcome { mutedWords.value -= stored; return ListOutcome.Ok }
        override fun clear() {}
    }

    private fun show(repo: MuteRepository, height: androidx.compose.ui.unit.Dp? = null) {
        val controller = MutedWordsController(repo, scope).also { it.start() }
        rule.setContent {
            MaterialTheme {
                val state by controller.state.collectAsStateWithLifecycle()
                Box(if (height != null) Modifier.height(height) else Modifier) {
                    MutedWordsContent(state, controller::setInput, controller::add, controller::remove, controller::clearMessage, onBack = {})
                }
            }
        }
    }

    @Test
    fun addRefuseDuplicateAndRemove() {
        show(WordsOnly(writable = true))
        rule.onNodeWithText(ctx.getString(R.string.muted_words_empty)).assertIsDisplayed()
        rule.onNodeWithTag("muted-words-add").assertIsNotEnabled()

        rule.onNodeWithTag("muted-words-field").performTextInput("Free  Sats")
        rule.onNodeWithTag("muted-words-add").assertIsEnabled().performClick()
        rule.onNodeWithText("free sats").assertIsDisplayed()
        // the field is empty again
        rule.onNodeWithTag("muted-words-field").assertTextContains("0/${MutedWords.MAX_LENGTH}")

        rule.onNodeWithTag("muted-words-field").performTextInput("free sats")
        rule.onNodeWithTag("muted-words-add").performClick()
        rule.onNodeWithText(ctx.getString(R.string.muted_words_duplicate)).assertIsDisplayed()
        rule.onNodeWithTag("muted-word-remove-1").assertDoesNotExist()

        rule.onNodeWithTag("muted-word-remove-0").performClick()
        rule.onNodeWithText(ctx.getString(R.string.muted_words_empty)).assertIsDisplayed()
    }

    @Test
    fun anUnwritableListDisablesTheControls() {
        show(WordsOnly(writable = false).also { it.mutedWords.value = listOf("Airdrop") })
        rule.onNodeWithTag("muted-words-field").assertIsNotEnabled()
        rule.onNodeWithTag("muted-words-add").assertIsNotEnabled()
        rule.onNodeWithTag("muted-word-remove-0").assertIsNotEnabled()
        rule.onNodeWithText(ctx.getString(R.string.mute_read_only)).assertIsDisplayed()
    }

    @Test
    fun aNewWordShowsAtTheTopOfAScrolledList() {
        val repo = WordsOnly(writable = true).also { r -> r.mutedWords.value = (1..12).map { "word%02d".format(it) } }
        show(repo, height = 640.dp)
        rule.onNodeWithTag("muted-words-field").performTextInput("zzfresh")
        rule.onNodeWithTag("muted-words-add").performClick()
        rule.onNodeWithText("zzfresh").assertIsDisplayed()
        rule.onNodeWithTag("muted-words-field").performTextInput("zzfresh2")
        rule.onNodeWithTag("muted-words-add").performClick()
        rule.onNodeWithText("zzfresh2").assertIsDisplayed()
    }
}
