package com.nuvio.app.features.livetv.record.documents

import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Journal references before bytes, seal each physical part, then verify independent readback.
 * A crash/cancel leaves a protected incomplete candidate and every original byte untouched. */
internal class RecordingDocumentStagedMedia(private val backend: AndroidRecordingDocumentBackend,
    private val root: RecordingDocumentRoot, initial: RecordingDocumentEntry,
    private val lease: RecordingDocumentIoLease, private val current: () -> Boolean) {
    var entry: RecordingDocumentEntry = initial
        private set
    private fun update(next: RecordingDocumentEntry) {
        lease.check()
        if (!backend.registry.replace(entry, next) { current() && runCatching { lease.check(); true }.getOrDefault(false) })
            throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        entry = next
    }
    fun write(name: String, bytes: Long, input: InputStream, progress: (Long, Long) -> Unit): RecordingDocumentMedia {
        require(RecordingDocumentIds.child(name) && bytes > 0 &&
            bytes <= RecordingDocumentMedia.PART_BYTES * RecordingDocumentMedia.MAX_PARTS)
        if (entry.media.any { it.name == name } || entry.media.size >= 16)
            throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        update(entry.copy(phase = RecordingDocumentPhase.COPYING,
            media = entry.media + RecordingDocumentMedia(name, emptyList(), false)))
        var done = 0L
        val buffer = ByteArray(64 * 1024)
        while (done < bytes) {
            lease.check()
            if ((backend.proof.freeBytes(root, lease) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)) <
                AndroidRecordingDocumentBackend.RESERVE + minOf(RecordingDocumentMedia.PART_BYTES, bytes - done))
                throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
            val gateway = backend.proof.owned(root, entry, lease)
            val node = gateway.create(entry.directoryId, "media-${UUID.randomUUID()}.part", false, lease)
            val targetBytes = minOf(RecordingDocumentMedia.PART_BYTES, bytes - done)
            gateway.open(entry.directoryId, node.id, true, lease).use { descriptor ->
                val identity = descriptor.identity()
                if (identity.device != root.volumeDevice || identity.bytes != 0L)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                var part = RecordingDocumentPart(node.id, 0, "", identity.device, identity.inode)
                val draft = entry.media.single { it.name == name }
                update(entry.copy(media = entry.media.map { if (it.name == name) it.copy(parts = it.parts + part) else it }))
                val digest = MessageDigest.getInstance("SHA-256")
                var at = 0L
                while (at < targetBytes) {
                    lease.check()
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), targetBytes - at).toInt())
                    if (n <= 0) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    descriptor.write(at, buffer, 0, n)
                    digest.update(buffer, 0, n); at += n; done += n
                    progress(done, bytes)
                }
                descriptor.sync()
                if (descriptor.identity().bytes != targetBytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                part = part.copy(bytes = targetBytes, sha256 = RecordingDocumentBytes.hex(digest.digest()))
                // A separate descriptor verifies the provider's persisted bytes, not the write buffer.
                gateway.open(entry.directoryId, part.documentId, false, lease,
                    RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use {
                    if (RecordingDocumentBytes.digest(it, part.bytes, lease) != part.sha256)
                        throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                }
                update(entry.copy(media = entry.media.map { if (it.name == name)
                    it.copy(parts = draft.parts + part) else it }))
            }
        }
        if (input.read() != -1) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val result = entry.media.single { it.name == name }.copy(complete = true)
        update(entry.copy(media = entry.media.map { if (it.name == name) result else it }))
        return result
    }
}
