package com.monostr.app.ui.common

import androidx.annotation.VisibleForTesting
import com.monostr.nostr.model.MutedWords
import com.monostr.nostr.model.Note
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.util.concurrent.ConcurrentHashMap

/**
 * Backlog 130: muted words hide notes of accounts the user does not follow. Own notes and notes of followed accounts
 * always stay, and nothing is hidden while [follows] is unknown (null), so no note blinks away during the start.
 */
class WordMute(
    /** The entries as stored in the mute list. */
    val words: StateFlow<List<String>>,
    /** Pubkeys the user follows; null while the follow list is not known. */
    val follows: StateFlow<Set<String>?>,
    /** The logged-in user, whose notes are never hidden; null = no exemption. */
    val own: String?,
) {
    /** One word list with what it already found; replaced as a whole, so readers on other threads never see a mix. */
    private class Memo(val words: List<String>) {
        val matcher = MutedWords.matcher(words)
        // ConcurrentHashMap takes no null values: MISS stands for "matched, nothing found"
        val hits = ConcurrentHashMap<String, Any>()
        // hitText judges only the text it is given (a poll's options not included), so its answers live apart from hit's
        val texts = ConcurrentHashMap<String, Any>()
    }

    @Volatile private var memo = Memo(emptyList())

    /** How often a text was matched against the list (not answered from the memo); tests read it. */
    @VisibleForTesting
    @Volatile internal var textMatches = 0

    /** The memo of the current word list; a changed list starts an empty one, so a removed word frees its notes at once. */
    private fun current(): Memo {
        val w = words.value
        val m = memo
        if (m.words === w) return m
        return Memo(w).also { memo = it }
    }

    /** The stored entry that hides [note], else null. A repost is judged by the note it reposts. */
    fun hit(note: Note): String? {
        if (words.value.isEmpty()) return null
        val f = follows.value ?: return null
        if (exempt(note.author, f)) return null
        // a repost whose original is missing has no text of its own to judge
        val judged = note.repostOf ?: if (note.isRepost) return null else note
        // a followed account's note must never be hidden, not even when a stranger reposts it
        if (judged !== note && exempt(judged.author, f)) return null
        val m = current()
        if (m.matcher.empty) return null
        // the text match is remembered per note id; the follow check above runs on every call, so a follow counts at once
        return remembered(m.hits, m, note.id) { text(judged) }
    }

    /**
     * [hit] for a bare [author] and [text] of the event [id] (a notification); an unknown author or text hides
     * nothing. An event's text never changes, so the match is remembered by [id] like a note's.
     */
    fun hitText(id: String, author: String?, text: String?): String? {
        if (author == null || text.isNullOrEmpty() || words.value.isEmpty()) return null
        val f = follows.value ?: return null
        if (exempt(author, f)) return null
        val m = current()
        if (m.matcher.empty) return null
        return remembered(m.texts, m, id) { text }
    }

    /** The entry that hits the text of [id], matched once per word list; [MEMO_MAX] ids per map. */
    private inline fun remembered(map: ConcurrentHashMap<String, Any>, m: Memo, id: String, text: () -> String): String? {
        val found = map[id] ?: (m.matcher.hit(text()) ?: MISS).also {
            textMatches++
            if (map.size >= MEMO_MAX) map.clear()
            map[id] = it
        }
        return found as? String
    }

    private fun exempt(author: String, follows: Set<String>) = author == own || author in follows

    /**
     * What a note says: its text, for a poll the option labels too, for a picture or video post its title (backlog 135), for a
     * highlight its comment and passage together (backlog 137). Built once per note and word list ([remembered]).
     */
    private fun text(n: Note): String {
        // "\n" folds to a space in the matcher: a word cut at the seam stays two words, as with a poll's options
        n.highlight?.let { return listOfNotNull(it.comment, it.passage).joinToString("\n") }
        val options = n.poll?.options.orEmpty()
        if (options.isEmpty() && n.title == null) return n.content
        return (listOfNotNull(n.title, n.content) + options.map { it.label }).joinToString("\n")
    }

    /** Fires when the words or the follows change; not for the current values, which a list applies when it is built. */
    val changes: Flow<Unit> = merge(words.drop(1), follows.drop(1)).map { }

    /**
     * Fires when the rule lets notes go that it hid before: an entry left the list, or a known follow set gained an
     * account. A list that keeps only what it shows has lost those notes and must ask for them again (like an unmute).
     */
    val relaxed: Flow<Unit> = merge(
        flow {
            var last = words.value
            words.drop(1).collect { now ->
                if (last.isNotEmpty() && !now.containsAll(last)) emit(Unit)
                last = now
            }
        },
        flow {
            var last = follows.value
            follows.drop(1).collect { now ->
                // unknown to known hides, it frees nothing; the set is only read while words exist
                val before = last
                if (before != null && now != null && !before.containsAll(now)) emit(Unit)
                last = now
            }
        },
    )

    companion object {
        private val MISS = Any()
        private const val MEMO_MAX = 4000

        /** No words: hides nothing; safe to share, nothing can change it. */
        val OFF = WordMute(MutableStateFlow(emptyList()), MutableStateFlow(null), null)
    }
}
