package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSwitchRow
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun LiveTvSearchOptionsRow(isTablet: Boolean) {
    var open by remember { mutableStateOf(false) }
    SettingsNavigationRow(title = stringResource(Res.string.livetv_search_options),
        description = stringResource(Res.string.livetv_search_options_description), isTablet = isTablet, onClick = { open = true })
    if (open) LiveTvSearchOptionsDialog { open = false }
}

@Composable
internal fun LiveTvSearchOptionsDialog(onDismiss: () -> Unit) {
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val order = parseLiveTvSearchOrder(settings.searchOrder)
    fun move(source: LiveTvSearchSource, direction: Int) {
        LiveTvPreferences.updateSettings { current ->
            val updated = parseLiveTvSearchOrder(current.searchOrder).toMutableList()
            val from = updated.indexOf(source)
            val to = from + direction
            if (from >= 0 && to in updated.indices) {
                updated.removeAt(from); updated.add(to, source)
                current.copy(searchOrder = updated.joinToString(",") { it.wire })
            } else current
        }
    }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.livetv_search_options),
        modifier = Modifier.heightIn(max = 640.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Text(stringResource(Res.string.livetv_search_from_guide), style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(NuvioTokens.Space.s16))
            SettingsGroup(isTablet = false) {
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_live), checked = settings.guideSearchLive,
                    isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(guideSearchLive = on) } })
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_providers), checked = settings.guideSearchOnDemand,
                    isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(guideSearchOnDemand = on) } })
                SettingsGroupDivider(isTablet = false)
                SettingsSwitchRow(title = stringResource(Res.string.livetv_vod_search_catalog), checked = settings.guideSearchCatalog,
                    isTablet = false, onCheckedChange = { on -> LiveTvPreferences.updateSettings { it.copy(guideSearchCatalog = on) } })
            }
            Text(stringResource(Res.string.livetv_search_result_order), style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(NuvioTokens.Space.s16))
            SettingsGroup(isTablet = false) {
                order.forEachIndexed { index, source ->
                    if (index > 0) SettingsGroupDivider(isTablet = false)
                    val label = stringResource(when (source) {
                        LiveTvSearchSource.LIVE -> Res.string.livetv_vod_search_live
                        LiveTvSearchSource.ON_DEMAND -> Res.string.livetv_on_demand
                        LiveTvSearchSource.CATALOG -> Res.string.livetv_vod_search_catalog
                    })
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Row {
                            IconButton(onClick = { move(source, -1) }, enabled = index > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(Res.string.livetv_search_move_up, label))
                            }
                            IconButton(onClick = { move(source, 1) }, enabled = index < order.lastIndex) {
                                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(Res.string.livetv_search_move_down, label))
                            }
                        }
                    }
                }
            }
        }
        DialogButtons { DialogButton(text = stringResource(Res.string.action_done), onClick = onDismiss) }
    }
}
