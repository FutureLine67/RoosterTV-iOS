package com.nuvio.app.features.details

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.CINEMETA_MANIFEST_URL
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodTitles
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.catalogIds
import com.nuvio.app.features.servers.MatchRequest
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerItemDetails
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerMatcher
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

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

internal data class RestrictedMetaResult(
    val meta: MetaDetails,
    val serverDetails: List<ServerItemDetails>,
    val catalogId: String?,
    val catalogMeta: MetaDetails? = null,
)

internal fun isRestrictedNativeTitle(id: String): Boolean =
    ServerItemRef.isServerId(id) || id.startsWith("${OnDemandPlayback.PROVIDER_ID}:")

internal suspend fun resolveRestrictedCatalogId(type: String, sourceId: String): String? = withTimeoutOrNull(8_000) {
    val kind = ServerMediaKind.fromContentType(type) ?: return@withTimeoutOrNull null
    val server = ServerItemRef.parse(sourceId)
    var name: String? = null
    var year: Int? = null
    val ids = when {
        server != null -> {
            if (ServerRepository.enabledConnections().none { it.id == server.connectionId && it.selectedLibraries(kind).isNotEmpty() }) {
                return@withTimeoutOrNull null
            }
            val details = sourceOrEmpty { listOf(ServerCatalog.details(server)) }.firstOrNull()
            name = details?.meta?.name
            year = details?.meta?.releaseInfo?.take(4)?.toIntOrNull()
            details?.externalIds
        }
        sourceId.startsWith("${OnDemandPlayback.PROVIDER_ID}:") -> {
            val uid = sourceId.removePrefix("${OnDemandPlayback.PROVIDER_ID}:")
            val item = OnDemandRepository.detailsItems(VodKind.of(kind.contentType), null, uid).firstOrNull()
                ?: return@withTimeoutOrNull null
            name = item.displayTitle
            year = VodTitles.releaseYearInName(item.name) ?: item.year
            val tmdb = item.tmdbId?.toLongOrNull()?.takeIf { it > 0 } ?:
                withTimeoutOrNull(1_500) {
                    sourceOrEmpty { listOfNotNull(OnDemandRepository.match(item)?.tmdbId?.toLongOrNull()) }.firstOrNull()
                }
            TrackingExternalIds(tmdb = tmdb)
        }
        else -> null
    } ?: return@withTimeoutOrNull null
    ids.imdb?.takeIf { it.startsWith("tt") }?.let { return@withTimeoutOrNull it }
    val convertedImdb = ids.tmdb?.toInt()?.let { tmdb ->
        withTimeoutOrNull(1_500) { sourceOrEmpty { listOfNotNull(TmdbService.tmdbToImdb(tmdb, type)) }.firstOrNull() }
    }
    convertedImdb ?: findCentralImdbId(kind.contentType, name, year) ?: ids.catalogIds().firstOrNull()
}

internal suspend fun resolveImdbForIptvTmdbId(
    type: String,
    tmdbId: Int,
    knownTitle: String?,
): String? {
    val kind = ServerMediaKind.fromContentType(type) ?: return null
    if (!OnDemandRepository.hasContent.value) return null
    // A provider can supply TMDB IDs even on installations without a TMDB API key.
    val matches = OnDemandRepository.detailsItems(VodKind.of(kind.contentType), tmdbId.toString(), null)
    val identities = matches.mapNotNull { item ->
        val year = item.year ?: VodTitles.yearInTitle(item.name) ?: return@mapNotNull null
        item.displayTitle to year
    }
    val knownTitleKey = knownTitle?.let(VodTitles::coreKey)
    // Language and quality variants share a TMDB ID but can have different display names.
    val matchingTitle = identities.filter { (name, _) -> VodTitles.coreKey(name) == knownTitleKey }
    val (name, year) = matchingTitle.ifEmpty { identities }
        .distinctBy { (name, year) -> VodTitles.coreKey(name) to year }
        .singleOrNull() ?: return null
    return findCentralImdbId(kind.contentType, name, year)
}

private suspend fun findCentralImdbId(type: String, title: String?, year: Int?): String? = coroutineScope {
    val name = title?.trim()?.takeIf { it.isNotEmpty() } ?: return@coroutineScope null
    if (year == null) return@coroutineScope null
    val titleKey = VodTitles.coreKey(name)
    val searches = VodTitles.catalogLookupNames(name).map { query ->
        query to async {
            withTimeoutOrNull(3_500) {
                sourceOrEmpty { fetchCatalogPage(CINEMETA_MANIFEST_URL, type, "top", search = query).items }
            }.orEmpty().filter { it.id.startsWith("tt") && VodTitles.coreKey(it.name) == titleKey &&
                year == (it.releaseInfo ?: it.rawReleaseDate)?.take(4)?.toIntOrNull() }
        }
    }
    try {
        for ((query, response) in searches) {
            val matches = response.await()
            val exactIds = matches.filter { it.name.equals(query, ignoreCase = true) }.map { it.id }.distinct()
            if (exactIds.isNotEmpty()) return@coroutineScope exactIds.singleOrNull()
            val comparableIds = matches.map { it.id }.distinct()
            if (comparableIds.isNotEmpty()) return@coroutineScope comparableIds.singleOrNull()
        }
        null
    } finally {
        searches.forEach { (_, response) -> response.cancel() }
    }
}

internal suspend fun resolveRestrictedMeta(
    type: String,
    id: String,
    sourceId: String? = null,
    preview: MetaPreview? = null,
): RestrictedMetaResult? {
    val kind = ServerMediaKind.fromContentType(type) ?: return null
    val origin = sourceId ?: id
    val nativeServer = ServerItemRef.parse(origin)
    val nativeIptv = origin.removePrefix("${OnDemandPlayback.PROVIDER_ID}:").takeIf { it != origin }
    val server = nativeServer?.let { ref ->
        if (ServerRepository.enabledConnections().none { it.id == ref.connectionId && it.selectedLibraries(kind).isNotEmpty() }) {
            return@let null
        }
        sourceOrEmpty { listOf(ServerCatalog.details(ref)) }.firstOrNull()
            ?.takeIf { ServerMediaKind.fromContentType(it.meta.type) == kind }
    }
    val iptvItem = nativeIptv?.let { uid ->
        OnDemandRepository.detailsItems(VodKind.of(kind.contentType), null, uid).firstOrNull()
    }
    if (sourceId == null && ((nativeServer != null && server == null) || (nativeIptv != null && iptvItem == null))) return null
    val sharedIds = parseTrackingExternalIds(id)
    val ids = when {
        sharedIds.catalogIds().isNotEmpty() -> sharedIds.mergeMissing(
            server?.externalIds ?: TrackingExternalIds(tmdb = iptvItem?.tmdbId?.toLongOrNull()?.takeIf { it > 0 }),
        )
        server != null -> server.externalIds
        iptvItem != null -> {
            val tmdb = iptvItem.tmdbId?.toLongOrNull()?.takeIf { it > 0 } ?: withTimeoutOrNull(5_000) {
                sourceOrEmpty { listOfNotNull(OnDemandRepository.match(iptvItem)?.tmdbId?.toLongOrNull()) }.firstOrNull()
            }
            TrackingExternalIds(tmdb = tmdb)
        }
        else -> parseTrackingExternalIds(id)
    }
    val catalogId = ids.catalogIds().firstOrNull()
    val servers = (listOfNotNull(server) + restrictedServerDetails(kind, id, ids, nativeServer))
        .filter { ServerMediaKind.fromContentType(it.meta.type) == kind }
    val sourceHint = iptvItem?.let { MetaPreview(id, type, it.displayTitle, releaseInfo = it.year?.toString()) }
        ?: server?.meta?.let { MetaPreview(id, type, it.name, releaseInfo = it.releaseInfo) }
    val catalogMeta = if (sourceHint == null && preview?.releaseInfo?.take(4)?.toIntOrNull() == null &&
        catalogId != null && OnDemandRepository.hasContent.value
    ) {
        MetaDetailsRepository.fetchRestrictedCatalogPresentation(kind.contentType, catalogId)
    } else null
    val hint = sourceHint ?: catalogMeta?.let { MetaPreview(id, type, it.name, releaseInfo = it.releaseInfo) }
        ?: preview?.takeIf { catalogId != null }
    val iptv = sourceOrEmpty {
        restrictedIptvDetails(type, id, hint, ids.tmdb?.let { "tmdb:$it" } ?: catalogId, origin)
    }
    val downloads = listOfNotNull(downloadedDetails(type, id), catalogId?.takeIf { it != id }?.let { downloadedDetails(type, it) })
    val meta = mergeRestrictedDetails(type, id, servers.map { it.meta } + iptv + downloads) ?: return null
    return RestrictedMetaResult(meta, servers, catalogId, catalogMeta)
}

/** The catalog supplies presentation; the matched sources determine which episodes can play. */
internal fun MetaDetails.withCatalogPresentation(catalog: MetaDetails): MetaDetails {
    val episodes = catalog.videos.filter { it.season != null && it.episode != null }
        .associateBy { it.season to it.episode }
    return catalog.copy(
        id = id,
        type = type,
        name = catalog.name.ifBlank { name },
        poster = catalog.poster ?: poster,
        background = catalog.background ?: background,
        description = catalog.description ?: description,
        releaseInfo = catalog.releaseInfo ?: releaseInfo,
        defaultVideoId = defaultVideoId,
        hasScheduledVideos = false,
        videos = videos.map { video ->
            val episode = episodes[video.season to video.episode]
            if (episode == null) video else video.copy(
                title = episode.title.ifBlank { video.title },
                thumbnail = episode.thumbnail ?: video.thumbnail,
                overview = episode.overview ?: video.overview,
                released = episode.released ?: video.released,
                runtime = episode.runtime ?: video.runtime,
                rating = episode.rating ?: video.rating,
            )
        },
        seasonPosters = (seasonPosters + catalog.seasonPosters).filterKeys { season -> videos.any { it.season == season } },
    )
}

internal fun mergeRestrictedDetails(type: String, id: String, sources: List<MetaDetails>): MetaDetails? {
    val matching = sources.filter { ServerMediaKind.fromContentType(it.type) == ServerMediaKind.fromContentType(type) }
    val first = matching.firstOrNull() ?: return null
    val sharedId = parseTrackingExternalIds(id).catalogIds().isNotEmpty()
    if (ServerMediaKind.fromContentType(type) != ServerMediaKind.SERIES) {
        val videos = matching.flatMap { it.videos }.filter { it.available }
        val video = videos.firstOrNull()?.let { if (sharedId) it.copy(id = id) else it }
        return first.copy(id = id, type = type, defaultVideoId = video?.id ?: first.defaultVideoId, videos = listOfNotNull(
            video?.copy(streams = videos.flatMap { it.streams }.distinct()),
        ))
    }
    val videos = matching.flatMap { it.videos }.filter { it.available }
        .groupBy { video -> video.season?.let { season -> video.episode?.let { season to it } } ?: video.id }
        .values.map { matches ->
            val video = matches.first()
            val videoId = if (sharedId && video.season != null && video.episode != null) {
                "$id:${video.season}:${video.episode}"
            } else video.id
            video.copy(id = videoId, streams = matches.flatMap { it.streams }.distinct())
        }
        .sortedWith(compareBy({ it.season }, { it.episode }, { it.id }))
    if (videos.isEmpty()) return null
    val seasons = videos.mapNotNull { it.season }.toSet()
    return first.copy(id = id, type = type, videos = videos, hasScheduledVideos = false,
        defaultVideoId = first.defaultVideoId?.let { selected ->
            val previous = first.videos.firstOrNull { it.id == selected }
            videos.firstOrNull {
                it.id == selected || (previous?.season != null && previous.episode != null &&
                    it.season == previous.season && it.episode == previous.episode)
            }?.id
        } ?: videos.first().id,
        seasonPosters = first.seasonPosters.filterKeys { it in seasons })
}

private suspend fun <T> sourceOrEmpty(load: suspend () -> List<T>): List<T> = try {
    load()
} catch (error: Exception) {
    if (error is CancellationException) throw error
    emptyList()
}

private suspend fun restrictedServerDetails(
    kind: ServerMediaKind,
    id: String,
    ids: TrackingExternalIds,
    native: ServerItemRef?,
): List<ServerItemDetails> {
    if (ids.catalogIds().isEmpty()) return emptyList()
    return ServerRepository.enabledConnections().flatMap { connection ->
        if (connection.selectedLibraries(kind).isEmpty()) return@flatMap emptyList()
        sourceOrEmpty {
            val refs = if (ServerMatcher.shared.supports(connection, kind)) {
                    // An explicit empty name prevents recursive metadata loading.
                    val request = MatchRequest(kind, id, ids, name = "")
                    ServerMatcher.shared.titleItemIds(connection, request, false).map { ServerItemRef(connection.id, it) }
                } else emptyList()
            refs.filterNot { it == native }.flatMap { ref -> sourceOrEmpty { listOf(ServerCatalog.details(ref)) } }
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
