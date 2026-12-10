package com.nuvio.app.features.livetv.record

internal data class RecordingCommercialOptions(val showSkip: Boolean = false, val autoSkip: Boolean = false,
    val detectNew: Boolean = false)

/** Raw metadata is patched from its fresh contents; unknown fields never pass through a stale model. */
internal data class RecordingCommercialPublication(val before: String, val after: String,
    val info: RecordingCommercialInfo, val mediaProof: String, val mediaSha256: String)

internal expect object RecordingCommercialPlatform {
    fun available(): Boolean
    /** Real owned single-file backend supported by the initial native/sidecar adapter. */
    fun supports(recording: LiveTvRecording): Boolean
    fun environmentReady(): Boolean
    suspend fun markers(recording: LiveTvRecording, current: () -> Boolean): List<CommercialBreak>
    suspend fun scan(recording: LiveTvRecording, current: () -> Boolean, progress: (Int) -> Unit): RecordingCommercialPublication
    /** Called under the storage mutex on IO; never hold the recorder monitor across media IO. */
    suspend fun commit(recording: LiveTvRecording, publication: RecordingCommercialPublication, current: () -> Boolean): Boolean
}
