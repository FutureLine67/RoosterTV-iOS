package com.nuvio.app.features.downloads

// The playlist download folder picker is currently available on Android.
internal actual suspend fun probePlaylistDownloadSize(
    url: String,
    headers: Map<String, String>,
    estimatedBytes: Long?,
): PlaylistDownloadSize? = null
