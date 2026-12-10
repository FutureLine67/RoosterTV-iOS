package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal expect object RecordingDocumentStateAccess {
    fun completed(location: String): Boolean
    /** Preference only among this call's freshly admitted owned candidates. */
    fun selected(recordingId: String, startedAtMs: Long, candidates: List<String>): String?
    /** Caller holds shared storage mutex and awaited media reservation. */
    suspend fun deleteExplicit(recording: LiveTvRecording, current: () -> Boolean): Boolean
    fun deleteAutomatic(recording: LiveTvRecording, current: () -> Boolean): Boolean
}
