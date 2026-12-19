package com.nuvio.app.features.details

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.catalogIds
import com.nuvio.app.features.servers.MatchRequest
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerItemDetails
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerMatcher
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException

internal fun restrictedMediaScope(): List<Any?> {
    ServerRepository.ensureLoaded()
    DownloadsRepository.ensureLoaded()
    return listOf(ProfileRepository.activeProfileId, ServerRepository.uiState.value.revision,
        DownloadsRepository.uiState.value.completedItems, restrictedIptvScope())
}

private val restrictedScopeLock = SynchronizedObject()
private var lastRestrictedScope: List<Any?>? = null
private var restrictedScopeRevision = 0L

/** Keep search keys compact even when an IPTV inventory contains hundreds of thousands of titles. */
internal fun restrictedMediaRevision(current: List<Any?> = restrictedMediaScope()): Long =
    synchronized(restrictedScopeLock) {
        if (lastRestrictedScope != current) {
            lastRestrictedScope = current
            restrictedScopeRevision++
        }
        restrictedScopeRevision
    }

@Composable
internal fun observeRestrictedMediaScope(): Long? {
    if (!AppFeaturePolicy.sourceLibraryOnly) return null
    val servers by ServerRepository.uiState.collectAsStateWithLifecycle()
    val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val iptv = observeRestrictedIptvScope()
    return restrictedMediaRevision(listOf(ProfileRepository.activeProfileId, servers.revision, downloads.completedItems, iptv))
}

internal data class RestrictedMetaResult(val meta: MetaDetails, val serverDetails: List<ServerItemDetails>)

internal suspend fun resolveRestrictedMeta(type: String, id: String, includeRelated: Boolean = true, hint: MetaPreview? = null): RestrictedMetaResult? {
    val kind = ServerMediaKind.fromContentType(type) ?: return null
    val servers = restrictedServerDetails(kind, id, hint).filter { ServerMediaKind.fromContentType(it.meta.type) == kind }
    val downloads = downloadedDetails(type, id)
    val cinemeta = sourceOrEmpty { listOfNotNull(restrictedCinemetaMeta(type, id)) }.firstOrNull()
    val identity = hint ?: cinemeta?.let { MetaPreview(id, type, it.name, releaseInfo = it.releaseInfo) }
    val iptv = sourceOrEmpty { restrictedIptvDetails(type, id, identity) }
    val playable = mergeRestrictedDetails(type, id, servers.map { it.meta } + iptv + listOfNotNull(downloads)) ?: return null
    val meta = cinemeta?.copy(id = id, type = type, videos = playable.videos,
        defaultVideoId = playable.defaultVideoId, seasonPosters = playable.seasonPosters)
        ?: playable
    if (!includeRelated) return RestrictedMetaResult(meta, servers)
    return RestrictedMetaResult(meta.copy(
        moreLikeThis = ServerCatalog.playablePreviews(meta.moreLikeThis),
        collectionItems = ServerCatalog.playablePreviews(meta.collectionItems),
    ), servers)
}

/** Validates saved and enriched previews without recursively expanding their related titles. */
internal suspend fun restrictedPlayablePreviews(previews: List<MetaPreview>): List<MetaPreview> {
    val sourceScope = restrictedMediaScope()
    val result = previews.mapNotNull { preview ->
        try {
            val available = resolveRestrictedMeta(preview.type, preview.id, includeRelated = false, hint = preview) ?: return@mapNotNull null
            preview.copy(id = available.serverDetails.firstOrNull()?.meta?.id ?: preview.id)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
    }
    return result.takeIf { sourceScope == restrictedMediaScope() }.orEmpty()
}

internal fun mergeRestrictedDetails(type: String, id: String, sources: List<MetaDetails>): MetaDetails? {
    val matching = sources.filter { ServerMediaKind.fromContentType(it.type) == ServerMediaKind.fromContentType(type) }
    val first = matching.firstOrNull() ?: return null
    if (ServerMediaKind.fromContentType(type) != ServerMediaKind.SERIES) return first.copy(id = id, type = type)
    val videos = matching.flatMap { it.videos }.filter { it.available }
        .distinctBy { video -> video.season?.let { season -> video.episode?.let { season to it } } ?: video.id }
        .sortedWith(compareBy({ it.season }, { it.episode }, { it.id }))
    if (videos.isEmpty()) return null
    val seasons = videos.mapNotNull { it.season }.toSet()
    return first.copy(id = id, type = type, videos = videos, hasScheduledVideos = false,
        defaultVideoId = first.defaultVideoId?.takeIf { selected -> videos.any { it.id == selected } } ?: videos.first().id,
        seasonPosters = first.seasonPosters.filterKeys { it in seasons })
}

private suspend fun <T> sourceOrEmpty(load: suspend () -> List<T>): List<T> = try {
    load()
} catch (error: Exception) {
    if (error is CancellationException) throw error
    emptyList()
}

private suspend fun restrictedServerDetails(kind: ServerMediaKind, id: String, hint: MetaPreview?): List<ServerItemDetails> {
    val native = ServerItemRef.parse(id)
    val ids = parseTrackingExternalIds(id)
    return ServerRepository.enabledConnections().flatMap { connection ->
        if (connection.selectedLibraries(kind).isEmpty()) return@flatMap emptyList()
        sourceOrEmpty {
            val refs = if (native != null) listOfNotNull(native.takeIf { it.connectionId == connection.id })
                else if (ids.catalogIds().isNotEmpty() && ServerMatcher.shared.supports(connection, kind)) {
                    // A supplied name, or an explicit empty one, prevents recursive metadata-only loading.
                    val request = MatchRequest(kind, id, ids, name = hint?.name.orEmpty(), year = hint?.releaseInfo?.take(4)?.toIntOrNull())
                    ServerMatcher.shared.titleItemIds(connection, request, false).map { ServerItemRef(connection.id, it) }
                } else emptyList()
            refs.flatMap { ref -> sourceOrEmpty { listOf(ServerCatalog.details(ref)) } }
        }
    }
}

private fun downloadedDetails(type: String, id: String): MetaDetails? {
    DownloadsRepository.ensureLoaded()
    val items = DownloadsRepository.uiState.value.completedItems.filter { item ->
        item.parentMetaId == id && item.parentMetaType == type &&
            DownloadsRepository.findPlayableDownload(id, item.seasonNumber, item.episodeNumber, item.videoId)?.id == item.id
    }
    val first = items.firstOrNull() ?: return null
    return MetaDetails(id, type, first.title, poster = first.poster, background = first.background, logo = first.logo,
        videos = items.filter { it.isEpisode }.map { item -> MetaVideo(item.videoId,
            item.episodeTitle ?: item.title, thumbnail = item.episodeThumbnail,
            season = item.seasonNumber, episode = item.episodeNumber) })
}
