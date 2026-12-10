package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal data class RecordingDocumentFinalization(val complete: Boolean, val bytes: Long, val problem: String?)

internal expect object RecordingDocumentCapturePlatform {
    suspend fun prepare(recording: LiveTvRecording, destination: String, current: () -> Boolean): LiveTvRecording
    fun check(location: String)
    fun stopWrites(location: String, forced: Boolean = false)
    fun isFinalizing(location: String): Boolean
    suspend fun finish(location: String): RecordingDocumentFinalization?
}
