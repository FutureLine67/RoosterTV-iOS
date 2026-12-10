package com.nuvio.app.features.livetv.record.documents

import java.security.MessageDigest

internal object RecordingDocumentBytes {
    const val MAX_TEXT = 1024 * 1024
    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { byte -> (byte.toInt() and 255).toString(16).padStart(2, '0') }

    fun read(gateway: AndroidRecordingDocuments, parent: String, id: String, lease: RecordingDocumentIoLease,
        maximum: Int = MAX_TEXT): ByteArray {
        require(maximum in 1..MAX_TEXT)
        return gateway.open(parent, id, false, lease, maximumBytes = maximum.toLong()).use { descriptor ->
            val size = descriptor.identity().bytes
            if (size > maximum) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
            val bytes = ByteArray(size.toInt())
            var read = 0
            while (read < bytes.size) {
                val count = descriptor.read(read.toLong(), bytes, read, minOf(64 * 1024, bytes.size - read))
                if (count <= 0) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                read += count
            }
            if (descriptor.identity().bytes != size) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            bytes
        }
    }

    /** Only newly created, privately owned version documents are passed here. */
    fun writeNew(gateway: AndroidRecordingDocuments, parent: String, id: String, bytes: ByteArray,
        lease: RecordingDocumentIoLease): RecordingDocumentFileIdentity {
        if (bytes.size > MAX_TEXT) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
        val identity = gateway.open(parent, id, true, lease, maximumBytes = MAX_TEXT.toLong()).use { descriptor ->
            if (descriptor.identity().bytes != 0L) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            var offset = 0
            while (offset < bytes.size) {
                val count = minOf(64 * 1024, bytes.size - offset)
                descriptor.write(offset.toLong(), bytes, offset, count)
                offset += count
            }
            descriptor.sync()
            descriptor.identity().also { if (it.bytes != bytes.size.toLong()) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED) }
        }
        if (!read(gateway, parent, id, lease).contentEquals(bytes)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        return identity
    }

    fun digest(descriptor: RecordingDocumentDescriptor, expectedBytes: Long, lease: RecordingDocumentIoLease): String {
        if (descriptor.identity().bytes != expectedBytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var offset = 0L
        while (offset < expectedBytes) {
            lease.check()
            val count = descriptor.read(offset, buffer, 0, minOf(buffer.size.toLong(), expectedBytes - offset).toInt())
            if (count <= 0) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
            digest.update(buffer, 0, count); offset += count
        }
        if (descriptor.identity().bytes != expectedBytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return hex(digest.digest())
    }
}
