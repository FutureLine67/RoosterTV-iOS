package com.nuvio.app.connect

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.isWatchProgressComplete

/** Apply one server-confirmed anonymous guest fact to the paired phone profile. */
internal fun applyAnonymousGuestReceipt(profileId: Int, receipt: ConnectAnonymousReceipt): Boolean {
    if (!receipt.watchConfirmed) return false
    if (ProfileRepository.activeProfileId != profileId) return false
    val content = receipt.content
    when (ConnectAnonymousLocalHistory.applyDurably(profileId, receipt)) {
        ConnectGuestReceiptWrite.Failed -> return false
        ConnectGuestReceiptWrite.Suppressed -> return true
        ConnectGuestReceiptWrite.Applied -> Unit
    }
    if (content.kind == "live" || content.kind == "catchup") {
        // The exact program identity remains in the durable Connect history even
        // when the TV's channel source is not installed on this phone.
        val stationId = content.stationId?.takeIf { it.isNotBlank() } ?: return false
        return LiveTvPreferences.recordWatchedDurably(profileId, stationId)
    }
    if (content.kind != "movie" && content.kind != "episode") return false
    val catalogId = content.catalogId?.takeIf { it.isNotBlank() } ?: return false
    val videoId = content.videoId?.takeIf { it.isNotBlank() } ?: return false
    val duration = receipt.durationMs?.coerceAtLeast(0L) ?: 0L
    val position = receipt.positionMs.coerceAtLeast(0L)
    val series = content.kind == "episode"
    val entry = WatchProgressEntry(
        contentType = if (series) "series" else "movie",
        parentMetaId = catalogId,
        parentMetaType = if (series) "series" else "movie",
        videoId = videoId,
        title = receipt.preview?.title?.takeIf { it.isNotBlank() } ?: catalogId,
        poster = receipt.preview?.artworkUrl,
        episodeThumbnail = if (series) receipt.preview?.artworkUrl else null,
        seasonNumber = content.season,
        episodeNumber = content.episode,
        lastPositionMs = position,
        durationMs = duration,
        lastUpdatedEpochMs = receipt.observedAtMs,
        isCompleted = isWatchProgressComplete(position, duration, receipt.eventKind == "ended"),
    )
    return WatchProgressRepository.applyExternalProgressDurably(profileId, listOf(entry))
}
