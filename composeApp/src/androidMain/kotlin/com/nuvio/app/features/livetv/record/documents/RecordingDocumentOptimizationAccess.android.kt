package com.nuvio.app.features.livetv.record.documents

import android.content.Context
import com.nuvio.app.features.livetv.record.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Borrowed media reservation: the common HEVC worker has joined C1 BEFORE taking storage lock.
 * This access never joins C1 or reacquires that non-reentrant mutex. */
@OptIn(InternalCoroutinesApi::class)
internal suspend fun RecordingDocumentsAndroid.optimizationAccess(context: Context,
    recording: LiveTvRecording, current: () -> Boolean): RecordingDocumentOptimizationAccess {
    val backend = backend(context)
    val original = backend.entry(recording.dir)
    val root = backend.root(original.rootId)
    val closed = AtomicBoolean(false)
    val publishedName = AtomicReference<String?>(null)
    fun admitted(): Boolean {
        if (closed.get() || !current()) return false
        val state = backend.registry.cachedState() ?: return false
        val entry = state.entries.firstOrNull { it.location == original.location } ?: return false
        return state.roots.any { it == root } && entry.recordingId == recording.id && entry.startedAtMs == recording.startedAtMs &&
            LiveTvRecorder.recordings.value.any { it.id == recording.id && it.startedAtMs == recording.startedAtMs &&
                it.dir == recording.dir && it.fileName in setOf(recording.fileName, publishedName.get()) }
    }
    val lease = RecordingDocumentIoLease(::admitted)
    val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
        if (it != null) lease.close() // no release of caller's outer media reservation
    }
    try {
        if (!admitted() || original.phase != RecordingDocumentPhase.COMPLETE || original.pending.isNotEmpty())
            throw RecordingDocumentException(RecordingDocumentDenial.INCOMPLETE)
        val raw = backend.proof.metadata(root, original, lease)
        val info = backend.proof.requireMetadata(original, raw)
        if ((info["fileName"] ?: JsonPrimitive("recording.ts")) != JsonPrimitive(recording.fileName) ||
            info["status"] != JsonPrimitive(RecordingStatus.DONE.name))
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val media = original.media.singleOrNull { it.name == recording.fileName && it.complete && it.bytes > 0 }
            ?: throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_LAYOUT)
        val extension = media.name.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("ts", "mp4")) throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_LAYOUT)
        backend.proof.verifyMedia(root, original, lease)
        return object : RecordingDocumentOptimizationAccess {
            override val recording = recording
            override val sourceBytes = media.bytes
            override val inputExtension = extension
            override fun isCurrent() = admitted()
            override fun destinationFreeBytes() = backend.proof.freeBytes(root, lease)
            override suspend fun stageInput(destination: File, progress: (Long, Long) -> Unit) = withContext(backend.io) {
                lease.check()
                val entry = backend.entry(original.location)
                if (backend.proof.metadata(root, entry, lease) != raw || entry.media != original.media)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                var done = 0L
                val buffer = ByteArray(64 * 1024)
                FileOutputStream(destination).use { output ->
                    for (part in media.parts) backend.proof.gateway(root).open(entry.directoryId, part.documentId,
                        false, lease, RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        var at = 0L
                        while (at < part.bytes) {
                            currentCoroutineContext().ensureActive(); lease.check()
                            val n = input.read(at, buffer, 0, minOf(buffer.size.toLong(), part.bytes - at).toInt())
                            if (n <= 0) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                            output.write(buffer, 0, n); digest.update(buffer, 0, n)
                            at += n; done += n; progress(done, sourceBytes)
                        }
                        if (input.identity().bytes != part.bytes || RecordingDocumentBytes.hex(digest.digest()) != part.sha256)
                            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    }
                    output.flush(); output.fd.sync()
                }
                if (destination.length() != sourceBytes || backend.proof.metadata(root, backend.entry(original.location), lease) != raw)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
            override suspend fun publishOutput(output: File, progress: (Long, Long) -> Unit): RecordingOptimizationState = withContext(backend.io) {
                currentCoroutineContext().ensureActive(); lease.check()
                val bytes = output.length()
                if (!output.isFile || bytes <= 0 || bytes >= sourceBytes)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                val before = backend.entry(original.location)
                if (before.media != original.media || backend.proof.metadata(root, before, lease) != raw)
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                backend.proof.verifyMedia(root, before, lease)
                val name = "hevc-${UUID.randomUUID()}.mp4"
                val staged = RecordingDocumentStagedMedia(backend, root, before, lease, ::admitted)
                val converted = output.inputStream().use { staged.write(name, bytes, it, progress) }
                var live = staged.entry
                backend.proof.verifyMedia(root, live, lease) // independently read both original and output
                if (backend.proof.metadata(root, live, lease) != raw || !admitted())
                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                val changed = JsonObject(Json.parseToJsonElement(raw).jsonObject + mapOf(
                    "fileName" to JsonPrimitive(name), "sizeBytes" to JsonPrimitive(bytes)))
                // Unknown/C1 binding fields remain unchanged; stale offsets stay suppressed.
                live = backend.writeText(live, "info.json", changed.toString(), raw, lease, ::admitted)
                publishedName.set(name)
                val published = live.copy(media = live.media.filterNot { it.name in setOf(media.name, converted.name) } + converted,
                    retiredMedia = live.retiredMedia + media,
                    phase = RecordingDocumentPhase.PUBLISHED)
                if (!backend.registry.replace(live, published, ::admitted))
                    throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                live = published
                // No provider IO is performed under the recorder's small model monitor.
                if (!LiveTvRecorder.optimizedDocument(recording, name, bytes))
                    return@withContext RecordingOptimizationState("DONE", 100, "Converted copy saved; refresh recordings before further storage work")
                // Post-publication verification precedes every source reclamation attempt.
                backend.proof.verifyMedia(root, live, lease)
                val metadata = backend.proof.metadata(root, live, lease)
                val revisions = live.media.flatMap { it.parts }.associate { part ->
                    part.documentId to backend.proof.gateway(root).open(live.directoryId, part.documentId, false, lease,
                        RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use { descriptor ->
                        if (descriptor.identity().bytes != part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                        descriptor.revision()
                    }
                }
                for (part in media.parts) {
                    backend.proof.gateway(root).open(live.directoryId, part.documentId, false, lease,
                        RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use {
                        if (RecordingDocumentBytes.digest(it, part.bytes, lease) != part.sha256)
                            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    }
                }
                val deleting = live.copy(phase = RecordingDocumentPhase.DELETING)
                if (!backend.registry.replace(live, deleting, ::admitted))
                    throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                live = deleting
                var cleaned = true
                cleanup@ for (part in media.parts) {
                    try {
                        lease.check()
                        val fresh = backend.entry(live.location)
                        if (fresh != live || backend.proof.metadata(root, fresh, lease) != metadata)
                            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                        backend.proof.inventory(root, fresh, lease)
                        val gateway = backend.proof.owned(root, fresh, lease)
                        // Bounded metadata checks, not N complete destination rehashes.
                        for (destinationPart in fresh.media.flatMap { it.parts }) {
                            gateway.open(fresh.directoryId, destinationPart.documentId, false, lease,
                                RecordingDocumentFileIdentity(destinationPart.device, destinationPart.inode, destinationPart.bytes)).use {
                                if (it.identity().bytes != destinationPart.bytes || it.revision() != revisions[destinationPart.documentId])
                                    throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                            }
                        }
                        gateway.open(live.directoryId, part.documentId, false, lease,
                            RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use {
                            if (RecordingDocumentBytes.digest(it, part.bytes, lease) != part.sha256)
                                throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                        }
                        lease.check()
                        if (!gateway.delete(live.directoryId, part.documentId, lease)) { cleaned = false; break@cleanup }
                    } catch (_: Exception) { cleaned = false; break@cleanup }
                }
                if (cleaned) backend.registry.replace(live, live.copy(retiredMedia = emptyList(), phase = RecordingDocumentPhase.COMPLETE), ::admitted)
                RecordingOptimizationState("DONE", 100, if (cleaned) "Converted to HEVC"
                    else "Converted to HEVC; original cleanup stopped and remaining parts were kept")
            }
            override fun close() { if (closed.compareAndSet(false, true)) { cancellation?.dispose(); lease.close() } }
        }
    } catch (error: Exception) { cancellation?.dispose(); closed.set(true); lease.close(); throw error }
}
