package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingOptimizationState
import java.io.Closeable
import java.io.File

/** Caller already holds an awaited C1/media reservation and the shared storage mutex. */
internal interface RecordingDocumentOptimizationAccess : Closeable {
    val recording: LiveTvRecording
    val sourceBytes: Long
    /** Only ts/mp4 for the existing native optimizer; never a provider URI/path. */
    val inputExtension: String
    /** IO-only: actual captured destination volume, null means unavailable and must skip. */
    fun destinationFreeBytes(): Long?
    fun isCurrent(): Boolean
    /** Exact owned parts -> bounded private native input, with identity/hash/current checks. */
    suspend fun stageInput(destination: File, progress: (Long, Long) -> Unit)
    /** Core owns readback, versioned publication/CAS, post-publication proofs and source reclamation. */
    suspend fun publishOutput(output: File, progress: (Long, Long) -> Unit): RecordingOptimizationState
    /** Close descriptors/cancel promptly; no provider opens, no source deletion or join on Main. */
    override fun close()
}
