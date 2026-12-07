package com.monostr.app.ui

import com.monostr.app.net.SendGate
import com.monostr.app.ui.common.noteMenu
import com.monostr.app.ui.common.offersMute
import com.monostr.app.ui.report.ReportActions
import com.monostr.app.ui.report.ReportTarget
import com.monostr.app.ui.report.ReportedStore
import com.monostr.nostr.repo.ListState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NoteMenusTest {
    private val me = "a".repeat(64); private val bob = "b".repeat(64)

    @Test
    fun `muting is offered for others' notes unless the list is known to be read-only`() {
        assertTrue(offersMute(bob, me, ListState(writable = true, loaded = true)))
        assertFalse(offersMute(bob, me, ListState(writable = false, loaded = true)))
        // not loaded yet (Amber before its interactive load, offline at start): the write loads it first
        assertTrue(offersMute(bob, me, ListState(writable = false, loaded = false)))
        assertFalse(offersMute(me, me, ListState(writable = true, loaded = true)))
    }

    private object NoStore : ReportedStore {
        override suspend fun contains(key: String) = false
        override suspend fun add(key: String) {}
    }

    private fun reports(mute: FakeMute = FakeMute(), canEncrypt: Boolean = true) =
        ReportActions(FakeDmRepository(), FakeDmRelays(), SendGate.OPEN, mute, NoStore, CoroutineScope(Dispatchers.Unconfined), me, { canEncrypt })

    private fun menu(reports: ReportActions, mute: FakeMute = FakeMute()) =
        noteMenu(link = { "" }, hasServerPictures = { false }, list = mute, reports = reports, self = me, delete = {}, mute = {})

    @Test
    fun `Report is offered for strangers' notes, never for own ones or without NIP-44`() {
        val stranger = note('1', author = bob)
        val own = note('2', author = me)
        assertTrue(menu(reports()).canReport(stranger))
        assertFalse(menu(reports()).canReport(own))
        assertFalse(menu(reports(canEncrypt = false)).canReport(stranger))
        // the report does not depend on the mute list: a read-only one hides «Mute», not «Report»
        val readOnly = FakeMute(writable = false).also { runBlocking { it.ensureLoaded(interactive = false) } }
        val withReadOnly = menu(reports(mute = readOnly), mute = readOnly)
        assertFalse(withReadOnly.canMute(stranger))
        assertTrue(withReadOnly.canReport(stranger))
    }

    @Test
    fun `Report opens the sheet for the note and its author`() {
        val r = reports()
        val stranger = note('1', author = bob)
        menu(r).report(stranger)
        assertEquals(ReportTarget(bob, stranger.id), r.requests.value)
    }

    @Test
    fun `a highlight is reported as a note is, by its author and its own id`() {
        val r = reports()
        val h = highlight('1', bob, comment = "mine", sourceAuthors = listOf("c".repeat(64)))
        assertTrue(menu(r).canReport(h))
        assertFalse(menu(r).canReport(highlight('2', me)))
        menu(r).report(h)
        // the highlighter, not the source's author
        assertEquals(ReportTarget(bob, h.id), r.requests.value)
    }
}
