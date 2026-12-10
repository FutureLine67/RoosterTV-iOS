package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.*
import kotlinx.coroutines.*
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal actual object RecordingDocumentCapturePlatform {
    private val captures = ConcurrentHashMap<String, RecordingDocumentCapture>()
    actual suspend fun prepare(recording: LiveTvRecording, destination: String, current: () -> Boolean): LiveTvRecording {
        require(recording.dir.startsWith("doc-pending:") && RecordingDocumentIds.root(destination))
        val context = RecordingPlatform.context() ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
        val backend = RecordingDocumentsAndroid.backend(context)
        val command = currentCoroutineContext()
        fun admitted() = command.isActive && current()
        // Refresh only on this explicit capture request. An unavailable registration falls back
        // BEFORE any recording bytes or provider connection are opened.
        val choice = RecordingDocumentsAndroid.choices(context, ::admitted).firstOrNull { it.id == destination && it.ready }
        if (choice == null) {
            if (!admitted()) throw CancellationException("Recording preparation changed")
            RecordingNotices.show("The recording folder is unavailable; saving to this device")
            val root = RecordingPlatform.recordingsRoot()
            check(root.isNotBlank()) { "Internal recording storage is unavailable" }
            return recording.copy(dir = "$root/${recording.id}")
        }
        val root = backend.root(destination)
        val location = AtomicReference(recording.dir)
        fun exists() = LiveTvRecorder.recordings.value.any { it.id == recording.id &&
            it.startedAtMs == recording.startedAtMs && it.isRecording && it.dir in setOf(recording.dir, location.get()) }
        val capture = RecordingDocumentCapture.create(backend, root, recording.id, recording.startedAtMs, ::admitted, ::exists)
        var accepted = false
        try {
            location.set(capture.location)
            if (!admitted() || !exists()) throw CancellationException("Recording preparation changed")
            check(captures.putIfAbsent(capture.location, capture) == null)
            accepted = true
            return recording.copy(dir = capture.location)
        } finally {
            if (!accepted) { capture.stopWrites(true); capture.finish() }
        }
    }
    internal fun output(path: String, append: Boolean): OutputStream {
        val (location, name) = RecordingDocumentIds.path(path)
            ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
        return (captures[location] ?: throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)).borrow(name, append)
    }
    internal fun size(location: String, name: String) = captures[location]?.size(name)
    internal fun total(location: String) = captures[location]?.totalBytes()
    internal fun metadataFailed(location: String) { captures[location]?.metadataFailed() }
    actual fun check(location: String) {
        if (!location.startsWith("doc-")) return
        val capture = captures[location] ?: throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)
        runBlocking(capture.backend.io) { capture.checkDestination() }
    }
    actual fun stopWrites(location: String, forced: Boolean) { captures[location]?.stopWrites(forced) }
    actual fun isFinalizing(location: String) = captures[location]?.isFinalizing() == true
    actual suspend fun finish(location: String): RecordingDocumentFinalization? {
        if (!location.startsWith("doc-")) return null
        val capture = captures[location] ?: return RecordingDocumentFinalization(false, 0,
            "The recording folder could not be prepared; no source connection was opened")
        return try {
            val result = capture.finish()
            RecordingDocumentFinalization(result.complete, result.bytes, if (result.complete) null else
                "The recording folder could not be finalized; written parts were preserved (${result.reason?.name ?: "storage changed"})")
        } finally { captures.remove(location, capture) }
    }
}
