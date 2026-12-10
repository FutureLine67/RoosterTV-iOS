package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioPosterCard
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandCatalogResults
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.onDemandCatalogSearch
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect

/** Updated request/visibility state alone cannot invalidate callbacks after full disposal. */
private class CatalogSearchOwner { var present = true }

@Composable
internal fun OnDemandCatalogSearchRows(query: String, kind: VodKind?, actions: OnDemandActions) {
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val servers by ServerRepository.uiState.collectAsStateWithLifecycle()
    val profileId by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val adultLocked = ParentalControls.enabled(settings) && settings.lockAdultContent
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    // The keyed owner must retain its original profile even before a profile-switch recomposition.
    val requestProfile = profileId
    val request = listOf(query, kind, addons.addons, servers.connections, requestProfile, adultLocked)
    val currentRequest by rememberUpdatedState(request)
    val currentActive by rememberUpdatedState(active)
    // produceState restarts an effect without resetting its remembered value. A new request
    // owns a fresh group, so a changed query/profile never renders the previous request's cards.
    key(request) {
        val owner = remember { CatalogSearchOwner() }
        DisposableEffect(owner) { onDispose { owner.present = false } }
        val results by produceState(OnDemandCatalogResults(), lifecycle, active) {
            value = OnDemandCatalogResults()
            if (!active) return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                value = OnDemandCatalogResults(loading = query.trim().length >= 2)
                try {
                    delay(300)
                    onDemandCatalogSearch(query, kind, addons.addons, requestProfile, adultLocked).collect { value = it }
                    value = value.copy(loading = false)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { value = OnDemandCatalogResults() }
            }
        }
        fun open(meta: MetaPreview) {
            val currentSettings = LiveTvPreferences.currentSettings()
            val currentAdultLock = ParentalControls.enabled(currentSettings) && currentSettings.lockAdultContent
            if (owner.present && currentRequest == request && currentActive && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                requestProfile == LiveTvPreferences.activeProfile.value && requestProfile == ProfileRepository.activeProfileId && currentAdultLock == adultLocked
            ) actions.onOpenCatalog(meta)
        }
        if (active) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
                results.rows.forEach { row ->
                    key(row.key) {
                        NuvioShelfSection(title = row.title, entries = row.items, key = { "${it.type}:${it.id}" },
                            rowContentPadding = PaddingValues(horizontal = NuvioTokens.Space.s4), headerHorizontalPadding = NuvioTokens.Space.s4,
                        ) { meta ->
                            NuvioPosterCard(title = meta.name, imageUrl = meta.poster, detailLine = meta.releaseInfo,
                                onClick = { open(meta) }, onLongClick = { open(meta) })
                        }
                    }
                }
                if (results.loading) NuvioLoadingIndicator()
            }
        }
    }
}
