package com.monostr.app.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.monostr.app.R
import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.ui.settings.ModeRow
import com.monostr.app.ui.settings.SettingsCardDivider
import com.monostr.app.ui.settings.SettingsGroup
import com.monostr.app.ui.settings.SettingsPage
import com.monostr.app.ui.settings.SettingsViewModel
import com.monostr.app.ui.settings.settingAnchor
import com.monostr.app.ui.theme.Spacing

/**
 * Notifications: replies, mentions and quotes (from whom, and whether sender and text show), then the two message-preview
 * switches the DM notifier reads (sender first: less sensitive).
 */
@Composable
fun NotificationsPage(vm: SettingsViewModel, focus: String?, onBack: () -> Unit) {
    SettingsPageScaffold(SettingsPage.NOTIFICATIONS, focus, onBack, vm) {
        val mode by vm.mentionMode.collectAsStateWithLifecycle()
        val showSender by vm.mentionShowSender.collectAsStateWithLifecycle()
        val showText by vm.mentionShowText.collectAsStateWithLifecycle()
        val dmPreviewName by vm.dmPreviewName.collectAsStateWithLifecycle()
        val dmPreviewText by vm.dmPreviewText.collectAsStateWithLifecycle()
        SettingsGroup(stringResource(R.string.settings_mentions_title), first = true) {
            Column(Modifier.settingAnchor("settings-mentions-mode").selectableGroup()) {
                ModeRow(stringResource(R.string.settings_mentions_off), mode == MentionNotifyMode.OFF, "settings-mentions-off") { vm.setMentionMode(MentionNotifyMode.OFF) }
                ModeRow(stringResource(R.string.settings_mentions_follows), mode == MentionNotifyMode.FOLLOWS, "settings-mentions-follows") { vm.setMentionMode(MentionNotifyMode.FOLLOWS) }
                ModeRow(stringResource(R.string.settings_mentions_everyone), mode == MentionNotifyMode.EVERYONE, "settings-mentions-everyone") { vm.setMentionMode(MentionNotifyMode.EVERYONE) }
            }
            Text(
                stringResource(R.string.settings_mentions_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s),
            )
            SettingsCardDivider()
            val on = mode != MentionNotifyMode.OFF
            SettingSwitch(stringResource(R.string.settings_mentions_show_sender), stringResource(R.string.settings_notif_sender_hint), showSender, vm::setMentionShowSender, "settings-mentions-show-sender", enabled = on)
            SettingsCardDivider()
            SettingSwitch(stringResource(R.string.settings_mentions_show_text), "", showText, vm::setMentionShowText, "settings-mentions-show-text", enabled = on)
        }
        SettingsGroup(stringResource(R.string.settings_messages_title)) {
            SettingSwitch(stringResource(R.string.settings_dm_preview_name), stringResource(R.string.settings_notif_sender_hint), dmPreviewName, vm::setDmPreviewName, "settings-dm-preview-name")
            SettingsCardDivider()
            SettingSwitch(stringResource(R.string.settings_dm_preview_text), "", dmPreviewText, vm::setDmPreviewText, "settings-dm-preview-text")
        }
    }
}
