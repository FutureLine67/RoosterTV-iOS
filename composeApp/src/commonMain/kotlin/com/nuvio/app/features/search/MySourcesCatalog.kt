package com.nuvio.app.features.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodCategory
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodSort
import com.nuvio.app.features.livetv.ondemand.toCatalogPreview
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfileRepository

internal data class MySourcesCatalogScope(
    val profile: Int,
    val version: Int,
    val playlists: List<PlaylistSource>,
    val settings: LiveTvSettings,
    val user: LiveUserState,
    val unlocked: Set<String>,
) {
    fun allows(category: VodCategory): Boolean =
        settings.onDemandEnabled && playlists.any { it.id == category.playlistId } &&
            !user.hidesVodCategory(category.uid) &&
            !ParentalControls.isLocked("vod:${category.uid}", category.name, settings, user.lockedGroups)
}

internal fun currentMySourcesCatalogScope() = MySourcesCatalogScope(
    profile = LiveTvPreferences.activeProfile.value,
    version = OnDemandRepository.version.value,
    playlists = OnDemandRepository.importing(LiveTvPreferences.currentPlaylists()),
    settings = LiveTvPreferences.currentSettings(),
    user = LiveTvPreferences.currentUserState(),
    unlocked = ParentalControls.unlocked.value,
)

@Composable
internal fun observeMySourcesCatalogScope(): MySourcesCatalogScope {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val version by OnDemandRepository.version.collectAsStateWithLifecycle()
    val playlists by LiveTvPreferences.playlists.collectAsStateWithLifecycle()
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val user by LiveTvPreferences.userState.collectAsStateWithLifecycle()
    val unlocked by ParentalControls.unlocked.collectAsStateWithLifecycle()
    return MySourcesCatalogScope(profile, version, OnDemandRepository.importing(playlists), settings, user, unlocked)
}

internal suspend fun MySourcesCatalogScope.discoverCatalogs(): List<DiscoverCatalogOption> {
    if (!settings.onDemandEnabled || playlists.isEmpty()) return emptyList()
    val providerNames = playlists.associate { it.id to it.name }
    return VodKind.entries.flatMap { kind ->
        OnDemandRepository.categories(kind).filter(::allows).map { category ->
            val provider = providerNames.getValue(category.playlistId)
            DiscoverCatalogOption(
                key = "iptv:${category.uid}",
                addonName = provider,
                manifestUrl = "",
                type = kind.key,
                catalogId = category.uid,
                catalogName = if (playlists.size > 1) "${category.name} · $provider" else category.name,
                supportsPagination = true,
                iptvCategory = category,
            )
        }
    }
}

internal suspend fun MySourcesCatalogScope.discoverPage(category: VodCategory, offset: Int): CatalogPage {
    if (profile != ProfileRepository.activeProfileId || !allows(category) || this != currentMySourcesCatalogScope()) return CatalogPage(emptyList(), 0, null)
    val provider = playlists.first { it.id == category.playlistId }
    val portalIdentity = if (provider.isStalker) StalkerGateway.sourceIdentity(provider) else null
    val titles = OnDemandRepository.items(
        kind = category.kind,
        category = category,
        hidden = emptySet(),
        limit = CATALOG_PAGE_SIZE + 1,
        offset = offset,
        sort = VodSort.DEFAULT,
        merge = settings.vodMergeDuplicates,
    )
    val page = titles.take(CATALOG_PAGE_SIZE)
    val items = page.filter { item ->
        item.playlistId == provider.id && item.stalker?.sourceIdentity == portalIdentity
    }.map { it.toCatalogPreview() }
    return if (this == currentMySourcesCatalogScope()) {
        CatalogPage(items, page.size, (offset + page.size).takeIf { titles.size > page.size })
    } else CatalogPage(emptyList(), 0, null)
}
