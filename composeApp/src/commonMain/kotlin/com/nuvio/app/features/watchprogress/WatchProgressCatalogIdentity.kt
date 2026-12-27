package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tracking.parseTrackingExternalIds

private const val CatalogAliasStartupPositionMs = 10_000L
private val catalogProgressImdbPattern = Regex("tt[0-9]+", RegexOption.IGNORE_CASE)

internal fun String?.verifiedProgressImdbId(): String? =
    this?.takeIf(catalogProgressImdbPattern::matches)?.lowercase()

internal fun String.progressTmdbId(): Int? =
    parseTrackingExternalIds(this).tmdb?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()

internal fun WatchProgressEntry.catalogProgressContentId(): String {
    val ids = parseTrackingExternalIds(parentMetaId)
    return when {
        ids.imdb != null -> ids.imdb.verifiedProgressImdbId()
        ids.tmdb != null -> catalogImdbId.verifiedProgressImdbId()
        else -> null
    } ?: parentMetaId
}

internal fun Collection<WatchProgressEntry>.catalogProgressContentId(contentId: String): String =
    parseTrackingExternalIds(contentId).imdb.verifiedProgressImdbId()
        ?: asSequence()
            .filter { it.parentMetaId == contentId }
            .map { it.catalogProgressContentId() }
            .filter { it != contentId }
            .distinct()
            .take(2)
            .toList()
            .singleOrNull()
        ?: contentId

private data class CatalogProgressEpisode(
    val contentId: String,
    val type: String,
    val season: Int?,
    val episode: Int?,
)

/** Local playback projection. The server rows and their progress keys are kept intact. */
internal fun Collection<WatchProgressEntry>.coalesceCatalogProgress(): List<WatchProgressEntry> {
    val catalogEntries = groupBy { entry ->
        val contentId = entry.catalogProgressContentId().verifiedProgressImdbId()
        val type = TmdbService.normalizeMediaType(entry.parentMetaType)
        if (contentId == null || (type != "movie" && type != "tv") ||
            (type == "tv" && (entry.seasonNumber == null || entry.episodeNumber == null))
        ) null else CatalogProgressEpisode(contentId, type, entry.seasonNumber, entry.episodeNumber)
    }

    return catalogEntries.flatMap { (identity, entries) ->
        if (identity == null) return@flatMap entries
        val newest = entries.maxWith(watchProgressEntryFreshnessComparator)
        val hasMultipleAliases = entries.any { it.parentMetaId != newest.parentMetaId }
        if (!hasMultipleAliases) {
            return@flatMap entries.map { it.withCatalogPlaybackIdentity(identity.contentId, it.lastUpdatedEpochMs) }
        }
        val selected = if (!newest.hasEstablishedCatalogProgress()) {
            entries.filter { it.parentMetaId != newest.parentMetaId && it.hasEstablishedCatalogProgress() }
                .maxWithOrNull(watchProgressEntryFreshnessComparator) ?: newest
        } else newest
        listOf(selected.withCatalogPlaybackIdentity(identity.contentId, newest.lastUpdatedEpochMs))
    }
}

private fun WatchProgressEntry.hasEstablishedCatalogProgress(): Boolean =
    isEffectivelyCompleted || lastPositionMs >= CatalogAliasStartupPositionMs ||
        (durationMs <= 0L && (normalizedProgressPercent ?: 0f) >= 1f)

private fun WatchProgressEntry.withCatalogPlaybackIdentity(
    catalogId: String,
    lastUpdated: Long,
): WatchProgressEntry {
    val catalogVideoId = catalogVideoId(videoId, parentMetaId, catalogId, seasonNumber, episodeNumber)
    val normalizedType = when (TmdbService.normalizeMediaType(parentMetaType)) {
        "tv" -> "series"
        else -> "movie"
    }
    if (catalogId == parentMetaId && lastUpdated == lastUpdatedEpochMs && normalizedType == parentMetaType) {
        return this
    }
    return copy(
        parentMetaId = catalogId,
        parentMetaType = normalizedType,
        videoId = catalogVideoId,
        lastUpdatedEpochMs = lastUpdated,
        progressKey = resolvedProgressKey(),
    )
}


internal fun catalogVideoId(
    videoId: String,
    parentId: String,
    catalogId: String,
    season: Int?,
    episode: Int?,
): String = when {
    videoId == parentId -> catalogId
    season != null && episode != null && videoId == "$parentId:$season:$episode" -> "$catalogId:$season:$episode"
    else -> videoId
}

internal fun List<WatchProgressEntry>.resolveCatalogProgressForVideo(
    videoId: String,
    parentMetaId: String?,
    seasonNumber: Int?,
    episodeNumber: Int?,
): WatchProgressEntry? {
    val original = resolveProgressForVideo(videoId, parentMetaId, seasonNumber, episodeNumber)
    val parentId = parentMetaId ?: original?.parentMetaId ?: return original
    val catalogId = catalogProgressContentId(parentId).verifiedProgressImdbId() ?: return original
    val catalogVideo = catalogVideoId(
        videoId, parentId, catalogId, seasonNumber ?: original?.seasonNumber, episodeNumber ?: original?.episodeNumber,
    )
    return filter { it.catalogProgressContentId() == catalogId }
        .coalesceCatalogProgress()
        .resolveProgressForVideo(catalogVideo, catalogId, seasonNumber, episodeNumber) ?: original
}

internal fun List<WatchProgressEntry>.entriesForCatalogVideoRemoval(
    videoIds: Collection<String>,
    parentMetaId: String?,
): List<WatchProgressEntry> {
    val catalogId = parentMetaId?.let { catalogProgressContentId(it) }
    val directMatches = filter { entry ->
        (parentMetaId == null || parentMetaId == entry.parentMetaId) && entry.videoId in videoIds
    }.toSet()
    val episodes = directMatches.mapTo(mutableSetOf()) { entry ->
        Triple(entry.catalogProgressContentId(), entry.seasonNumber, entry.episodeNumber)
    }
    return filter { entry ->
        val id = entry.catalogProgressContentId()
        val canonicalVideo = catalogVideoId(entry.videoId, entry.parentMetaId, id, entry.seasonNumber, entry.episodeNumber)
        (parentMetaId == null || catalogId == id) &&
            (entry in directMatches || canonicalVideo in videoIds ||
                (id.verifiedProgressImdbId() != null && Triple(id, entry.seasonNumber, entry.episodeNumber) in episodes))
    }
}
