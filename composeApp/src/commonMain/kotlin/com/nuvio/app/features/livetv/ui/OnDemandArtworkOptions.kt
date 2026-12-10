package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandArtworkSource
import com.nuvio.app.features.settings.SettingsNavigationRow
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun OnDemandArtworkOptionsContent() {
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val selected = OnDemandArtworkSource.of(settings.onDemandArtworkSource)
    var open by remember { mutableStateOf(false) }
    val labels = mapOf(OnDemandArtworkSource.TMDB to stringResource(Res.string.livetv_vod_artwork_tmdb),
        OnDemandArtworkSource.ADDONS to stringResource(Res.string.livetv_vod_artwork_addons),
        OnDemandArtworkSource.PROVIDER to stringResource(Res.string.livetv_vod_artwork_provider))
    SettingsNavigationRow(title = stringResource(Res.string.livetv_vod_artwork_title),
        description = labels.getValue(selected), isTablet = false, onClick = { open = true })
    if (open) DialogSurface(onDismissRequest = { open = false }, title = stringResource(Res.string.livetv_vod_artwork_title)) {
        OnDemandArtworkSource.entries.forEach { source ->
            DialogOption(text = labels.getValue(source), description = stringResource(when (source) {
                OnDemandArtworkSource.TMDB -> Res.string.livetv_vod_artwork_tmdb_description
                OnDemandArtworkSource.ADDONS -> Res.string.livetv_vod_artwork_addons_description
                OnDemandArtworkSource.PROVIDER -> Res.string.livetv_vod_artwork_provider_description
            }), selected = source == selected, onClick = {
                LiveTvPreferences.updateSettings { it.copy(onDemandArtworkSource = source.name) }
                open = false
            })
        }
        DialogButtons { DialogButton(text = stringResource(Res.string.action_cancel), onClick = { open = false }) }
    }
}
