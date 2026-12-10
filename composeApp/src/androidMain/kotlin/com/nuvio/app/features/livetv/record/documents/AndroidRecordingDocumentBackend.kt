package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID

/** Recording-only provider work. The caller never turns a raw URI into a native path. */
internal class AndroidRecordingDocumentBackend(
    internal val context: Context,
    internal val registry: RecordingDocumentRegistry,
    private val boundary: RecordingDocumentWorkBoundary,
    internal val localProvider: (String) -> Boolean = { it == "com.android.externalstorage.documents" },
) {
    internal val proof = RecordingDocumentProof(context.contentResolver, localProvider)
    internal val io = Dispatchers.IO.limitedParallelism(2)

    internal fun begin(root: RecordingDocumentRoot?, current: () -> Boolean): RecordingDocumentWorkLease {
        val reservation = boundary.reserve()
        return RecordingDocumentWorkLease(RecordingDocumentIoLease {
            current() && (root == null || registry.root(root.id) == root)
        }, reservation)
    }
    @OptIn(InternalCoroutinesApi::class)
    internal suspend fun <T> work(root: RecordingDocumentRoot?, current: () -> Boolean,
        block: (RecordingDocumentIoLease) -> T): T {
        val lease = begin(root, current)
        val cancelled = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            if (it != null) lease.io.close()
        }
        try {
            lease.awaitReady() // before any caller acquires the non-reentrant shared storage mutex
            return withContext(io) { block(lease.io) }
        } finally { cancelled?.dispose(); lease.close() }
    }
    internal fun root(id: String): RecordingDocumentRoot = registry.root(id)
        ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
    internal fun entry(location: String): RecordingDocumentEntry = registry.entry(location)
        ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)

    suspend fun register(tree: Uri, reconnectId: String?, current: () -> Boolean): RecordingDocumentChoice = withContext(io) {
        val state = registry.state() ?: throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        if (reconnectId != null && !RecordingDocumentIds.root(reconnectId)) throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        val temporary: (Uri, Boolean) -> Boolean = { uri, writable -> current() && RecordingTreeGrants.temporary(context, uri, writable) }
        val gateway = AndroidRecordingDocuments(context.contentResolver, tree.toString(), localProvider, temporary)
        val registrationProof = RecordingDocumentProof(context.contentResolver, localProvider, temporary)
        val canonical = DocumentsContract.buildTreeDocumentUri(gateway.authority, gateway.treeId).toString()
        val reconnect = reconnectId?.let(registry::root)
        if (reconnect != null && (reconnect.authority != gateway.authority || reconnect.treeDocumentId != gateway.treeId))
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val existing = reconnect ?: state.roots.firstOrNull { it.authority == gateway.authority && it.treeDocumentId == gateway.treeId }
        if (existing != null) {
            return@withContext work(existing, current) { lease ->
                val checked = registrationProof.namespace(existing, lease)
                checked.requireGrant(lease, writable = true)
                if (checked.stat(existing.namespaceDocumentId, lease).flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0)
                    throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
                val volume = checked.open(existing.namespaceDocumentId, existing.namespaceMarkerId, true, lease, maximumBytes = 4096).use {
                    it.sync(); it.identity().device to it.freeBytes()
                }
                val free = volume.second ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)
                if (free < RESERVE) throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
                val rebind = reconnectId != null || volume.first != existing.volumeDevice
                if (rebind && (com.nuvio.app.features.livetv.data.VideoPlaying.open.value > 0 ||
                    com.nuvio.app.features.livetv.record.LiveTvRecorder.writerCount.value > 0 ||
                    com.nuvio.app.features.livetv.record.RecordingMoves.busy ||
                    com.nuvio.app.features.livetv.record.RecordingOptimization.busy ||
                    com.nuvio.app.features.livetv.record.NetworkUploads.busy))
                    throw RecordingDocumentException(RecordingDocumentDenial.BUSY)
                if (existing.generation == Long.MAX_VALUE) throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
                val refreshed = if (rebind) existing.copy(generation = existing.generation + 1, volumeDevice = volume.first) else existing
                val source = registry.state() ?: throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
                val rebound = if (rebind) RecordingDocumentReconnect.entries(registrationProof, existing, refreshed,
                    source.entries, lease) else source.entries
                RecordingTreeGrants.begin(context, tree).use { owner ->
                    owner.acquire { current() }
                    proof.namespace(refreshed, lease) // now require the exact persistent grant
                    if (rebind && !registry.mutateLatest(current, { it.roots.any { item -> item == existing } &&
                            it.entries.filter { item -> item.rootId == existing.id } == source.entries.filter { item -> item.rootId == existing.id } }) {
                            it.copy(roots = it.roots.map { item -> if (item == existing) refreshed else item },
                                entries = it.entries.filterNot { item -> item.rootId == existing.id } + rebound.filter { item -> item.rootId == existing.id })
                        }) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                }
                RecordingDocumentChoice(refreshed.id, refreshed.label, true, free, null, refreshed.generation)
            }
        }
        if (state.roots.size >= 8) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
        work(null, { current() && registry.state()?.roots == state.roots }) { lease ->
            gateway.requireGrant(lease, writable = true)
            val picked = gateway.stat(gateway.treeId, lease)
            if (!picked.directory) throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
            val nonce = UUID.randomUUID().toString()
            val rootId = "document-tree:${UUID.randomUUID()}"
            val namespace = gateway.create(gateway.treeId, "Nuvio-Recordings-$nonce", true, lease)
            val marker = gateway.create(namespace.id, "owner.v1.json", false, lease)
            val markerBytes = proof.namespaceMarker(rootId, nonce)
            val identity = RecordingDocumentBytes.writeNew(gateway, namespace.id, marker.id, markerBytes, lease)
            // A small owned probe proves positioned append, truncate, sync, separate reopen/read,
            // regular-file identity and actual selected-volume capacity; flags alone are insufficient.
            val probe = gateway.create(namespace.id, "probe-${UUID.randomUUID()}.bin", false, lease)
            val probeBytes = UUID.randomUUID().toString().encodeToByteArray()
            val free = gateway.open(namespace.id, probe.id, true, lease, maximumBytes = 4096).use { descriptor ->
                if (descriptor.identity().device != identity.device) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                descriptor.write(0, probeBytes, 0, 7)
                descriptor.write(7, probeBytes, 7, probeBytes.size - 7)
                descriptor.truncate(probeBytes.size.toLong()); descriptor.sync()
                descriptor.freeBytes() ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)
            }
            if (!RecordingDocumentBytes.read(gateway, namespace.id, probe.id, lease, 4096).contentEquals(probeBytes))
                throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
            if (free < RESERVE) throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
            if (!gateway.delete(namespace.id, probe.id, lease)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
            val registered = RecordingDocumentRoot(rootId, canonical, gateway.authority, gateway.treeId,
                namespace.id, marker.id, nonce, 1, picked.name.take(256).ifBlank { "Custom recording folder" }, identity.device)
            // Probe/readback is complete before any persistent permission is acquired. The
            // group owner spans acquisition through acknowledged private publication/rollback.
            RecordingTreeGrants.begin(context, tree).use { owner ->
                owner.acquire { current() && registry.state()?.roots == state.roots }
                proof.namespace(registered, lease)
                if (!registry.mutateLatest(current, { it.roots == state.roots }) { it.copy(roots = it.roots + registered) })
                    throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
            }
            RecordingDocumentChoice(rootId, registered.label, true, free, null, registered.generation)
        }
    }

    suspend fun choices(current: () -> Boolean): List<RecordingDocumentChoice> {
        val state = withContext(io) { registry.state() } ?: return emptyList()
        val result = ArrayList<RecordingDocumentChoice>()
        for (root in state.roots) {
            currentCoroutineContext().ensureActive()
            if (!current()) break
            val choice = try {
                work(root, current) { lease ->
                    val gateway = proof.namespace(root, lease)
                    gateway.requireGrant(lease, writable = true)
                    if (gateway.stat(root.namespaceDocumentId, lease).flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0)
                        throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
                    val free = proof.freeBytes(root, lease) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)
                    RecordingDocumentChoice(root.id, root.label, free >= RESERVE, free,
                        if (free >= RESERVE) null else RecordingDocumentDenial.NO_SPACE, root.generation)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                RecordingDocumentChoice(root.id, root.label, false, null,
                    (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.RECONNECT, root.generation)
            }
            result += choice
        }
        return result
    }

    /** Must be called in an already-owned work lease before the network reader opens. */
    internal fun allocate(root: RecordingDocumentRoot, recordingId: String, startedAtMs: Long,
        lease: RecordingDocumentIoLease, current: () -> Boolean): RecordingDocumentEntry {
        require(RecordingDocumentIds.recording(recordingId) && startedAtMs > 0)
        val before = registry.state() ?: throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        if (before.entries.size >= 512 || before.roots.none { it == root }) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
        val gateway = proof.namespace(root, lease)
        if ((proof.freeBytes(root, lease) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)) < RESERVE)
            throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
        val token = UUID.randomUUID().toString()
        val directory = gateway.create(root.namespaceDocumentId, "recording-$token", true, lease)
        val marker = gateway.create(directory.id, "owner.v1.json", false, lease)
        val metadata = gateway.create(directory.id, "info-${UUID.randomUUID()}.json", false, lease)
        val initial = buildJsonObject { put("id", recordingId); put("startedAtMs", startedAtMs); put("status", "RECORDING") }.toString()
        val entry = RecordingDocumentEntry(root.id, root.generation, token, recordingId, startedAtMs,
            directory.id, marker.id, metadata.id, 1, emptyList(), RecordingDocumentPhase.CAPTURING,
            RecordingDocumentBytes.sha256(initial.encodeToByteArray()))
        RecordingDocumentBytes.writeNew(gateway, directory.id, marker.id, proof.recordingMarker(root, entry), lease)
        RecordingDocumentBytes.writeNew(gateway, directory.id, metadata.id, initial.encodeToByteArray(), lease)
        proof.metadata(root, entry, lease)
        proof.inventory(root, entry, lease)
        if (!registry.mutateLatest(current, { it.roots.any { item -> item == root } && it.entries.size < 512 &&
                it.entries.none { item -> item.location == entry.location } }) { it.copy(entries = it.entries + entry) })
            throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        return entry
    }

    internal fun readText(entry: RecordingDocumentEntry, name: String, lease: RecordingDocumentIoLease): String? {
        require(RecordingDocumentIds.child(name))
        val root = root(entry.rootId)
        if (name == "info.json") return proof.metadata(root, entry, lease)
        val text = entry.texts.firstOrNull { it.name == name } ?: return null
        val gateway = proof.owned(root, entry, lease)
        val bytes = RecordingDocumentBytes.read(gateway, entry.directoryId, text.documentId, lease)
        if (RecordingDocumentBytes.sha256(bytes) != text.sha256) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    /** Versioned new document + readback, then acknowledged private pointer; old bytes stay valid. */
    internal fun writeText(expected: RecordingDocumentEntry, name: String, text: String,
        expectedText: String?, lease: RecordingDocumentIoLease, current: () -> Boolean): RecordingDocumentEntry =
        writeTextVersioned(expected, name, text, expectedText, lease, exactCopy = false, current)

    /** Only a fresh Move candidate can receive exact source metadata bytes. Ordinary edits
     * always merge their known fields into the fresh opaque metadata. */
    internal fun writeCopiedInfo(expected: RecordingDocumentEntry, text: String,
        lease: RecordingDocumentIoLease, current: () -> Boolean): RecordingDocumentEntry =
        writeTextVersioned(expected, "info.json", text, null, lease, exactCopy = true, current)

    private fun writeTextVersioned(expected: RecordingDocumentEntry, name: String, text: String,
        expectedText: String?, lease: RecordingDocumentIoLease, exactCopy: Boolean,
        current: () -> Boolean): RecordingDocumentEntry {
        require(RecordingDocumentIds.child(name))
        if (registry.entry(expected.location) != expected) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val root = root(expected.rootId)
        val gateway = proof.owned(root, expected, lease)
        val before = readText(expected, name, lease)
        if (expectedText != null && before != expectedText) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val candidate = if (name == "info.json") {
            val old = proof.requireMetadata(expected, before ?: throw RecordingDocumentException(RecordingDocumentDenial.CHANGED))
            val fresh = proof.requireMetadata(expected, text)
            if (exactCopy) {
                val file = (fresh["fileName"] as? JsonPrimitive)?.contentOrNull ?: "recording.ts"
                if (expected.phase != RecordingDocumentPhase.COPYING || expected.metadataGeneration != 1L ||
                    old.keys != setOf("id", "startedAtMs", "status") || old["status"] != JsonPrimitive("RECORDING") ||
                    fresh["status"] != JsonPrimitive("DONE") || expected.media.none { it.name == file && it.complete && it.bytes > 0 })
                    throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)
                text // exact opaque original JSON, including its order/whitespace
            } else JsonObject(old + fresh).toString() // preserve unknown/future metadata, including marker bindings
        } else text
        val bytes = candidate.encodeToByteArray()
        if (bytes.size > RecordingDocumentBytes.MAX_TEXT) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
        val created = gateway.create(expected.directoryId, "state-${UUID.randomUUID()}.json", false, lease)
        val identity = gateway.open(expected.directoryId, created.id, true, lease,
            maximumBytes = RecordingDocumentBytes.MAX_TEXT.toLong()).use { it.identity() }
        val draft = RecordingDocumentPending(name, created.id, identity.device, identity.inode, bytes.size,
            RecordingDocumentBytes.sha256(bytes))
        val staged = expected.copy(pending = expected.pending + draft)
        if (!registry.replace(expected, staged, current)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        RecordingDocumentBytes.writeNew(gateway, expected.directoryId, created.id, bytes, lease)
        val oldText = if (name == "info.json") RecordingDocumentText(name, expected.metadataId, expected.metadataGeneration, expected.metadataSha256)
            else expected.texts.firstOrNull { it.name == name }
        val version = (oldText?.generation ?: 0) + 1
        val next = if (name == "info.json") staged.copy(metadataId = created.id, metadataGeneration = version,
            metadataSha256 = RecordingDocumentBytes.sha256(bytes), retired = expected.retired + listOfNotNull(oldText))
        else staged.copy(texts = expected.texts.filterNot { it.name == name } + RecordingDocumentText(name, created.id, version,
            RecordingDocumentBytes.sha256(bytes)), retired = expected.retired + listOfNotNull(oldText))
        val published = next.copy(pending = next.pending.filterNot { it == draft })
        if (!registry.replace(staged, published, current)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        // Only bounded retired metadata, never media/source reclamation. Failure leaves its exact
        // ID tracked, so discovery/Move cannot mistake it for an unowned or missing active file.
        return cleanRetired(published, lease, current)
    }

    internal fun cleanRetired(entry: RecordingDocumentEntry, lease: RecordingDocumentIoLease,
        current: () -> Boolean): RecordingDocumentEntry {
        var live = entry
        val root = root(entry.rootId)
        val gateway = proof.owned(root, entry, lease)
        for (retired in entry.retired) {
            if (!current() || registry.entry(live.location) != live) break
            try {
                val children = gateway.children(live.directoryId, 8192, lease)
                if (children.any { it.id == retired.documentId }) {
                    val bytes = RecordingDocumentBytes.read(gateway, live.directoryId, retired.documentId, lease)
                    if (RecordingDocumentBytes.sha256(bytes) != retired.sha256) continue
                    proof.owned(root, live, lease); lease.check()
                    if (!gateway.delete(live.directoryId, retired.documentId, lease)) continue
                }
                val updated = live.copy(retired = live.retired.filterNot { it == retired })
                if (registry.replace(live, updated, current)) live = updated else break
            } catch (_: Exception) { break }
        }
        return live
    }

    companion object { const val RESERVE = 500L * 1024 * 1024 }
}
