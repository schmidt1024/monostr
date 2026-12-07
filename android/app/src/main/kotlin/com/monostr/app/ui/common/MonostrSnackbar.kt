package com.monostr.app.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Every screen's snackbar host, so all of them look the same ([MonostrSnackbar]). */
@Composable
fun MonostrSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { MonostrSnackbar(it) }
}

/**
 * Material's snackbar is the inverse surface: a white bar on the dark themes that outshines the feed (owner 2026-11-18).
 * There it is a raised dark card with a hairline and the action in the accent; the light theme keeps Material's dark bar.
 */
@Composable
fun MonostrSnackbar(data: SnackbarData, modifier: Modifier = Modifier) {
    MonostrSnackbar(data.visuals.message, modifier, data.visuals.actionLabel, data::performAction)
}

/** The same card for a [message] that may change while it is shown (the switch notice's countdown), outside a [SnackbarHostState]. */
@Composable
fun MonostrSnackbar(message: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val container = if (dark) scheme.surfaceContainerHighest else SnackbarDefaults.color
    val content = if (dark) scheme.onSurface else SnackbarDefaults.contentColor
    val actionColor = if (dark) scheme.primary else SnackbarDefaults.actionColor
    val shape = SnackbarDefaults.shape
    Snackbar(
        // the margin Material's own snackbar keeps, outside the hairline
        modifier = modifier.padding(SNACKBAR_MARGIN).then(if (dark) Modifier.border(1.dp, scheme.outlineVariant, shape) else Modifier),
        action = actionLabel?.let { { TextButton(onClick = onAction, colors = ButtonDefaults.textButtonColors(contentColor = actionColor)) { Text(it) } } },
        shape = shape,
        containerColor = container,
        contentColor = content,
        actionContentColor = actionColor,
    ) { Text(message) }
}

/** Space around the snackbar card inside its host (Material's own value). */
val SNACKBAR_MARGIN = 12.dp

/**
 * The feed's snackbar sits left of the compose FAB. Scaffold places the FAB 16 dp from the end and 16 dp above the bottom bar;
 * [SNACKBAR_MARGIN] surrounds the card. A one-line card (48 dp) is centred on the 56 dp FAB; longer ones grow upwards.
 */
val FEED_SNACKBAR_START = 16.dp - SNACKBAR_MARGIN
val FEED_SNACKBAR_END = 16.dp + 56.dp + 12.dp - SNACKBAR_MARGIN
val FEED_SNACKBAR_BOTTOM = 16.dp + 4.dp - SNACKBAR_MARGIN

/** Where a screen keeps its own snackbars, for one host drawn above every screen (the report's result). */
enum class SnackbarSlot {
    /** The feed: beside the compose button, over the tab bar. */
    BESIDE_FEED_FAB,
    /** Scaffold's place with a FAB and a tab bar (the messages tab): above the button. */
    OVER_TAB_BAR_FAB,
    /** Scaffold's place over the tab bar. */
    OVER_TAB_BAR,
    /** Scaffold's place without a bottom bar: over the system navigation bar. */
    OVER_SYSTEM_BAR,
    ;

    companion object {
        /** [tab] is the tab of the shown screen, null for a screen without the tab bar. */
        fun of(tab: BottomTab?): SnackbarSlot = when (tab) {
            null -> OVER_SYSTEM_BAR
            BottomTab.FEED -> BESIDE_FEED_FAB
            BottomTab.MESSAGES -> OVER_TAB_BAR_FAB
            BottomTab.SEARCH, BottomTab.BOOKMARKS, BottomTab.NOTIFICATIONS -> OVER_TAB_BAR
        }
    }
}

/**
 * A [MonostrSnackbarHost] at the root of the window, placed as the shown screen's own Scaffold places its snackbars
 * (with the tab bar shown; one scrolled away is not followed). The keyboard, when higher, lifts it as well.
 */
@Composable
fun RootSnackbarHost(state: SnackbarHostState, slot: SnackbarSlot) {
    val room: Dp = when (slot) {
        SnackbarSlot.OVER_SYSTEM_BAR -> 0.dp
        SnackbarSlot.BESIDE_FEED_FAB -> TAB_BAR_ROOM + FEED_SNACKBAR_BOTTOM
        SnackbarSlot.OVER_TAB_BAR -> TAB_BAR_ROOM
        // Scaffold: the FAB's height and its 16 dp spacing over the bottom bar
        SnackbarSlot.OVER_TAB_BAR_FAB -> TAB_BAR_ROOM + 56.dp + 16.dp
    }
    val insets = WindowInsets.navigationBars.add(WindowInsets(bottom = room)).union(WindowInsets.ime).only(WindowInsetsSides.Bottom)
        .add(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
    Box(Modifier.fillMaxSize()) {
        if (slot == SnackbarSlot.BESIDE_FEED_FAB) {
            MonostrSnackbarHost(state, Modifier.align(Alignment.BottomStart).windowInsetsPadding(insets).padding(start = FEED_SNACKBAR_START, end = FEED_SNACKBAR_END))
        } else {
            MonostrSnackbarHost(state, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(insets))
        }
    }
}

/**
 * Snackbars that outlive the screen that asked for them, drawn by one [RootSnackbarHost] at the navigation root: a screen
 * that closes («Saved as draft») says it on the screen returned to.
 */
class RootMessages(val state: SnackbarHostState, private val scope: CoroutineScope) {
    fun show(message: String) {
        scope.launch { state.showSnackbar(message) }
    }
}

/** Null outside the logged-in navigation (isolated UI tests): nothing is said then. */
val LocalRootMessages = staticCompositionLocalOf<RootMessages?> { null }
