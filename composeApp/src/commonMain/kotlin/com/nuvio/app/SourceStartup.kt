package com.nuvio.app

import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.usenet.UsenetRepository
import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.sync.LiveTvCloudSync
import kotlinx.coroutines.flow.first

internal suspend fun shouldOpenAddSource(user: AuthState.Authenticated, profile: Int): Boolean {
    if (AppFeaturePolicy.sourceLibraryOnly && user.isAnonymous) return true
    UsenetRepository.ensureLoaded()
    val usenet = UsenetRepository.uiState.value
    if (!AppFeaturePolicy.sourceLibraryOnly && usenet.sources.enabled &&
        (usenet.sources.providers.any { it.enabled } || usenet.sources.indexers.any { it.enabled })
    ) return false
    ServerRepository.ensureLoaded()
    if (!AppFeaturePolicy.sourceLibraryOnly && ServerRepository.uiState.value.connections.any { it.enabled }) return false
    AddonRepository.initialize()
    if (!AppFeaturePolicy.sourceLibraryOnly && AddonRepository.uiState.value.addons.any { it.enabled && hasMediaAddon(it.manifestUrl) }) return false
    if (AppFeaturePolicy.pluginsEnabled) {
        PluginRepository.initialize()
        val plugins = PluginRepository.uiState.value
        if (plugins.pluginsEnabled && plugins.repositories.isNotEmpty()) return false
    }
    try {
        if (!user.isAnonymous) {
            LiveTvCloudSync.start()
            if (LiveTvCloudSync.state.value.available) {
                val cloud = LiveTvCloudSync.sourcePresence.first { it?.first == user.userId }
                if (cloud?.second != false) return false
            }
        }
        return sourceSetupNeeded(LiveTvPreferences.currentPlaylists().any { it.enabled })
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        return false // Failure to read an account is not evidence of an empty account.
    }
}
