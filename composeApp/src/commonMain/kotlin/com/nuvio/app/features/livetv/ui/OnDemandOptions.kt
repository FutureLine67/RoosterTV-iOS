package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSwitchRow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_done
import nuvio.composeapp.generated.resources.livetv_vod_manage_groups
import nuvio.composeapp.generated.resources.livetv_vod_options
import nuvio.composeapp.generated.resources.livetv_vod_play_direct
import nuvio.composeapp.generated.resources.livetv_vod_play_direct_description
import nuvio.composeapp.generated.resources.livetv_vod_search_sources
import nuvio.composeapp.generated.resources.livetv_vod_search_live
import nuvio.composeapp.generated.resources.livetv_vod_search_catalog
import nuvio.composeapp.generated.resources.livetv_vod_search_providers
import nuvio.composeapp.generated.resources.livetv_vod_tidy
import nuvio.composeapp.generated.resources.livetv_vod_tidy_description
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun OnDemandOptionsRow(isTablet: Boolean) {
    var open by remember { mutableStateOf(false) }
    SettingsNavigationRow(title = stringResource(Res.string.livetv_vod_options),
        description = stringResource(Res.string.livetv_vod_search_sources), isTablet = isTablet, onClick = { open = true })
    if (open) OnDemandOptionsDialog(onDismiss = { open = false })
}

@Composable
internal fun OnDemandOptionsDialog(onDismiss: () -> Unit, onManageGroups: (() -> Unit)? = null) {
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    DialogSurface(onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = 640.dp), title = stringResource(Res.string.livetv_vod_options)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            SettingsGroup(isTablet = false) {
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_tidy), description = stringResource(Res.string.livetv_vod_tidy_description),
                    checked = user.vodTidy, isTablet = false, onCheckedChange = LiveTvPreferences::setVodTidy)
                OnDemandTidyOptionsContent()
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_play_direct), description = stringResource(Res.string.livetv_vod_play_direct_description),
                    checked = settings.onDemandPlayDirect, isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(onDemandPlayDirect = on) } })
                SettingsGroupDivider(isTablet = false)
                OnDemandArtworkOptionsContent()
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_live), description = null,
                    checked = settings.onDemandSearchLive, isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(onDemandSearchLive = on) } })
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_catalog), description = null,
                    checked = settings.onDemandSearchCatalog, isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(onDemandSearchCatalog = on) } })
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_providers), description = null,
                    checked = settings.onDemandSearchOnDemand, isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(onDemandSearchOnDemand = on) } })
                if (onManageGroups != null) {
                    SettingsGroupDivider(isTablet = false)
                    SettingsNavigationRow(title = stringResource(Res.string.livetv_vod_manage_groups), description = null, isTablet = false, onClick = onManageGroups)
                }
            }
        }
        DialogButtons { DialogButton(text = stringResource(Res.string.action_done), onClick = onDismiss) }
    }
}
