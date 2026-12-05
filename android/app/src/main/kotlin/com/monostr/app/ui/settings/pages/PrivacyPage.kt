package com.monostr.app.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.monostr.app.R
import com.monostr.app.ui.common.TorSettingsRow
import com.monostr.app.ui.settings.LocalSettingFocus
import com.monostr.app.ui.settings.SettingsCard
import com.monostr.app.ui.settings.SettingsCardDivider
import com.monostr.app.ui.settings.SettingsGroup
import com.monostr.app.ui.settings.SettingsPage
import com.monostr.app.ui.settings.SettingsViewModel
import com.monostr.app.ui.settings.settingAnchor

/**
 * Tor & privacy: the Tor card first (deep links and the Tor return land here; its title names it, so no label above it),
 * then what the app tells other parties, one card per section (round 2).
 */
@Composable
fun PrivacyPage(vm: SettingsViewModel, focus: String?, onBack: () -> Unit, onMuted: () -> Unit, onMutedThreads: () -> Unit, onMutedWords: () -> Unit) {
    SettingsPageScaffold(SettingsPage.PRIVACY, focus, onBack, vm) {
        SettingsCard(Modifier.settingAnchor("settings-tor")) { TorSettingsRow() }
        SettingsGroup(stringResource(R.string.settings_label_links)) {
            val askLinks by vm.askLinks.collectAsStateWithLifecycle()
            SettingSwitch(stringResource(R.string.settings_ask_links), stringResource(R.string.settings_ask_links_hint), askLinks, vm::setAskLinks, "settings-ask-links")
            SettingsCardDivider()
            val previews by vm.linkPreviews.collectAsStateWithLifecycle()
            SettingSwitch(stringResource(R.string.settings_link_previews), stringResource(R.string.settings_link_previews_hint), previews, vm::setLinkPreviews, "settings-link-previews")
        }
        SettingsGroup(stringResource(R.string.settings_label_visibility)) {
            val clientTag by vm.clientTag.collectAsStateWithLifecycle()
            SettingSwitch(stringResource(R.string.settings_client_tag), stringResource(R.string.settings_client_tag_hint), clientTag, vm::setClientTag, "settings-client-tag")
        }
        SettingsGroup(stringResource(R.string.settings_label_muted)) {
            // round 2 (UX P2-1): navigation rows, not grey outlined buttons that look disabled
            val accounts by vm.mutedAccountsCount.collectAsStateWithLifecycle()
            val threads by vm.mutedThreadsCount.collectAsStateWithLifecycle()
            SettingsLinkRow(stringResource(R.string.mute_settings_accounts), accounts.takeIf { it > 0 }?.toString(), "settings-muted", anchor = "settings-muted", onClick = onMuted)
            SettingsLinkRow(stringResource(R.string.mute_settings_threads), threads.takeIf { it > 0 }?.toString(), "settings-muted-threads", anchor = "settings-muted-threads", onClick = onMutedThreads)
            val words by vm.mutedWordsCount.collectAsStateWithLifecycle()
            SettingsLinkRow(stringResource(R.string.mute_settings_words), words.takeIf { it > 0 }?.toString(), "settings-muted-words", anchor = "settings-muted-words", onClick = onMutedWords)
        }
    }
}
