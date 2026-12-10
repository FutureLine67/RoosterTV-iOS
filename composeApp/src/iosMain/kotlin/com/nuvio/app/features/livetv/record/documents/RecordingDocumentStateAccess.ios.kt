package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal actual object RecordingDocumentStateAccess {
    actual fun completed(location: String) = false
    actual fun selected(recordingId: String, startedAtMs: Long, candidates: List<String>): String? = null
    actual suspend fun deleteExplicit(recording: LiveTvRecording, current: () -> Boolean): Boolean = false
    actual fun deleteAutomatic(recording: LiveTvRecording, current: () -> Boolean): Boolean = false
}
