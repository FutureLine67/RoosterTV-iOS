package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.nuvio.app.features.livetv.record.RecordingRetention

internal actual object RecordingDocumentStateAccess {
    actual fun completed(location: String): Boolean = RecordingDocumentFiles.entry(location)?.let {
        it.phase in setOf(RecordingDocumentPhase.COMPLETE, RecordingDocumentPhase.PUBLISHED, RecordingDocumentPhase.DELETING) &&
            it.media.isNotEmpty() && it.media.all { media -> media.complete }
    } == true
    actual fun selected(recordingId: String, startedAtMs: Long, candidates: List<String>): String? {
        val context = RecordingPlatform.context() ?: return null
        return RecordingDocumentsAndroid.backend(context).registry.cachedState()?.selected?.firstOrNull {
            it.recordingId == recordingId && it.startedAtMs == startedAtMs && it.location in candidates
        }?.location
    }
    actual suspend fun deleteExplicit(recording: LiveTvRecording, current: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (RecordingDocumentIds.location(recording.dir) == null) return@withContext false
        val entry = RecordingDocumentFiles.entry(recording.dir) ?: return@withContext false
        if (entry.recordingId != recording.id || entry.startedAtMs != recording.startedAtMs || !current()) return@withContext false
        RecordingDocumentFiles.delete(recording.dir, true, current)
    }
    actual fun deleteAutomatic(recording: LiveTvRecording, current: () -> Boolean): Boolean {
        val text = RecordingDocumentFiles.readText("${recording.dir}/info.json") ?: return false
        if (!current() || recording.keepForever || !RecordingRetention.metadataMatches(text, recording) ||
            RecordingRetention.protectsPlayback(recording, RecordingDocumentFiles.readText("${recording.dir}/${RecordingRetention.PLAYBACK_FILE}"))) return false
        return RecordingDocumentFiles.delete(recording.dir, false, current)
    }
}
