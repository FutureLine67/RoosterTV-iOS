package com.nuvio.app.features.livetv.record.documents

import java.io.Closeable

/** One immutable completed logical media snapshot, prepared/proved by the core before serving. */
internal interface RecordingDocumentReadAccess : Closeable {
    val sessionId: String
    val title: String
    val length: Long
    val mime: String
    /** Pure memory owner/generation/lifetime guard; no resolver/descriptor opens. */
    fun isCurrent(): Boolean
    /** Blocking positioned read on the caller's bounded IO worker; at most 64 KiB per call. */
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int
    /** Prompt cancellation/FD closure only; keep work/VideoPlaying reservations held. */
    fun cancelReads()
    /** Called AFTER server IO children retire; release owned reservations, no provider opens/join. */
    override fun close()
}
