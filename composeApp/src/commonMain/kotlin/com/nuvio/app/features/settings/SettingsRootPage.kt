package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.isIos

internal fun LazyListScope.settingsRootContent(
    isTablet: Boolean,
    onPageClick: (SettingsPage) -> Unit,
    onSwitchProfileClick: (() -> Unit)? = null,
    onWatchPartyClick: (() -> Unit)? = null,
    category: SettingsCategory? = null,
) {
    item(key = "active-profile-actions") {
        val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
        val active = profiles.activeProfile
        val avatars by com.nuvio.app.features.profiles.AvatarRepository.avatars.collectAsStateWithLifecycle()
        var editing by remember(active?.profileIndex) { mutableStateOf(false) }
        if (active != null || onSwitchProfileClick != null) {
            SettingsGroup(isTablet = isTablet) {
                active?.let { profile ->
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_edit_current_profile),
                        description = profile.name,
                        trailingContent = { com.nuvio.app.features.profiles.ActiveProfileMiniAvatar(profile, avatars, true, size = 40) },
                        isTablet = isTablet,
                        onClick = { editing = true },
                    )
                }
                if (onSwitchProfileClick != null) {
                    if (active != null) SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_root_switch_profile_title),
                        description = stringResource(Res.string.compose_settings_root_switch_profile_description),
                        icon = Icons.Default.People,
                        isTablet = isTablet,
                        onClick = onSwitchProfileClick,
                    )
                }
            }
            if (editing && active != null) ActiveProfileEditorDialog(active) { editing = false }
        }
    }
    SettingsCategory.entries.filter { category == null || it == category }.forEach { group ->
        item(key = group.name) {
            SettingsGroup(isTablet = isTablet) {
                when (group) {
                    SettingsCategory.You -> {
                        SettingsPageRow(
                            page = SettingsPage.Account,
                            description = Res.string.compose_settings_root_account_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        if(com.nuvio.app.features.sharing.SharingPlatform.available) {
                            SettingsGroupDivider(isTablet=isTablet)
                            SettingsPageRow(page=SettingsPage.Sharing,description=Res.string.settings_sharing_description,isTablet=isTablet,onPageClick=onPageClick)
                        }
                        if (onWatchPartyClick != null) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.party_title),
                                description = stringResource(Res.string.party_settings_description),
                                icon = Icons.Rounded.Groups,
                                isTablet = isTablet,
                                onClick = onWatchPartyClick,
                            )
                        }
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.ContentDiscovery,
                            description = Res.string.compose_settings_root_content_discovery_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.Look -> {
                        SettingsPageRow(
                            page = SettingsPage.Appearance,
                            description = Res.string.settings_appearance_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.Watch -> {
                        SettingsPageRow(
                            page = SettingsPage.Playback,
                            description = Res.string.settings_playback_subtitle,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.Connect -> {
                        SettingsNavigationRow(
                            title = "Rooster TV Connect",
                            description = "Play on a TV, pair a screen or open the remote",
                            icon = Icons.Default.NetworkCheck,
                            isTablet = isTablet,
                            onClick = {
                                com.nuvio.app.connect.ConnectRuntime.controller.launch { openSheet() }
                            },
                        )
                    }
                    SettingsCategory.Services -> {
                        SettingsPageRow(
                            page = SettingsPage.Integrations,
                            description = Res.string.compose_settings_root_integrations_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.TraktAuthentication,
                            description = Res.string.compose_settings_root_tracking_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.System -> {
                        SettingsPageRow(
                            page = SettingsPage.Notifications,
                            description = Res.string.compose_settings_root_notifications_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        val feedback = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                        SettingsNavigationRow(
                            title = "Suggestions & Bugs",
                            description = "Send private feedback to RoosterTV",
                            isTablet = isTablet,
                            onClick = { feedback.value = true },
                        )
                        if (feedback.value) com.roostertv.local.FeedbackDialog { feedback.value = false }
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.About,
                            description = Res.string.compose_settings_root_about_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Layout,
                            description = Res.string.compose_settings_root_layout_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Advanced,
                            description = Res.string.compose_settings_root_advanced_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )

                    }
                }
            }
        }
    }
    settingsFooterContent(isTablet = isTablet)
}

@Composable
private fun SettingsPageRow(
    page: SettingsPage,
    description: StringResource,
    isTablet: Boolean,
    onPageClick: (SettingsPage) -> Unit,
) {
    SettingsNavigationRow(
        title = stringResource(page.titleRes),
        description = stringResource(description),
        icon = page.icon,
        isTablet = isTablet,
        onClick = { onPageClick(page) },
    )
}
