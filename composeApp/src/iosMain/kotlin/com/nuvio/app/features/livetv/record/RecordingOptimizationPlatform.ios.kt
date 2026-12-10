package com.nuvio.app.features.livetv.record

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal actual object RecordingOptimizationPlatform {
    actual val foreground: StateFlow<Boolean> = MutableStateFlow(false)
    actual fun unavailableReason(): String? = "Recording conversion is not available on this device"
    actual suspend fun convert(recording: LiveTvRecording, progress: (Int) -> Unit) = RecordingOptimizationState("SKIPPED", message = unavailableReason())
}
