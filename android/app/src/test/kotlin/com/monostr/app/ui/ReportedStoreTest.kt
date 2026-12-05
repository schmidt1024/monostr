package com.monostr.app.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.monostr.app.ui.report.PrefsReportedStore
import com.monostr.app.ui.report.ReportedStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ReportedStoreTest {
    @TempDir lateinit var dir: Path
    private val me = "e".repeat(64)
    private val other = "f".repeat(64)
    private fun scope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private fun dataStore(scope: CoroutineScope): DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) { dir.resolve("prefs.preferences_pb").toFile() }
    private fun target(i: Int) = i.toString(16).padStart(64, '0')

    @Test
    fun `an added target is remembered, across a new instance`() = runTest {
        val scope = scope()
        val prefs = dataStore(scope)
        val key = "${target(1)}:${target(2)}"
        assertFalse(PrefsReportedStore(prefs, me).contains(key))
        PrefsReportedStore(prefs, me).add(key)
        assertTrue(PrefsReportedStore(prefs, me).contains(key))
        assertFalse(PrefsReportedStore(prefs, me).contains(target(1)))
        scope.cancel()
    }

    @Test
    fun `at most 500 are kept, the oldest go first`() = runTest {
        val scope = scope()
        val store = PrefsReportedStore(dataStore(scope), me)
        for (i in 0..ReportedStore.MAX) store.add(target(i))
        assertFalse(store.contains(target(0)))
        assertTrue(store.contains(target(1)))
        assertTrue(store.contains(target(ReportedStore.MAX)))
        // a target added again counts as new: it outlives the ones added between
        store.add(target(1))
        store.add(target(ReportedStore.MAX + 1))
        assertTrue(store.contains(target(1)))
        assertFalse(store.contains(target(2)))
        scope.cancel()
    }

    @Test
    fun `each account of the user has its own memory`() = runTest {
        val scope = scope()
        val prefs = dataStore(scope)
        PrefsReportedStore(prefs, me).add(target(7))
        assertTrue(PrefsReportedStore(prefs, me).contains(target(7)))
        assertFalse(PrefsReportedStore(prefs, other).contains(target(7)))
        scope.cancel()
    }
}
