package com.nuvio.app.features.details

import com.nuvio.app.features.home.MetaPreview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.OnDemandStreams
import com.nuvio.app.features.livetv.ondemand.VodEpisode
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodTitles
import com.nuvio.app.features.livetv.ondemand.playlistPortalDownloadsSupported
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal fun restrictedIptvScope(): List<Any?> = listOf(OnDemandRepository.version.value,
    LiveTvPreferences.rawData.value, LiveTvPreferences.rawDevice.value, LiveTvPreferences.activeProfile.value)

@Composable
internal fun observeRestrictedIptvScope(): List<Any?> {
    val vod by OnDemandRepository.version.collectAsStateWithLifecycle()
    val preferences by LiveTvPreferences.rawData.collectAsStateWithLifecycle()
    val device by LiveTvPreferences.rawDevice.collectAsStateWithLifecycle()
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    return listOf(vod, preferences, device, profile)
}

internal suspend fun restrictedIptvDetails(
    type: String,
    id: String,
    hint: MetaPreview? = null,
    matchingId: String? = null,
    sourceId: String = id,
): List<MetaDetails> {
    if (!OnDemandRepository.hasContent.value) return emptyList()
    val kind = if (ServerMediaKind.fromContentType(type) == ServerMediaKind.MOVIE) VodKind.MOVIE else VodKind.SERIES
    val nativeUid = sourceId.takeIf { it.startsWith("${OnDemandPlayback.PROVIDER_ID}:") }
        ?.removePrefix("${OnDemandPlayback.PROVIDER_ID}:")
    if (nativeUid == null && ServerItemRef.parse(sourceId) == null && hint == null && !OnDemandStreams.mayServe(type)) {
        return emptyList()
    }
    val nativeItems = if (nativeUid != null) OnDemandRepository.detailsItems(kind, null, nativeUid) else emptyList()
    val tmdbId = (matchingId ?: id.takeIf { nativeUid == null })?.let { lookupId ->
        withTimeoutOrNull(1_500) {
            runCatching { TmdbService.ensureTmdbId(lookupId, type) }
                .onFailure { if (it is CancellationException) throw it }.getOrNull()
        }
    }
    val title = hint?.name.orEmpty()
    val year = hint?.releaseInfo?.take(4)?.toIntOrNull()
    var matches = if (tmdbId != null || title.isNotBlank()) {
        val candidates = OnDemandRepository.detailsItems(kind, tmdbId, null, title, year)
        val knownYears = candidates.mapNotNull { it.year ?: VodTitles.releaseYearInName(it.name) }.toSet()
        if (year == null && knownYears.size > 1) candidates.filter { tmdbId != null && it.tmdbId == tmdbId }
        else candidates
    } else emptyList()
    if (matches.isEmpty() && nativeUid == null && tmdbId != null && hint == null) {
        // Use metadata only for matching the requested title to a configured provider.
        val identity = withTimeoutOrNull(8_000) {
            TmdbMetadataService.fetchStandaloneMeta(type, "tmdb:$tmdbId", TmdbSettingsRepository.snapshot())
        }
        if (identity != null) matches = OnDemandRepository.detailsItems(kind, tmdbId, null,
            identity.name, identity.releaseInfo?.take(4)?.toIntOrNull())
    }
    val items = (nativeItems + matches).distinctBy { it.uid }
    if (items.isEmpty()) return emptyList()
    val categories = OnDemandRepository.categories(kind).associateBy { it.playlistId to it.id }
    val permits = Semaphore(4)
    return coroutineScope {
        items.map { item ->
            async {
                permits.withPermit {
                    val category = categories[item.playlistId to item.categoryId]
                    resolveIptvItemDetails(id, type, item, category?.name.orEmpty())
                }
            }
        }.awaitAll().filterNotNull()
    }
}

private suspend fun resolveIptvItemDetails(
    id: String,
    type: String,
    item: VodItem,
    categoryName: String,
): MetaDetails? {
    val playlist = OnDemandRepository.playlist(item.playlistId) ?: return null
    return try {
        val info = if (item.kind == VodKind.MOVIE) {
            withTimeoutOrNull(2_500) {
                runCatching { OnDemandRepository.info(item) }
                    .onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
        } else OnDemandRepository.info(item)
        val language = VodTitles.variantLanguage(item.name, categoryName)
        val headers = OnDemandRepository.headersFor(item)
        fun stream(url: String, episode: VodEpisode?): StreamItem = StreamItem(
            name = playlist.name,
            description = item.name,
            url = url,
            addonName = OnDemandStreams.GROUP_NAME,
            addonId = OnDemandStreams.GROUP_ID,
            sourceName = playlist.name,
            audioLanguageHints = listOfNotNull(language),
            stalkerSourceId = playlist.id.takeIf { playlist.isStalker },
            stalkerStream = episode?.stalker ?: item.stalker,
            playlistDownloadUid = item.uid.takeIf { !playlist.isStalker || playlistPortalDownloadsSupported() },
            playlistDownloadEpisodeId = episode?.id,
            behaviorHints = StreamBehaviorHints(proxyHeaders = StreamProxyHeaders(request = headers)),
        )
        val videos = if (item.kind == VodKind.MOVIE) {
            val url = OnDemandRepository.movieUrl(item)?.takeIf { it.isNotBlank() } ?: return null
            listOf(MetaVideo(id, item.displayTitle, streams = listOf(stream(url, null))))
        } else {
            info?.episodes.orEmpty().filter { it.url.isNotBlank() }.map { episode ->
                MetaVideo(
                    "$id:${episode.season}:${episode.episode}",
                    episode.title,
                    season = episode.season,
                    episode = episode.episode,
                    thumbnail = episode.image,
                    overview = episode.plot,
                    runtime = episode.durationSecs?.let { (it / 60).coerceAtLeast(1) },
                    streams = listOf(stream(episode.url, episode)),
                )
            }
        }
        if (videos.isEmpty()) return null
        MetaDetails(
            id, type, item.displayTitle,
            poster = info?.cover ?: item.icon,
            background = info?.backdrop ?: item.icon,
            description = info?.plot ?: item.plot,
            releaseInfo = info?.releaseDate ?: item.year?.toString(),
            videos = videos,
            defaultVideoId = videos.first().id,
        )
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        null
    }
}
