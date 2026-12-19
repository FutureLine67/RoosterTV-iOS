package com.nuvio.app.features.details

import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.CancellationException

internal const val CINEMETA_MANIFEST = "https://v3-cinemeta.strem.io/manifest.json"

internal suspend fun restrictedCinemetaPreviews(previews: List<MetaPreview>): List<MetaPreview> {
    if (!LiveTvPreferences.currentSettings().onDemandEnabled ||
        OnDemandRepository.importing(LiveTvPreferences.currentPlaylists()).isEmpty()
    ) return emptyList()
    return previews.filter { preview ->
        val kind = if (preview.type == "movie") VodKind.MOVIE else VodKind.SERIES
        try {
            val tmdbId = TmdbService.ensureTmdbId(preview.id, preview.type)
            OnDemandRepository.detailsItems(
                kind = kind,
                tmdbId = tmdbId,
                nativeUid = null,
                title = preview.name,
                year = preview.releaseInfo?.take(4)?.toIntOrNull(),
            ).isNotEmpty()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }
}

internal suspend fun restrictedCinemetaMeta(type: String, id: String): MetaDetails? {
    if (!id.startsWith("tt") || (type != "movie" && type != "series")) return null
    return try {
        val url = buildAddonResourceUrl(CINEMETA_MANIFEST, "meta", type, id)
        MetaDetailsParser.parse(fetchAddonResponseText(url))
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}
