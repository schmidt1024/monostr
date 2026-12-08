package com.monostr.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class MentionSettingsStoreTest {
    @TempDir lateinit var dir: Path

    private fun store(name: String = "mentions") =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            dir.resolve("$name.preferences_pb").toFile()
        }

    @Test
    fun `defaults are follows and both hidden`() = runTest {
        val s = PrefsMentionSettingsStore(store())
        assertEquals(MentionNotifyMode.FOLLOWS, s.mode.first())
        assertFalse(s.showSender.first())
        assertFalse(s.showText.first())
        s.setMode(MentionNotifyMode.OFF); s.setShowSender(true); s.setShowText(true)
        assertEquals(MentionNotifyMode.OFF, s.mode.first())
        assertEquals(true, s.showSender.first())
        assertEquals(true, s.showText.first())
    }

    @Test
    fun `an unknown mode reads as follows`() = runTest {
        val st = store()
        st.edit { it[stringPreferencesKey("mentions.mode")] = "LOUD" }
        assertEquals(MentionNotifyMode.FOLLOWS, PrefsMentionSettingsStore(st).mode.first())
    }

    @Test
    fun `notified ids keep their order`() = runTest {
        val s = PrefsMentionSettingsStore(store())
        assertEquals(emptyList<String>(), s.notifiedIds())
        s.setMarks(1L, listOf("b", "a", "c"))
        assertEquals(listOf("b", "a", "c"), s.notifiedIds())
        s.setMarks(1L, emptyList())
        assertEquals(emptyList<String>(), s.notifiedIds())
    }

    @Test
    fun wideningToEveryoneMovesTheFloorToNow() = runTest {
        val now = 1_800_000_000L
        for (from in listOf(MentionNotifyMode.FOLLOWS, MentionNotifyMode.OFF)) {
            val s = PrefsMentionSettingsStore(store("from-$from"))
            s.setMode(from)
            s.setFloor(now - 3_600)
            s.changeMode(MentionNotifyMode.EVERYONE, now)
            assertEquals(MentionNotifyMode.EVERYONE, s.mode.first())
            assertEquals(now, s.floor(), "from $from")
        }
    }

    @Test
    fun otherModeChangesLeaveTheFloor() = runTest {
        val now = 1_800_000_000L
        val changes = listOf(
            MentionNotifyMode.FOLLOWS to MentionNotifyMode.OFF, MentionNotifyMode.OFF to MentionNotifyMode.FOLLOWS,
            MentionNotifyMode.EVERYONE to MentionNotifyMode.FOLLOWS, MentionNotifyMode.EVERYONE to MentionNotifyMode.EVERYONE,
        )
        for ((from, to) in changes) {
            val s = PrefsMentionSettingsStore(store("$from-$to"))
            s.setMode(from)
            s.setFloor(now - 3_600)
            s.changeMode(to, now)
            assertEquals(to, s.mode.first())
            assertEquals(now - 3_600, s.floor(), "$from to $to")
        }
    }

    @Test
    fun setMarksWritesBothAtOnce() = runTest {
        val real = store()
        var edits = 0
        val counting = object : DataStore<Preferences> by real {
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                edits++
                return real.updateData(transform)
            }
        }
        val s = PrefsMentionSettingsStore(counting)
        s.setMarks(1_800_000_000L, listOf("x", "y"))
        assertEquals(1, edits)
        assertEquals(1_800_000_000L, s.floor())
        assertEquals(listOf("x", "y"), s.notifiedIds())
    }

    @Test
    fun aRunsOlderFloorDoesNotUndoAFresherOne() = runTest {
        val s = PrefsMentionSettingsStore(store())
        // a run read floor 100, then the user widened to «Everyone» at 500, then the run stores its marks
        s.setFloor(100)
        s.changeMode(MentionNotifyMode.EVERYONE, now = 500)
        s.setMarks(100, listOf("x"))
        assertEquals(500L, s.floor())
        assertEquals(listOf("x"), s.notifiedIds())
        // a newer floor still moves it forward
        s.setMarks(900, listOf("x"))
        assertEquals(900L, s.floor())
    }

    @Test
    fun `the floor starts at zero`() = runTest {
        val s = PrefsMentionSettingsStore(store())
        assertEquals(0L, s.floor())
        s.setFloor(1_800_000_000L)
        assertEquals(1_800_000_000L, s.floor())
    }
}
