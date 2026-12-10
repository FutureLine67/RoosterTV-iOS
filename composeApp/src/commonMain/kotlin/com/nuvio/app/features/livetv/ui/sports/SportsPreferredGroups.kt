package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.sports.SportsRepository
import com.nuvio.app.features.livetv.sports.SportsSettings
import com.nuvio.app.features.settings.SettingsNavigationRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_clear
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_channels
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_description
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_empty
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_search
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_summary
import nuvio.composeapp.generated.resources.livetv_sports_preferred_groups_unavailable
import org.jetbrains.compose.resources.stringResource

internal data class PreferredSportsGroup(val key: String, val name: String, val channels: Int)

/** Group names use the same case-insensitive identity as SportsMatcher's saved preference. */
internal fun preferredSportsGroups(channels: List<LiveChannel>, selected: Set<String>): List<PreferredSportsGroup> {
    val groups = LinkedHashMap<String, PreferredSportsGroup>()
    for (channel in channels) {
        val name = channel.group.trim().takeIf { it.isNotEmpty() } ?: continue
        val key = name.lowercase()
        val previous = groups[key]
        groups[key] = PreferredSportsGroup(key, previous?.name ?: name, (previous?.channels ?: 0) + 1)
    }
    // Keep preferences from a temporarily unavailable playlist visible and removable.
    for (name in selected) {
        val key = name.trim().lowercase().takeIf { it.isNotEmpty() } ?: continue
        if (key !in groups) groups[key] = PreferredSportsGroup(key, name.trim(), 0)
    }
    return groups.values.sortedWith(compareByDescending<PreferredSportsGroup> { "sport" in it.key }.thenBy { it.key })
}

@Composable
internal fun SportsPreferredGroupsRow(settings: SportsSettings, isTablet: Boolean) {
    var choosing by remember { mutableStateOf(false) }
    SettingsNavigationRow(
        title = stringResource(Res.string.livetv_sports_preferred_groups),
        description = stringResource(Res.string.livetv_sports_preferred_groups_summary, settings.preferredGroups.size),
        isTablet = isTablet,
        onClick = { choosing = true },
    )
    if (choosing) SportsPreferredGroupsDialog(settings.preferredGroups, onDismiss = { choosing = false }) { groups ->
        SportsRepository.updateSettings { it.copy(preferredGroups = groups) }
        choosing = false
    }
}

@Composable
private fun SportsPreferredGroupsDialog(selected: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val saved = remember { selected.toSet() }
    val initial = remember { saved.mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet() }
    var draft by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    val channels = remember { SportsRepository.channelsForPicker() }
    val groups by produceState<List<PreferredSportsGroup>?>(null, channels, saved) {
        value = withContext(Dispatchers.Default) { preferredSportsGroups(channels, saved) }
    }
    val visible = remember(groups, query) { groups?.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    DialogSurface(
        onDismissRequest = onDismiss,
        modifier = Modifier.heightIn(max = 640.dp),
        title = stringResource(Res.string.livetv_sports_preferred_groups),
        message = stringResource(Res.string.livetv_sports_preferred_groups_description),
    ) {
        NuvioInputField(value = query, onValueChange = { query = it }, placeholder = stringResource(Res.string.livetv_sports_preferred_groups_search))
        if (visible == null) {
            NuvioLoadingIndicator()
        } else if (visible.isEmpty()) {
            Text(stringResource(Res.string.livetv_sports_preferred_groups_empty), color = tokens.colors.textMuted)
        } else {
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6)) {
                items(visible, key = { it.key }) { group ->
                    DialogOption(
                        text = group.name,
                        description = if (group.channels == 0) stringResource(Res.string.livetv_sports_preferred_groups_unavailable)
                            else stringResource(Res.string.livetv_sports_preferred_groups_channels, group.channels),
                        selected = group.key in draft,
                        role = Role.Checkbox,
                        onClick = { draft = if (group.key in draft) draft - group.key else draft + group.key },
                    )
                }
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_clear), enabled = draft.isNotEmpty(), onClick = { draft = emptySet() })
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(text = stringResource(Res.string.action_save), style = DialogButtonStyle.Primary, onClick = { onSave(draft) })
        }
    }
}
