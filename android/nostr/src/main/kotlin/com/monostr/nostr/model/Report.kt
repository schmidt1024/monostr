package com.monostr.nostr.model

import com.monostr.nostr.Npub
import rust.nostr.sdk.EventId
import rust.nostr.sdk.Nip19Event

/** Why a user reports; [tag] is the value on the wire that the operator's tool reads. */
enum class ReportReason(val tag: String) { SPAM("spam"), ILLEGAL("illegal"), HARASSMENT("harassment"), OTHER("other") }

/**
 * A private report to the project account: [account] (64 hex pubkey) and optionally one [noteId] (64 hex event id).
 * Ids only, never a note's text: the operator must not receive content the sender has not chosen to share.
 * The format is parsed by a Node tool, so tags and content lines are exact.
 */
data class Report(val account: String, val noteId: String?, val reason: ReportReason, val comment: String = "") {
    init {
        require(Hex64.isValid(account)) { "account must be 64 lowercase hex" }
        require(noteId == null || Hex64.isValid(noteId)) { "noteId must be 64 lowercase hex" }
    }

    /** What «already reported» compares: the account, or the account and the note. */
    val key: String get() = if (noteId == null) account else "$account:$noteId"

    /** Rumor tags; the reported account and note carry their own tag names so no `p` or `e` points at them. */
    fun tags(project: String): List<List<String>> = buildList {
        add(listOf("p", project))
        add(listOf("report", reason.tag))
        add(listOf("reported", account))
        if (noteId != null) add(listOf("reported-note", noteId))
    }

    /** Lines joined by `\n`, no trailing newline; the comment line is left out when empty. */
    fun content(): String = buildList {
        add("Report: ${reason.tag}")
        add("Account: nostr:${Npub.encode(account)}")
        if (noteId != null) add("Note: ${Nip19Event(EventId.parse(noteId), null, null, emptyList()).toNostrUri()}")
        val c = comment(comment)
        if (c.isNotEmpty()) add(c)
    }.joinToString("\n")

    companion object {
        const val MAX_COMMENT = 280

        /** Trimmed and cut to [MAX_COMMENT] code points (never in the middle of a surrogate pair). */
        fun comment(raw: String): String {
            val t = raw.trim()
            if (t.codePointCount(0, t.length) <= MAX_COMMENT) return t
            return t.substring(0, t.offsetByCodePoints(0, MAX_COMMENT)).trim()
        }
    }
}
