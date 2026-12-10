package com.nuvio.app.features.livetv.record

internal actual object RecordingCommercialPlatform {
    actual fun available() = false
    actual fun supports(recording: LiveTvRecording) = false
    actual fun environmentReady() = false
    actual suspend fun markers(recording: LiveTvRecording, current: () -> Boolean) = emptyList<CommercialBreak>()
    actual suspend fun scan(recording: LiveTvRecording, current: () -> Boolean, progress: (Int) -> Unit): RecordingCommercialPublication =
        error("Commercial detection is unavailable on this platform")
    actual suspend fun commit(recording: LiveTvRecording, publication: RecordingCommercialPublication, current: () -> Boolean) = false
}
