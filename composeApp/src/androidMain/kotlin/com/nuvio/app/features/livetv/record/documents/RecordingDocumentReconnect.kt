package com.nuvio.app.features.livetv.record.documents

/** Explicit picker regrant only. Linux device/inode numbers can change across remounts.
 * Verified content is rebound; incomplete/unverifiable recordings stay quarantined and can
 * never acquire automatic retention/Move/HEVC authority merely through reconnecting a root. */
internal object RecordingDocumentReconnect {
    fun entries(proof: RecordingDocumentProof, old: RecordingDocumentRoot, next: RecordingDocumentRoot,
        entries: List<RecordingDocumentEntry>, lease: RecordingDocumentIoLease): List<RecordingDocumentEntry> = entries.map { entry ->
        if (entry.rootId != old.id) return@map entry
        lease.check()
        try {
            val gateway = proof.owned(old, entry, lease)
            proof.metadata(old, entry, lease)
            val inventory = proof.inventory(old, entry, lease).associateBy { it.id }
            fun media(media: RecordingDocumentMedia, optional: Boolean): RecordingDocumentMedia = media.copy(parts = media.parts.map { part ->
                if (optional && part.documentId !in inventory) return@map part
                gateway.open(entry.directoryId, part.documentId, false, lease).use { descriptor ->
                    val identity = descriptor.identity()
                    if (identity.device != next.volumeDevice) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    if (media.complete && (identity.bytes != part.bytes || RecordingDocumentBytes.digest(descriptor, part.bytes, lease) != part.sha256))
                        throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    // Unsealed media remains RECOVERY_REQUIRED; a new identity is not completion.
                    if (!media.complete && identity.bytes < part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    part.copy(device = identity.device, inode = identity.inode,
                        bytes = identity.bytes, sha256 = if (media.complete) part.sha256 else "")
                }
            })
            for (text in entry.texts + entry.retired.filter { it.documentId in inventory }) {
                if (RecordingDocumentBytes.sha256(RecordingDocumentBytes.read(gateway, entry.directoryId, text.documentId, lease)) != text.sha256)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
            val pending = entry.pending.map { item ->
                gateway.open(entry.directoryId, item.documentId, false, lease, maximumBytes = RecordingDocumentBytes.MAX_TEXT.toLong()).use {
                    val identity = it.identity()
                    item.copy(device = identity.device, inode = identity.inode)
                }
            }
            entry.copy(rootGeneration = next.generation, media = entry.media.map { media(it, false) },
                retiredMedia = entry.retiredMedia.map { media(it, true) }, pending = pending,
                phase = if (entry.phase == RecordingDocumentPhase.COMPLETE && entry.pending.isEmpty() && entry.media.all { it.complete })
                    RecordingDocumentPhase.COMPLETE else RecordingDocumentPhase.RECOVERY_REQUIRED)
        } catch (error: Exception) {
            lease.check() // cancellation/stale owner is never downgraded into a successful regrant
            entry.copy(rootGeneration = next.generation, phase = RecordingDocumentPhase.RECOVERY_REQUIRED)
        }
    }
}
