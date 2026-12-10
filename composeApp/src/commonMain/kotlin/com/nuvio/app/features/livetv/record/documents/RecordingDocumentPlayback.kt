package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording

internal interface RecordingDocumentPlaybackHandle : RecordingDocumentReadSession {
    val url: String
    /** Transfer from the short prepare command to the route/player owner before navigation. */
    fun adoptPlayer(): Boolean
    /** Explicit external launch only. A false acknowledgment closes the session. */
    suspend fun startExternal(): Boolean
    /** Stops only this exact service/session object. */
    fun stopExternal()
}

internal expect object RecordingDocumentPlayback {
    /** Application owner survives UI recreation; unsupported platforms keep their launcher path. */
    fun externalOwner(): RecordingExternalPlaybackCommand?
    /** Null only for native/network paths; malformed/unknown document identities fail closed. */
    suspend fun prepare(recording: LiveTvRecording, current: () -> Boolean): RecordingDocumentPlaybackHandle?
    /** An exact active-owned URL only. Never a generic loopback test. Pure memory. */
    fun owns(url: String): Boolean
    /** The explicit external-player action uses the exact already-prepared URL. */
    fun handle(url: String): RecordingDocumentPlaybackHandle?
    /** Includes canceled sessions whose real descriptor workers have not retired yet. */
    fun protects(location: String): Boolean
    /** Player disposal; an explicitly acknowledged external session retains its own service owner. */
    fun releasePlayer(url: String)
}
