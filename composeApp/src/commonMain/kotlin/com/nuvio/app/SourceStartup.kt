package com.nuvio.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.usenet.UsenetRepository

/** Configured sources count even when a provider is offline or its content is still importing. */
@Composable
internal fun observeConfiguredSources(profile: Int?): Boolean? {
    var loaded by remember(profile) { mutableStateOf(false) }
    val playlists by LiveTvPreferences.playlists.collectAsStateWithLifecycle()
    val servers by ServerRepository.uiState.collectAsStateWithLifecycle()
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val plugins by PluginRepository.uiState.collectAsStateWithLifecycle()
    val usenet by UsenetRepository.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(profile) {
        if (profile == null) return@LaunchedEffect
        ServerRepository.ensureLoaded()
        AddonRepository.initialize()
        UsenetRepository.ensureLoaded()
        if (AppFeaturePolicy.pluginsEnabled) PluginRepository.initialize()
        loaded = true
    }
    if (!loaded || profile == null) return null
    return playlists.any { it.enabled && (it.importLive || it.importVod) } ||
        servers.connections.any { it.enabled } ||
        addons.addons.any { it.enabled && hasMediaAddon(it.manifestUrl, it.manifest?.resources?.map { resource -> resource.name }) } ||
        (AppFeaturePolicy.pluginsEnabled && plugins.pluginsEnabled && plugins.scrapers.any { it.enabled && it.manifestEnabled }) ||
        (UsenetRepository.isSupported && usenet.sources.enabled &&
            (usenet.sources.providers.any { it.enabled } || usenet.sources.indexers.any { it.enabled }))
}
