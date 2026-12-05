package com.monostr.app.ui.common

import com.monostr.app.session.Ready
import com.monostr.app.ui.report.ReportActions
import com.monostr.app.ui.report.ReportTarget
import com.monostr.nostr.model.Note
import com.monostr.nostr.repo.ListState
import com.monostr.nostr.repo.MuteRepository

/** The note menu of a screen (spec 2 and 9.4), built the same way on every screen; «Report» is wired here, for every screen at once. */
fun Ready.noteMenu(
    delete: (Note) -> Unit,
    mute: (Note) -> Unit,
    muteThread: (Note) -> Unit = {},
    unmuteThread: (Note) -> Unit = {},
): NoteMenu = noteMenu(
    link = publish::noteLink,
    hasServerPictures = { pictures.candidates(it).isNotEmpty() },
    list = this.mute,
    reports = reports,
    self = pubkey,
    delete = delete,
    mute = mute,
    muteThread = muteThread,
    unmuteThread = unmuteThread,
)

/** [Ready.noteMenu] from its parts, so the menu's rules can be tested without a session. */
internal fun noteMenu(
    link: suspend (Note) -> String,
    hasServerPictures: (Note) -> Boolean,
    list: MuteRepository,
    reports: ReportActions,
    self: String,
    delete: (Note) -> Unit,
    mute: (Note) -> Unit,
    muteThread: (Note) -> Unit = {},
    unmuteThread: (Note) -> Unit = {},
): NoteMenu = NoteMenu(
    link = link,
    delete = delete,
    hasServerPictures = hasServerPictures,
    mute = mute,
    canMute = { offersMute(it.author, self, list.state.value) },
    muteThread = muteThread,
    unmuteThread = unmuteThread,
    threadMuted = { it.threadKey() in list.mutedThreads.value },
    canMuteThread = { list.state.value.let { l -> l.writable || !l.loaded } },
    // backlog 132: the session's one sheet host shows it, whichever screen the menu is on
    report = { reports.open(ReportTarget(it.author, it.id)) },
    canReport = { reports.available(it.author) },
)

/**
 * Spec 9.1: own notes are never muted; a list known to be read-only offers nothing. A list not loaded
 * yet (Amber before an interactive load, offline at start) still offers it: the write loads it first
 * and reports through [MuteActions] when it cannot.
 */
fun offersMute(author: String, self: String, list: ListState): Boolean = author != self && (list.writable || !list.loaded)
