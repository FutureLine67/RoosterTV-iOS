package com.nuvio.app.features.downloads

internal data class PlaylistDownloadSize(val bytes: Long, val estimated: Boolean)

internal expect suspend fun probePlaylistDownloadSize(
    url: String,
    headers: Map<String, String>,
    estimatedBytes: Long?,
): PlaylistDownloadSize?

internal fun estimatePlaylistDownloadBytes(bitrateKbps: Int?, durationSeconds: Int?): Long? {
    val bytesPerSecond = bitrateKbps?.takeIf { it > 0 }?.toLong()?.times(125L) ?: return null
    val seconds = durationSeconds?.takeIf { it > 0 } ?: return null
    return if (seconds <= Long.MAX_VALUE / bytesPerSecond) bytesPerSecond * seconds else null
}
