package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import com.nuvio.app.features.livetv.data.parseObject
import com.nuvio.app.features.livetv.record.AndroidRecordingStorage
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.ManagedRecordingStorage
import com.nuvio.app.features.livetv.record.RecordingMoveResult
import com.nuvio.app.features.livetv.record.RecordingStatus
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest

internal data class RecordingDocumentMoveFile(val name: String, val bytes: Long, val media: Boolean)

internal interface RecordingDocumentMoveSource {
    val location: String
    val info: String
    val files: List<RecordingDocumentMoveFile>
    val hashes: Map<String, String>
    val totalBytes: Long get() = files.sumOf { it.bytes }
    fun open(name: String): InputStream
    fun verify(): Boolean
    fun delete(beforeDelete: () -> Boolean): Boolean
}

internal interface RecordingDocumentMoveDestination {
    val location: String
    fun copy(source: RecordingDocumentMoveSource, progress: (Long, Long) -> Unit)
    fun verify(source: RecordingDocumentMoveSource): Boolean
    /** Captured identities/inventory/metadata after a full proof; never rehashes whole media. */
    fun fastProof(): Boolean
    fun publish(): Boolean
    fun discard(cleanupLease: RecordingDocumentIoLease)
}

/** Caller already owns the recorder storage lock and awaited media reservation. */
internal object RecordingDocumentMoves {
    @OptIn(InternalCoroutinesApi::class)
    suspend fun move(context: Context, recording: LiveTvRecording, destinationId: String,
        current: () -> Boolean, progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult {
        currentCoroutineContext().ensureActive()
        val backend = RecordingDocumentsAndroid.backend(context)
        val roots = listOfNotNull(RecordingDocumentIds.location(recording.dir)?.first,
            destinationId.takeIf(RecordingDocumentIds::root)).distinct().map(backend::root)
        check(roots.isNotEmpty()) { "This move does not use a custom recording folder" }
        fun allowed() = current() && roots.all { root -> backend.registry.cachedState()?.roots?.any { it == root } == true }
        RecordingDocumentIoLease(::allowed).use { lease ->
            val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) lease.close()
            }
            try {
                return withContext(backend.io) {
                    lease.check()
                    val storage = ManagedRecordingStorage { AndroidRecordingStorage.choices(context) }
                    val source = if (RecordingDocumentIds.location(recording.dir) != null)
                        RecordingDocumentOwnedMoveSource(backend, backend.root(RecordingDocumentIds.location(recording.dir)!!.first),
                            backend.entry(recording.dir), recording, lease)
                    else RecordingDocumentNativeSource(storage, recording, lease)
                    val destination = if (RecordingDocumentIds.root(destinationId))
                        RecordingDocumentOwnedMoveDestination(backend, backend.root(destinationId), recording, lease, ::allowed)
                    else RecordingDocumentNativeDestination(storage, destinationId, recording, lease)
                    RecordingDocumentMoveAdapter(backend, source, destination,
                        recording, lease, ::allowed).move(progress, publish)
                }
            } finally { cancellation?.dispose() }
        }
    }
}

/** Only the source and freshly copied candidate are passed to the common transaction. */
internal class RecordingDocumentMoveAdapter(
    private val backend: AndroidRecordingDocumentBackend,
    private val original: RecordingDocumentMoveSource,
    private val candidate: RecordingDocumentMoveDestination,
    private val recording: LiveTvRecording,
    private val lease: RecordingDocumentIoLease,
    private val current: () -> Boolean,
) : RecordingDocumentMoveAccess {
    override val source get() = original.location
    override val destination get() = candidate.location
    override val totalBytes get() = original.totalBytes
    override fun isCurrent() = current()
    suspend fun move(progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult {
        val result = RecordingDocumentMoveTransaction(this).move(progress, publish)
        if (result.restoreSource) {
            // Only the transaction can authorize this fallback: it has just reproved the
            // complete original after a destination failure, and no delete has started.
            // Persist before the coordinator is allowed to restore its in-memory row.
            val expected = RecordingDocumentSelection(recording.id, recording.startedAtMs, destination)
            check(writeSelection(expected.copy(location = source), expected)) {
                "Could not restore the original recording selection"
            }
        }
        return result
    }
    override suspend fun copy(progress: (Long, Long) -> Unit) = candidate.copy(original, progress)
    override suspend fun verifySource() = original.verify()
    override suspend fun verifyDestination() = candidate.verify(original)

    override suspend fun publishDestination(publish: (String) -> Boolean): Boolean {
        lease.check()
        if (!candidate.publish() || !candidate.fastProof()) return false
        val selected = RecordingDocumentSelection(recording.id, recording.startedAtMs, destination)
        if (!writeSelection(selected, expected = null)) return false
        // The durable hint is not a path authority. Publication still requires the caller's
        // exact recording/profile CAS and both concrete candidates remain owned/reverified.
        val accepted = publish(destination)
        if (!accepted) {
            check(writeSelection(selected.copy(location = source), expected = selected)) {
                "Could not restore the original recording selection"
            }
        }
        return accepted
    }

    private fun writeSelection(selection: RecordingDocumentSelection, expected: RecordingDocumentSelection?): Boolean =
        backend.registry.mutateLatest(current, { state ->
            expected == null || state.selected.firstOrNull { it.recordingId == recording.id && it.startedAtMs == recording.startedAtMs } == expected
        }) { state ->
            state.copy(selected = state.selected.filterNot { it.recordingId == recording.id && it.startedAtMs == recording.startedAtMs } + selection)
        }

    override suspend fun deleteSource(): Boolean {
        // One full proof immediately before deleting. Subsequent per-file checks use the
        // captured target identities/revisions and inventory, not a growing number of hashes.
        if (!current() || !original.verify() || !candidate.verify(original) || !candidate.fastProof()) return false
        return original.delete { current() && candidate.fastProof() }
    }
    override suspend fun discardUnpublished() {
        // Job cancellation closes the original lease to retire blocked provider IO. Cleanup
        // is separately bounded to the exact journal/token under the still-current owner.
        RecordingDocumentIoLease(current).use(candidate::discard)
    }
    override fun close() = lease.close()
}

/** Exact immutable registry entry; logical streams concatenate only its sealed physical parts. */
internal class RecordingDocumentOwnedMoveSource(
    private val backend: AndroidRecordingDocumentBackend,
    private val root: RecordingDocumentRoot,
    private val entry: RecordingDocumentEntry,
    private val recording: LiveTvRecording,
    private val lease: RecordingDocumentIoLease,
    private val copying: Boolean = false,
) : RecordingDocumentMoveSource {
    override val location = entry.location
    override val info: String
    override val files: List<RecordingDocumentMoveFile>
    private var baseline = emptyMap<String, String>()
    override val hashes get() = baseline
    init {
        check(recording.status == RecordingStatus.DONE && recording.id == entry.recordingId && recording.startedAtMs == entry.startedAtMs)
        check(entry.phase == RecordingDocumentPhase.COMPLETE || copying && entry.phase == RecordingDocumentPhase.COPYING)
        check(entry.pending.isEmpty() && entry.retiredMedia.isEmpty() && entry.media.isNotEmpty() && entry.media.all { it.complete && it.bytes > 0 })
        check(recording.fileName.endsWith(".ts", true) || recording.fileName.endsWith(".mp4", true))
        check(entry.media.any { it.name == recording.fileName && it.bytes > 0 })
        info = backend.proof.metadata(root, entry, lease)
        check(LiveTvRecording.fromJson(parseObject(info), location) == recording) { "Recording metadata changed" }
        files = entry.media.map { RecordingDocumentMoveFile(it.name, it.bytes, true) } +
            entry.texts.map { text ->
                val bytes = textBytes(text.name)
                RecordingDocumentMoveFile(text.name, bytes.size.toLong(), false)
            } + RecordingDocumentMoveFile("info.json", info.encodeToByteArray().size.toLong(), false)
        check(files.map { it.name }.distinct().size == files.size && files.all { RecordingDocumentIds.child(it.name) })
    }
    private fun shape(): Boolean = runCatching {
        lease.check()
        backend.registry.cachedState()?.roots?.any { it == root } == true && backend.registry.entry(location) == entry &&
            backend.proof.metadata(root, entry, lease) == info && backend.proof.inventory(root, entry, lease).isNotEmpty()
    }.getOrDefault(false)
    private fun textBytes(name: String): ByteArray {
        val bytes = if (name == "info.json") info.encodeToByteArray() else
            checkNotNull(backend.readText(entry, name, lease)).encodeToByteArray()
        check(bytes.size <= RecordingDocumentBytes.MAX_TEXT)
        if (name != "info.json") check(RecordingDocumentBytes.sha256(bytes) == entry.texts.single { it.name == name }.sha256)
        return bytes
    }
    override fun open(name: String): InputStream {
        check(shape()) { "Recording changed" }
        val file = files.single { it.name == name }
        if (!file.media) return ByteArrayInputStream(textBytes(name))
        return RecordingDocumentPartInput(backend, root, entry, entry.media.single { it.name == name }, lease)
    }
    override fun verify(): Boolean = runCatching {
        if (!shape()) return@runCatching false
        val actual = files.associate { file -> file.name to open(file.name).use { MoveNativeFiles.hash(it, file.bytes, lease) } }
        if (!shape()) return@runCatching false
        if (baseline.isEmpty()) { baseline = actual; true } else actual == baseline
    }.getOrDefault(false)
    override fun delete(beforeDelete: () -> Boolean): Boolean =
        RecordingDocumentFiles.deleteInOwnedLease(backend, root, entry, lease, true, { runCatching { lease.check(); true }.getOrDefault(false) }, beforeDelete)
}

/** Read one part at a time and verify every stored part hash before advancing. */
internal class RecordingDocumentPartInput(private val backend: AndroidRecordingDocumentBackend,
    private val root: RecordingDocumentRoot, private val entry: RecordingDocumentEntry,
    private val media: RecordingDocumentMedia, private val lease: RecordingDocumentIoLease) : InputStream() {
    private var index = 0
    private var at = 0L
    private var descriptor: RecordingDocumentDescriptor? = null
    private var digest = MessageDigest.getInstance("SHA-256")
    private var closed = false
    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) == -1) -1 else it[0].toInt() and 255 }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        check(!closed); lease.check()
        if (length == 0) return 0
        while (index < media.parts.size) {
            val part = media.parts[index]
            val live = descriptor ?: backend.proof.gateway(root).open(entry.directoryId, part.documentId, false, lease,
                RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).also {
                check(it.identity().bytes == part.bytes); descriptor = it
            }
            if (at == part.bytes) {
                check(live.identity().bytes == part.bytes) { "Recording part length changed" }
                check(RecordingDocumentBytes.hex(digest.digest()) == part.sha256) { "Recording part changed" }
                live.close(); descriptor = null; index++; at = 0; digest = MessageDigest.getInstance("SHA-256")
                continue
            }
            check(live.identity().bytes == part.bytes) { "Recording part length changed" }
            val count = live.read(at, buffer, offset, minOf(length.toLong(), 64L * 1024, part.bytes - at).toInt())
            check(count > 0) { "Recording ended while copying" }
            check(live.identity().bytes == part.bytes) { "Recording part length changed" }
            digest.update(buffer, offset, count); at += count
            return count
        }
        return -1
    }
    override fun close() { if (closed) return; closed = true; descriptor?.close(); descriptor = null }
}

/** Provider bytes remain in a COPYING journal until metadata and complete logical hashes agree. */
internal class RecordingDocumentOwnedMoveDestination(
    private val backend: AndroidRecordingDocumentBackend,
    private val root: RecordingDocumentRoot,
    private val recording: LiveTvRecording,
    private val lease: RecordingDocumentIoLease,
    private val current: () -> Boolean,
) : RecordingDocumentMoveDestination {
    private var entry = backend.allocate(root, recording.id, recording.startedAtMs, lease, current).let { allocated ->
        val next = allocated.copy(phase = RecordingDocumentPhase.COPYING)
        check(backend.registry.replace(allocated, next, current)); next
    }
    override val location get() = entry.location
    private var expectedInfo: String? = null
    private var revisions = emptyMap<String, String>()
    private var inventory = emptyList<RecordingDocumentNode>()

    override fun copy(source: RecordingDocumentMoveSource, progress: (Long, Long) -> Unit) {
        check(source.totalBytes <= Long.MAX_VALUE - AndroidRecordingDocumentBackend.RESERVE &&
            (backend.proof.freeBytes(root, lease) ?: 0) >= source.totalBytes + AndroidRecordingDocumentBackend.RESERVE)
        var copied = 0L
        val writer = RecordingDocumentStagedMedia(backend, root, entry, lease, current)
        try {
            for (file in source.files.filter { it.media }) source.open(file.name).use { input ->
                val base = copied
                writer.write(file.name, file.bytes, input) { bytes, _ -> progress(base + bytes, source.totalBytes) }
                copied += file.bytes
            }
        } finally { entry = writer.entry }
        for (file in source.files.filter { !it.media && it.name != "info.json" }) {
            val bytes = source.open(file.name).use { readText(it, file.bytes) }
            entry = backend.writeText(entry, file.name, bytes.decodeToString(throwOnInvalidSequence = true), null, lease, current)
            copied += file.bytes; progress(copied, source.totalBytes)
        }
        entry = backend.writeCopiedInfo(entry, source.info, lease, current)
        expectedInfo = source.info
        copied += source.files.single { it.name == "info.json" }.bytes
        check(copied == source.totalBytes); progress(copied, source.totalBytes)
    }
    private fun view() = RecordingDocumentOwnedMoveSource(backend, root, entry, recording.copy(dir = location), lease, copying = true)
    override fun verify(source: RecordingDocumentMoveSource): Boolean = runCatching {
        val copy = view()
        if (source.files.associateBy { it.name } != copy.files.associateBy { it.name } ||
            copy.info != source.info || !copy.verify() || copy.hashes != source.hashes) return@runCatching false
        inventory = backend.proof.inventory(root, entry, lease)
        revisions = captureRevisions(inventory, lease)
        fastProof()
    }.getOrDefault(false)
    private fun captureRevisions(nodes: List<RecordingDocumentNode>, live: RecordingDocumentIoLease): Map<String, String> {
        val gateway = backend.proof.owned(root, entry, live)
        val parts = (entry.media + entry.retiredMedia).flatMap { it.parts }.associateBy { it.documentId }
        return nodes.associate { node ->
            val part = parts[node.id]
            node.id to gateway.open(entry.directoryId, node.id, false, live,
                part?.let { RecordingDocumentFileIdentity(it.device, it.inode, it.bytes) },
                maximumBytes = if (part != null) RecordingDocumentMedia.PART_BYTES else RecordingDocumentBytes.MAX_TEXT.toLong()).use {
                if (part != null) check(it.identity().bytes == part.bytes)
                val revision = it.revision()
                if (part != null) check(it.identity().bytes == part.bytes)
                revision
            }
        }
    }
    override fun fastProof(): Boolean = runCatching {
        lease.check()
        expectedInfo != null && revisions.isNotEmpty() && current() && backend.registry.entry(location) == entry &&
            backend.proof.metadata(root, entry, lease) == expectedInfo && backend.proof.inventory(root, entry, lease) == inventory &&
            captureRevisions(inventory, lease) == revisions
    }.getOrDefault(false)
    override fun publish(): Boolean {
        if (!fastProof() || entry.phase != RecordingDocumentPhase.COPYING) return false
        val complete = entry.copy(phase = RecordingDocumentPhase.COMPLETE)
        if (!backend.registry.replace(entry, complete, current)) return false
        entry = complete
        return fastProof()
    }
    override fun discard(cleanupLease: RecordingDocumentIoLease) {
        // Exact entry/token/inventory only. A partial/unknown provider candidate stays protected.
        if (!current() || backend.registry.entry(location) != entry || entry.phase !in setOf(RecordingDocumentPhase.COPYING, RecordingDocumentPhase.COMPLETE)) return
        RecordingDocumentFiles.deleteInOwnedLease(backend, root, entry, cleanupLease, true, current)
    }
    private fun readText(input: InputStream, expected: Long): ByteArray {
        check(expected in 0..RecordingDocumentBytes.MAX_TEXT.toLong())
        val output = java.io.ByteArrayOutputStream(expected.toInt())
        val buffer = ByteArray(8192)
        while (true) { lease.check(); val n = input.read(buffer); if (n < 0) break; check(output.size().toLong() + n <= expected); output.write(buffer, 0, n) }
        check(output.size().toLong() == expected)
        return output.toByteArray()
    }
}
