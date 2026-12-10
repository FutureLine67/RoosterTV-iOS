package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal actual object RecordingDocumentPlayback {
    actual fun externalOwner(): RecordingExternalPlaybackCommand? = null
    actual suspend fun prepare(recording: LiveTvRecording, current: () -> Boolean): RecordingDocumentPlaybackHandle? {
        check(!recording.dir.startsWith("doc-")) { "This recording folder is available on its owning Android device" }
        return null
    }
    actual fun owns(url: String) = false
    actual fun handle(url: String): RecordingDocumentPlaybackHandle? = null
    actual fun protects(location: String) = false
    actual fun releasePlayer(url: String) = Unit
}
