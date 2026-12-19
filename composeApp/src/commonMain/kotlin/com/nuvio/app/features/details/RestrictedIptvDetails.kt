package com.nuvio.app.features.details

import com.nuvio.app.features.home.MetaPreview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.OnDemandStreams
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.playlistPortalDownloadsSupported
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.CancellationException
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

internal suspend fun restrictedIptvDetails(type: String, id: String, hint: MetaPreview? = null): List<MetaDetails> {
    if (!OnDemandRepository.hasContent.value) return emptyList()
    val kind = if (ServerMediaKind.fromContentType(type) == ServerMediaKind.MOVIE) VodKind.MOVIE else VodKind.SERIES
    val nativeUid = id.takeIf { it.startsWith("${OnDemandPlayback.PROVIDER_ID}:") }
        ?.removePrefix("${OnDemandPlayback.PROVIDER_ID}:")
    if (!LiveTvPreferences.currentSettings().onDemandEnabled) return emptyList()
    val tmdbId = if (nativeUid == null) TmdbService.ensureTmdbId(id, type) else null
    var items = OnDemandRepository.detailsItems(kind, tmdbId, nativeUid)
    if (items.isEmpty() && nativeUid == null && tmdbId != null) {
        // Use metadata only for matching the requested title to a configured provider.
        val identity = hint?.let { MetaDetails(id, type, it.name, releaseInfo = it.releaseInfo) } ?: withTimeoutOrNull(8_000) {
            TmdbMetadataService.fetchStandaloneMeta(type, "tmdb:$tmdbId", TmdbSettingsRepository.snapshot())
        }
        if (identity != null) items = OnDemandRepository.detailsItems(kind, tmdbId, null,
            identity.name, identity.releaseInfo?.take(4)?.toIntOrNull())
    }
    return items.mapNotNull { item ->
        try {
            val playlist = OnDemandRepository.playlist(item.playlistId) ?: return@mapNotNull null
            val info = OnDemandRepository.info(item, forceRefresh = true)
            val episodes = info?.episodes.orEmpty().filter { it.url.isNotBlank() }
            fun stream(url: String, episode: com.nuvio.app.features.livetv.ondemand.VodEpisode?): StreamItem = StreamItem(
                name = playlist.name, url = url, addonName = OnDemandStreams.GROUP_NAME, addonId = OnDemandStreams.GROUP_ID,
                sourceName = playlist.name,
                stalkerSourceId = playlist.id.takeIf { playlist.isStalker }, stalkerStream = episode?.stalker ?: item.stalker,
                playlistDownloadUid = item.uid.takeIf { !playlist.isStalker || playlistPortalDownloadsSupported() },
                playlistDownloadEpisodeId = episode?.id,
                behaviorHints = StreamBehaviorHints(proxyHeaders = StreamProxyHeaders(request = OnDemandRepository.headersFor(item))),
            )
            val videos = if (kind == VodKind.MOVIE) {
                val url = OnDemandRepository.movieUrl(item)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                listOf(MetaVideo(id, item.displayTitle, streams = listOf(stream(url, null))))
            } else episodes.map { episode -> MetaVideo("$id:${episode.season}:${episode.episode}", episode.title,
                season = episode.season, episode = episode.episode, thumbnail = episode.image, overview = episode.plot,
                runtime = episode.durationSecs?.let { (it / 60).coerceAtLeast(1) }, streams = listOf(stream(episode.url, episode))) }
            if (videos.isEmpty()) return@mapNotNull null
            MetaDetails(id, type, item.displayTitle, poster = info?.cover ?: item.icon,
                background = info?.backdrop ?: item.icon, description = info?.plot ?: item.plot,
                releaseInfo = info?.releaseDate ?: item.year?.toString(), videos = videos,
                defaultVideoId = videos.first().id)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
    }
}
