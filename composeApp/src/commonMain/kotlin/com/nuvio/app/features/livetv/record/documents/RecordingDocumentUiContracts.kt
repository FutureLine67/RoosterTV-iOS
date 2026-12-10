package com.nuvio.app.features.livetv.record.documents

/** A description, never an OS grant or destructive ownership proof. */
internal data class RecordingDocumentChoice(val id: String, val label: String, val ready: Boolean,
    val freeBytes: Long?, val reason: RecordingDocumentDenial?, val generation: Long)

internal sealed interface RecordingDocumentRegistrationResult {
    data class Ready(val choice: RecordingDocumentChoice) : RecordingDocumentRegistrationResult
    data class Rejected(val reason: RecordingDocumentDenial) : RecordingDocumentRegistrationResult
}

/** Foreground explicit picker operation. Its Android implementation captures its own request owner. */
internal interface RecordingDocumentPicker {
    val busy: Boolean
    fun launch(reconnectId: String? = null)
}

/** A service owns only this exact already-prepared read session; no URI/grant/provider API is exposed. */
internal interface RecordingDocumentReadSession {
    val sessionId: String
    val title: String
    /** Pure in-memory owner/generation/lifetime check; never opens a provider. */
    fun isCurrent(): Boolean
    /** Idempotent: closes sockets/descriptors and releases this session's work reservation. */
    fun close()
}
