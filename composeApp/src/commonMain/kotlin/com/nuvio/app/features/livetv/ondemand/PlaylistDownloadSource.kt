package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.stalker.StalkerContentKind
import kotlinx.serialization.Serializable

/** Portable catalog identity only; temporary links, portal commands and authorization are never saved. */
@Serializable
data class PlaylistDownloadSource(
    val profileId: Int,
    val itemUid: String,
    val episodeId: String? = null,
    val sourceIdentity: String,
    val categoryUid: String,
    val adult: Boolean,
    val extension: String = "mp4",
) {
    internal val sourceId: String get() = itemUid.split(':', limit = 3).getOrNull(1).orEmpty()
    internal val placeholderUrl: String get() = "stalker://download/file." + extension.lowercase()
        .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }.orEmpty().ifBlank { "mp4" }
}

internal class PlaylistDownloadUnavailableException : IllegalStateException("The provider download is no longer available. Reopen the title and try again.")

internal expect fun playlistPortalDownloadsSupported(): Boolean

/** Cheap admission check is repeated at enqueue and whenever preferences change during a transfer. */
internal fun playlistDownloadSourceAllowed(request: PlaylistDownloadSource): Boolean {
    if (!playlistPortalDownloadsSupported() || request.profileId != ProfileRepository.activeProfileId ||
        request.profileId != LiveTvPreferences.activeProfile.value || request.sourceIdentity.isBlank()) return false
    val source = LiveTvPreferences.currentPlaylists().firstOrNull { it.id == request.sourceId } ?: return false
    if (!source.enabled || !source.importVod || !source.isStalker ||
        runCatching { StalkerGateway.sourceIdentity(source) }.getOrNull() != request.sourceIdentity) return false
    val user = LiveTvPreferences.currentUserState()
    if (user.hidesVodCategory(request.categoryUid)) return false
    val settings = LiveTvPreferences.currentSettings()
    return !ParentalControls.enabled(settings) ||
        ("vod:${request.categoryUid}" !in user.lockedGroups && !(request.adult && settings.lockAdultContent))
}

/** Use freshly read catalog data; a request cannot outlive a provider replacement or permission change. */
internal suspend fun playlistDownloadItem(request: PlaylistDownloadSource): Pair<VodItem, VodEpisode?> {
    if (!playlistDownloadSourceAllowed(request)) throw PlaylistDownloadUnavailableException()
    val item = OnDemandRepository.itemByUid(request.itemUid) ?: throw PlaylistDownloadUnavailableException()
    val categoryUid = "${item.kind.key}:${item.playlistId}:${item.categoryId}"
    if (item.uid != request.itemUid || categoryUid != request.categoryUid || (item.kind == VodKind.SERIES) != (request.episodeId != null) ||
        item.stalker?.sourceIdentity != request.sourceIdentity || OnDemandRepository.isAdult(item) != request.adult)
        throw PlaylistDownloadUnavailableException()
    val episode = request.episodeId?.let { id ->
        OnDemandRepository.info(item)?.episodes?.firstOrNull { it.id == id } ?: throw PlaylistDownloadUnavailableException()
    }
    val ref = if (episode == null) item.stalker else episode.stalker
    if (ref == null || ref.sourceIdentity != request.sourceIdentity ||
        ref.kind !in setOf(StalkerContentKind.VOD, StalkerContentKind.SERIES) || !playlistDownloadSourceAllowed(request))
        throw PlaylistDownloadUnavailableException()
    return item to episode
}
