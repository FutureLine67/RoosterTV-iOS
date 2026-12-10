package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.record.LiveTvRecorder
import com.nuvio.app.features.livetv.record.RecordingMoves
import com.nuvio.app.features.livetv.record.RecordingOptimization
import com.nuvio.app.features.livetv.record.NetworkUploads
import com.nuvio.app.features.livetv.record.RecordingCommercialDetection
import com.nuvio.app.features.livetv.record.RecordingRetention
import com.nuvio.app.features.livetv.record.LiveTvRecording
import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers

/** Bridges the recorder's existing synchronous small-file surface. Callers already perform
 * recording metadata work on Default/IO; no suspend join or storage-lock reentry occurs here.
 * Opaque/malformed document paths NEVER fall through to java.io.File. */
internal object RecordingDocumentFiles {
    fun attempt(path: String) = path.startsWith("doc-")
    private fun backend() = RecordingDocumentsAndroid.backend(checkNotNull(RecordingPlatform.context()))
    fun entry(location: String): RecordingDocumentEntry? = backend().registry.cachedState()?.entries?.firstOrNull { it.location == location }
    fun owns(location: String, id: String): Boolean = RecordingDocumentIds.location(location) != null &&
        entry(location)?.recordingId == id
    private fun <T> io(location: String, current: () -> Boolean = { true }, block: (AndroidRecordingDocumentBackend,
        RecordingDocumentRoot, RecordingDocumentEntry, RecordingDocumentIoLease) -> T): T {
        val backend = backend()
        return runBlocking(Dispatchers.IO) {
            val entry = backend.entry(location)
            val root = backend.root(entry.rootId)
            val profile = LiveTvPreferences.activeProfileGeneration
            RecordingDocumentIoLease { current() && LiveTvPreferences.activeProfileGeneration == profile &&
                backend.registry.cachedState()?.roots?.any { it == root } == true }.use { lease ->
                lease.check(); block(backend, root, entry, lease)
            }
        }
    }
    fun directories(): List<String> {
        val backend = backend()
        return runBlocking(Dispatchers.IO) {
            val state = backend.registry.state() ?: return@runBlocking emptyList()
            state.entries.mapNotNull { entry ->
                runCatching { io(entry.location) { _, root, live, lease ->
                    backend.proof.metadata(root, live, lease)
                    backend.proof.inventory(root, live, lease)
                    live.location
                } }.getOrNull()
            }
        }
    }
    fun readText(path: String): String? {
        val (location, name) = RecordingDocumentIds.path(path) ?: return null
        return runCatching { io(location) { backend, _, entry, lease -> backend.readText(entry, name, lease) } }.getOrNull()
    }
    fun writeText(path: String, text: String, expected: String? = null) {
        val (location, name) = RecordingDocumentIds.path(path) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
        try {
            io(location) { backend, _, entry, lease ->
                backend.writeText(entry, name, text, expected, lease) { runCatching { lease.check(); true }.getOrDefault(false) }
            }
        } catch (error: Exception) { RecordingDocumentCapturePlatform.metadataFailed(location); throw error }
    }
    fun exists(path: String): Boolean {
        if (RecordingDocumentIds.location(path) != null) return entry(path) != null
        val (location, name) = RecordingDocumentIds.path(path) ?: return false
        val entry = entry(location) ?: return false
        return name == "info.json" || entry.texts.any { it.name == name } ||
            (RecordingDocumentCapturePlatform.size(location, name) ?: entry.media.firstOrNull { it.name == name }?.bytes ?: 0L) > 0
    }
    fun fileSize(path: String): Long {
        val (location, name) = RecordingDocumentIds.path(path) ?: return 0
        return RecordingDocumentCapturePlatform.size(location, name) ?: entry(location)?.media?.firstOrNull { it.name == name }?.bytes ?: 0
    }
    fun dirSize(location: String): Long = RecordingDocumentCapturePlatform.total(location) ?: entry(location)?.media?.sumOf { it.bytes } ?: 0
    fun free(location: String): Long = runCatching {
        io(location) { backend, root, _, lease -> backend.proof.freeBytes(root, lease) ?: 0 }
    }.getOrDefault(0)
    fun sameRoot(a: String, b: String): Boolean = RecordingDocumentIds.location(a)?.first?.let { root ->
        root == (RecordingDocumentIds.location(b)?.first ?: b.takeIf(RecordingDocumentIds::root))
    } == true

    /** Caller owns awaited C1 reservation and storage mutex. No new joins here. */
    fun delete(location: String, explicit: Boolean, current: () -> Boolean): Boolean = io(location, current) { backend, root, entry, lease ->
        deleteInOwnedLease(backend, root, entry, lease, explicit, current)
    }
    internal fun deleteInOwnedLease(backend: AndroidRecordingDocumentBackend, root: RecordingDocumentRoot,
        entry: RecordingDocumentEntry, lease: RecordingDocumentIoLease, explicit: Boolean,
        current: () -> Boolean, beforeDelete: () -> Boolean = { true }): Boolean = run {
        val location = entry.location
        if (RecordingDocumentPlayback.protects(location) || RecordingDocumentCapturePlatform.total(location) != null)
            throw RecordingDocumentException(RecordingDocumentDenial.BUSY)
        if (!explicit && (entry.phase != RecordingDocumentPhase.COMPLETE || entry.pending.isNotEmpty() || entry.media.any { !it.complete }))
            throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)
        val gateway = backend.proof.owned(root, entry, lease)
        val original = backend.proof.inventory(root, entry, lease)
        val raw = backend.proof.metadata(root, entry, lease)
        data class Proof(val id: String, val identity: RecordingDocumentFileIdentity, val sha: String)
        val media = (entry.media + entry.retiredMedia).flatMap { it.parts }.associateBy { it.documentId }
        val texts = (entry.texts + entry.retired).associateBy { it.documentId }
        val pending = entry.pending.associateBy { it.documentId }
        val hashes = original.map { node ->
            val part = media[node.id]
            gateway.open(entry.directoryId, node.id, false, lease,
                part?.let { RecordingDocumentFileIdentity(it.device, it.inode, it.bytes) } ?:
                    pending[node.id]?.let { RecordingDocumentFileIdentity(it.device, it.inode, it.bytes.toLong()) },
                maximumBytes = if (part == null) RecordingDocumentBytes.MAX_TEXT.toLong() else RecordingDocumentMedia.PART_BYTES).use { descriptor ->
                val identity = descriptor.identity()
                val hash = RecordingDocumentBytes.digest(descriptor, identity.bytes, lease)
                if (part != null && part.sha256.isNotEmpty() && (part.bytes != identity.bytes || part.sha256 != hash) ||
                    texts[node.id]?.sha256?.let { it != hash } == true || node.id == entry.metadataId && hash != entry.metadataSha256)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                Proof(node.id, identity, hash)
            }
        }
        lease.check()
        if (backend.registry.entry(location) != entry || backend.proof.inventory(root, entry, lease).map { it.id }.toSet() != original.map { it.id }.toSet())
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        if (!explicit) {
            val model = runCatching { LiveTvRecording.fromJson(Json.parseToJsonElement(raw).jsonObject, location) }.getOrNull()
            val playback = backend.readText(entry, RecordingRetention.PLAYBACK_FILE, lease)
            val busy = RecordingDocumentBusy(
                recording = LiveTvRecorder.recordings.value.any { it.dir == location && it.isRecording },
                writer = RecordingDocumentCapturePlatform.total(location) != null,
                playing = RecordingDocumentPlayback.protects(location), moving = RecordingMoves.busy,
                optimizing = RecordingOptimization.busy, uploading = NetworkUploads.busy,
                scanning = RecordingCommercialDetection.protects(entry.recordingId),
                protected = model == null || model.keepForever || RecordingRetention.protectsPlayback(model, playback))
            RecordingDocumentAdmission.destructive(entry, busy, current(), verified = true)?.let { throw RecordingDocumentException(it) }
        }
        val deleting = entry.copy(phase = RecordingDocumentPhase.DELETING)
        if (!backend.registry.replace(entry, deleting, current)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        val remaining = original.mapTo(mutableSetOf()) { it.id }
        // Marker and raw metadata remain until media deletion has completed.
        val order = hashes.sortedBy { when (it.id) { entry.markerId -> 2; entry.metadataId -> 1; else -> 0 } }
        for (expected in order) {
            lease.check()
            if (!current() || backend.registry.entry(location) != deleting || RecordingDocumentPlayback.protects(location))
                throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            // The recording marker is checked until its own final removal.
            backend.proof.owned(root, deleting, lease)
            val children = gateway.children(entry.directoryId, 8192, lease)
            if (children.map { it.id }.toSet() != remaining) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            gateway.open(entry.directoryId, expected.id, false, lease, expected.identity,
                maximumBytes = maxOf(RecordingDocumentBytes.MAX_TEXT.toLong(), expected.identity.bytes)).use {
                if (it.identity() != expected.identity || RecordingDocumentBytes.digest(it, expected.identity.bytes, lease) != expected.sha)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
            lease.check()
            if (!beforeDelete()) return@run false
            lease.check()
            if (!gateway.delete(entry.directoryId, expected.id, lease)) return@run false
            remaining -= expected.id
        }
        // No recursive SAF delete: the exact registered folder must now be empty.
        backend.proof.namespace(root, lease)
        if (gateway.children(entry.directoryId, 1, lease).isNotEmpty()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        if (!beforeDelete()) return@run false
        lease.check()
        if (!gateway.delete(root.namespaceDocumentId, entry.directoryId, lease)) return@run false
        backend.registry.mutateLatest(current, { it.entries.any { item -> item == deleting } }) {
            it.copy(entries = it.entries.filterNot { item -> item.location == location },
                selected = it.selected.filterNot { item -> item.location == location })
        }
    }
}
