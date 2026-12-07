package com.monostr.app.ui.common

import com.monostr.app.ui.feed.NoteUi
import com.monostr.nostr.model.Note

/** Spec 9.3: what a muted account takes out of a list — its notes, its reposts, and reposts of its notes (or articles) by others. */
object Muted {
    /** [notes] without what [muted] accounts wrote or reposted; [keep] (the focused note of a thread) always stays. */
    fun visible(notes: List<NoteUi>, muted: Set<String>, keep: String? = null): List<NoteUi> {
        if (muted.isEmpty()) return notes
        return notes.filter { n -> n.note.id == keep || !n.note.mutedBy(muted) }
    }
}

/** Whether a mute takes [this] out: its author, a repost's original author or, backlog 137, an author a highlight's source names (also of a reposted highlight). */
fun Note.mutedBy(muted: Set<String>): Boolean =
    author in muted || repostedPubkey in muted || sourceMuted(muted) || repostOf?.sourceMuted(muted) == true

/**
 * Backlog 137: whether this highlight's source is by a muted account, so its words do not come back through someone else's
 * highlight: the `a` coordinate's pubkey, the `e` source's author hint or a `p` tag not marked `mention` ([com.monostr.nostr.model.Highlight.sourceAuthors],
 * also in a quote card, which has no [Note.quoteAuthor]), [Note.quoteAuthor] or, once the source is loaded, its author [loaded].
 * A forged tag can only hide.
 * False for anything but a highlight: a kind 1 is judged by its own author, its quote card on its own.
 */
fun Note.sourceMuted(muted: Set<String>, loaded: String? = null): Boolean {
    val h = highlight ?: return false
    return quoteAuthor in muted || loaded in muted || h.sourceAuthors.any { it in muted }
}
