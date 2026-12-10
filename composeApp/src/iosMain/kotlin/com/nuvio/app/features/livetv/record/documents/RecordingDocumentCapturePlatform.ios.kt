package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal actual object RecordingDocumentCapturePlatform {
    actual suspend fun prepare(recording: LiveTvRecording, destination: String, current: () -> Boolean): LiveTvRecording =
        throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_PROVIDER)
    actual fun check(location: String) = Unit
    actual fun stopWrites(location: String, forced: Boolean) = Unit
    actual fun isFinalizing(location: String) = false
    actual suspend fun finish(location: String): RecordingDocumentFinalization? = null
}
