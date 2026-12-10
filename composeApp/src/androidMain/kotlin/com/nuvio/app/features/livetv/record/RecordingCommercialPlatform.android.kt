package com.nuvio.app.features.livetv.record

import kotlinx.coroutines.*

internal actual object RecordingCommercialPlatform {
    actual fun available(): Boolean = RecordingPlatform.context()?.let { RecordingCommercialProcess.binary(it).let { file -> file.isFile && file.canExecute() } } == true
    actual fun supports(recording: LiveTvRecording): Boolean = RecordingCommercialFiles.supports(recording)
    actual fun environmentReady(): Boolean = RecordingPlatform.context()?.let(RecordingCommercialProcess::ready) == true
    actual suspend fun markers(recording: LiveTvRecording, current: () -> Boolean): List<CommercialBreak> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (recording.dir.startsWith("doc-")) {
            return@withContext com.nuvio.app.features.livetv.record.documents.RecordingDocumentMarkers.read(recording, current)
        }
        RecordingCommercialFiles.markers(recording, current).also { currentCoroutineContext().ensureActive() }
    }
    actual suspend fun scan(recording: LiveTvRecording, current: () -> Boolean, progress: (Int) -> Unit): RecordingCommercialPublication = withContext(Dispatchers.IO) {
        val context = checkNotNull(RecordingPlatform.context())
        val owner = currentCoroutineContext()[Job]
        val monitor = launch {
            while (isActive) {
                if (!current() || !RecordingCommercialProcess.ready(context)) { owner?.cancel(); break }
                delay(250)
            }
        }
        try {
        val input = RecordingCommercialFiles.input(recording, current)
        val edl = RecordingCommercialProcess.scan(context, input, (recording.durationSec * 1000).toLong(), current, progress)
        RecordingCommercialFiles.publication(recording, input, edl, current)
        } finally { withContext(NonCancellable) { monitor.cancelAndJoin() } }
    }
    actual suspend fun commit(recording: LiveTvRecording, publication: RecordingCommercialPublication, current: () -> Boolean): Boolean =
        RecordingCommercialFiles.commit(recording, publication, current)
}
