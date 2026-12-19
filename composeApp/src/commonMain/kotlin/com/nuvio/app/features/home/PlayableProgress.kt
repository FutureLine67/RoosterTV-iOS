package com.nuvio.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlinx.coroutines.CancellationException

@Composable
internal fun playableProgress(items: List<ContinueWatchingItem>, profileId: Int): List<ContinueWatchingItem> {
    if (!AppFeaturePolicy.sourceLibraryOnly || items.isEmpty()) return items
    val availabilityScope = com.nuvio.app.features.details.observeRestrictedMediaScope()
    return key(profileId, items, availabilityScope) {
        val playable by produceState(emptyList<ContinueWatchingItem>()) {
            value = items.filter { item ->
                try {
                    item.hasPlaybackSource(profileId)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
            }
        }
        playable
    }
}

private suspend fun ContinueWatchingItem.hasPlaybackSource(profileId: Int): Boolean {
    val prefix = "${OnDemandPlayback.PROVIDER_ID}:"
    if (videoId.startsWith(prefix)) {
        val uid = videoId.removePrefix(prefix).let { id ->
            if (seasonNumber != null && episodeNumber != null) id.removeSuffix(":$seasonNumber:$episodeNumber") else id
        }
        val item = OnDemandRepository.detailsItems(VodKind.of(parentMetaType), null, uid).firstOrNull() ?: return false
        val episode = if (item.kind == VodKind.SERIES) {
            OnDemandRepository.info(item)?.episodes?.firstOrNull {
                it.season == seasonNumber && it.episode == episodeNumber && it.url.isNotBlank()
            } ?: return false
        } else null
        return OnDemandPlayback.streamSelection(item, episode, null, profileId) != null &&
            (episode != null || !OnDemandRepository.movieUrl(item).isNullOrBlank())
    }
    if ((parentMetaType == "series" || parentMetaType == "tv") && seasonNumber != null && episodeNumber != null) {
        val current = com.nuvio.app.features.details.MetaDetailsRepository.fetch(parentMetaType, parentMetaId) ?: return false
        if (current.videos.none { it.available && it.season == seasonNumber && it.episode == episodeNumber }) return false
    }
    if (DownloadsRepository.findPlayableDownload(parentMetaId, seasonNumber, episodeNumber, videoId) != null) return true
    if (ServerStreams.sources(parentMetaType, videoId, seasonNumber, episodeNumber).any { it.load().streams.isNotEmpty() }) return true
    return OnDemandRepository.sourcesFor(parentMetaType, parentMetaId.removePrefix("tmdb:").takeIf {
        parentMetaId.startsWith("tmdb:")
    }, title, null, seasonNumber, episodeNumber).any { it.url.isNotBlank() }
}
