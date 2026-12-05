package com.monostr.app.ui.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.monostr.app.R
import com.monostr.app.ui.common.GuardedModalBottomSheet
import com.monostr.app.ui.theme.Spacing

/** NIP-40: the composer's choice of how long the note lives. One tap on a row picks it and closes the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpireSheet(selected: Long?, onPick: (Long?) -> Unit, onDismiss: () -> Unit) {
    GuardedModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("compose-expire-sheet"),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl)) {
            Text(stringResource(R.string.compose_expire), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            ExpireRow(stringResource(R.string.compose_expire_off), selected == null, "compose-expire-off") { onPick(null) }
            ExpireRow(stringResource(R.string.compose_expire_hour), selected == 3_600L, "compose-expire-3600") { onPick(3_600L) }
            ExpireRow(stringResource(R.string.compose_expire_day), selected == 86_400L, "compose-expire-86400") { onPick(86_400L) }
            ExpireRow(stringResource(R.string.compose_expire_week), selected == 604_800L, "compose-expire-604800") { onPick(604_800L) }
            ExpireRow(stringResource(R.string.compose_expire_month), selected == 2_592_000L, "compose-expire-2592000") { onPick(2_592_000L) }
            Spacer(Modifier.height(Spacing.s))
            Text(
                stringResource(R.string.compose_expire_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("compose-expire-hint"),
            )
        }
    }
}

/** Final review I4: the chosen option's own words for [seconds] («1 hour» …), as the composer shows them beside the clock; null for no choice. */
@Composable
fun lifetimeLabel(seconds: Long): String? = when (seconds) {
    3_600L -> stringResource(R.string.compose_expire_hour)
    86_400L -> stringResource(R.string.compose_expire_day)
    604_800L -> stringResource(R.string.compose_expire_week)
    2_592_000L -> stringResource(R.string.compose_expire_month)
    else -> null
}

@Composable
private fun ExpireRow(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = Spacing.xs).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(Spacing.m))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
