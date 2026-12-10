package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.RecordingCommercialDetection
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** Reserve synchronously, join canceled native work before taking the shared storage mutex. */
internal interface RecordingDocumentWorkBoundary {
    fun reserve(): Reservation
    interface Reservation : Closeable { suspend fun awaitReady() }
}

internal object RecordingDocumentCommercialBoundary : RecordingDocumentWorkBoundary {
    override fun reserve(): RecordingDocumentWorkBoundary.Reservation {
        RecordingCommercialDetection.beginMediaOpen()
        return object : RecordingDocumentWorkBoundary.Reservation {
            private val closed = AtomicBoolean(false)
            override suspend fun awaitReady() { RecordingCommercialDetection.awaitClosure() }
            override fun close() { if (closed.compareAndSet(false, true)) RecordingCommercialDetection.endMediaOpen() }
        }
    }
}

internal class RecordingDocumentWorkLease(val io: RecordingDocumentIoLease,
    private val reservation: RecordingDocumentWorkBoundary.Reservation) : Closeable {
    private val closed = AtomicBoolean(false)
    suspend fun awaitReady() { reservation.awaitReady(); io.check() }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { io.close() } finally { reservation.close() }
    }
}
