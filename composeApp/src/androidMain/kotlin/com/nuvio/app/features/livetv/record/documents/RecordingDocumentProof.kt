package com.nuvio.app.features.livetv.record.documents

import android.content.ContentResolver
import kotlinx.serialization.json.*

internal class RecordingDocumentProof(private val resolver: ContentResolver,
    private val localProvider: (String) -> Boolean = { it == "com.android.externalstorage.documents" },
    private val temporaryGrant: ((android.net.Uri, Boolean) -> Boolean)? = null) {
    fun gateway(root: RecordingDocumentRoot): AndroidRecordingDocuments {
        if (!root.valid()) throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        return AndroidRecordingDocuments(resolver, root.treeUri, localProvider, temporaryGrant).also {
            if (it.authority != root.authority || it.treeId != root.treeDocumentId)
                throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        }
    }
    fun namespaceMarker(rootId: String, nonce: String): ByteArray = buildJsonObject {
        put("format", "NUVIO-PHONE-RECORDING-ROOT"); put("version", 1); put("root", rootId); put("owner", nonce)
    }.toString().encodeToByteArray()
    fun recordingMarker(root: RecordingDocumentRoot, entry: RecordingDocumentEntry): ByteArray = buildJsonObject {
        put("format", "NUVIO-PHONE-RECORDING"); put("version", 1); put("root", root.id); put("owner", root.ownerNonce)
        put("token", entry.token); put("id", entry.recordingId); put("startedAtMs", entry.startedAtMs)
    }.toString().encodeToByteArray()

    fun namespace(root: RecordingDocumentRoot, lease: RecordingDocumentIoLease): AndroidRecordingDocuments {
        val gateway = gateway(root)
        gateway.requireGrant(lease)
        val folder = gateway.child(root.treeDocumentId, root.namespaceDocumentId, 1024, lease)
        if (!folder.directory) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val marker = RecordingDocumentBytes.read(gateway, root.namespaceDocumentId, root.namespaceMarkerId, lease, 4096)
        if (!marker.contentEquals(namespaceMarker(root.id, root.ownerNonce)))
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return gateway
    }

    fun owned(root: RecordingDocumentRoot, entry: RecordingDocumentEntry,
        lease: RecordingDocumentIoLease): AndroidRecordingDocuments {
        if (!entry.valid() || entry.rootId != root.id || entry.rootGeneration != root.generation)
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val gateway = namespace(root, lease)
        val folder = gateway.child(root.namespaceDocumentId, entry.directoryId, 1024, lease)
        if (!folder.directory) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val marker = RecordingDocumentBytes.read(gateway, entry.directoryId, entry.markerId, lease, 4096)
        if (!marker.contentEquals(recordingMarker(root, entry))) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return gateway
    }

    fun metadata(root: RecordingDocumentRoot, entry: RecordingDocumentEntry, lease: RecordingDocumentIoLease): String {
        val gateway = owned(root, entry, lease)
        val bytes = RecordingDocumentBytes.read(gateway, entry.directoryId, entry.metadataId, lease)
        if (RecordingDocumentBytes.sha256(bytes) != entry.metadataSha256) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        requireMetadata(entry, text)
        return text
    }
    fun requireMetadata(entry: RecordingDocumentEntry, text: String): JsonObject {
        val value = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        if ((value["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull != entry.recordingId ||
            (value["startedAtMs"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull != entry.startedAtMs)
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return value
    }

    /** Known retired metadata may already be gone after an acknowledged cleanup. Nothing else may appear/disappear. */
    fun inventory(root: RecordingDocumentRoot, entry: RecordingDocumentEntry,
        lease: RecordingDocumentIoLease): List<RecordingDocumentNode> {
        val gateway = owned(root, entry, lease)
        val nodes = gateway.children(entry.directoryId, 8192, lease)
        val all = entry.documentIds.toSet() - entry.directoryId
        val required = all - entry.retired.map { it.documentId }.toSet() -
            entry.retiredMedia.flatMap { it.parts }.map { it.documentId }.toSet()
        val actual = nodes.map { it.id }.toSet()
        if (!actual.containsAll(required) || !all.containsAll(actual) || nodes.any { it.directory })
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return nodes
    }

    fun verifyMedia(root: RecordingDocumentRoot, entry: RecordingDocumentEntry, lease: RecordingDocumentIoLease) {
        inventory(root, entry, lease)
        metadata(root, entry, lease)
        val gateway = gateway(root)
        for (media in entry.media) {
            if (!media.complete) throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)
            for (part in media.parts) gateway.open(entry.directoryId, part.documentId, false, lease,
                RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use { descriptor ->
                if (RecordingDocumentBytes.digest(descriptor, part.bytes, lease) != part.sha256)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
        }
        for (text in entry.texts) {
            val bytes = RecordingDocumentBytes.read(gateway, entry.directoryId, text.documentId, lease)
            if (RecordingDocumentBytes.sha256(bytes) != text.sha256) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        }
        inventory(root, entry, lease)
        lease.check()
    }

    fun freeBytes(root: RecordingDocumentRoot, lease: RecordingDocumentIoLease): Long? {
        val gateway = namespace(root, lease)
        return gateway.open(root.namespaceDocumentId, root.namespaceMarkerId, false, lease, maximumBytes = 4096).use { descriptor ->
            if (descriptor.identity().device != root.volumeDevice) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            descriptor.freeBytes()
        }
    }
}
