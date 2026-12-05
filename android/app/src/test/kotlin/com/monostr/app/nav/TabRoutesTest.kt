package com.monostr.app.nav

import com.monostr.app.ui.common.BottomTab
import com.monostr.app.ui.common.SnackbarSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The report's snackbar sat 61 dp too high on a profile (owner, 2026-12-04): only the tab screens lift it by the tab bar. */
class TabRoutesTest {
    @Test
    fun `every tab is found by its own route`() {
        BottomTab.entries.forEach { assertEquals(it, Routes.tabOf(Routes.route(it))) }
    }

    @Test
    fun `screens without the tab bar have no tab`() {
        listOf("profile/{pubkey}", "thread/{id}", Routes.SETTINGS_OVERVIEW, Routes.SETTINGS_PAGE, Routes.LIST, Routes.COMPOSE, "dm/{pubkey}", null)
            .forEach { assertNull(Routes.tabOf(it), "$it") }
    }

    @Test
    fun `the report snackbar sits where each screen keeps its own`() {
        assertEquals(SnackbarSlot.BESIDE_FEED_FAB, SnackbarSlot.of(Routes.tabOf(Routes.FEED)))
        assertEquals(SnackbarSlot.OVER_TAB_BAR, SnackbarSlot.of(Routes.tabOf(Routes.SEARCH)))
        assertEquals(SnackbarSlot.OVER_TAB_BAR, SnackbarSlot.of(Routes.tabOf(Routes.BOOKMARKS)))
        assertEquals(SnackbarSlot.OVER_TAB_BAR, SnackbarSlot.of(Routes.tabOf(Routes.NOTIFICATIONS)))
        assertEquals(SnackbarSlot.OVER_TAB_BAR_FAB, SnackbarSlot.of(Routes.tabOf(Routes.MESSAGES)))
        assertEquals(SnackbarSlot.OVER_SYSTEM_BAR, SnackbarSlot.of(Routes.tabOf("profile/{pubkey}")))
    }
}
