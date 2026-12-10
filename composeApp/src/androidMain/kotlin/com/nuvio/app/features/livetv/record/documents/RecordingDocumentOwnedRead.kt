package com.nuvio.app.features.livetv.record.documents

import android.os.SystemClock
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.record.LiveTvRecording
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A verified immutable media snapshot. Prompt cancellation closes FDs but keeps the work
 * reservation until the Range server has retired all real blocking workers. */
internal class RecordingDocumentOwnedRead private constructor(
    private val backend: AndroidRecordingDocumentBackend,
    private val root: RecordingDocumentRoot,
    private val entry: RecordingDocumentEntry,
    private val media: RecordingDocumentMedia,
    private val recording: LiveTvRecording,
    private val work: RecordingDocumentWorkLease,
    private val current: () -> Boolean,
    private val retired: () -> Unit,
) : RecordingDocumentReadAccess {
    override val sessionId = UUID.randomUUID().toString()
    override val title = recording.title.take(256)
    override val length = media.bytes
    override val mime = if (media.name.endsWith(".mp4", true)) "video/mp4" else "video/mp2t"
    private val cancelled = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val readers = AtomicInteger(0)
    private val available = Semaphore(2)
    private class Slot { var part = -1; var descriptor: RecordingDocumentDescriptor? = null }
    private val slots = listOf(Slot(), Slot())
    private val slotsLock = Any()
    private val occupied = mutableSetOf<Slot>()
    private val proofLock = Any()
    private var checkedAt = SystemClock.elapsedRealtime()

    override fun isCurrent(): Boolean {
        if (cancelled.get() || closing.get() || !current()) return false
        val saved = backend.registry.cachedState() ?: return false
        val live = saved.entries.firstOrNull { it.location == entry.location } ?: return false
        return saved.roots.any { it == root } && live.recordingId == entry.recordingId &&
            live.startedAtMs == entry.startedAtMs && live.media.firstOrNull { it.name == media.name } == media &&
            live.phase in setOf(RecordingDocumentPhase.COMPLETE, RecordingDocumentPhase.PUBLISHED, RecordingDocumentPhase.DELETING)
    }
    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        require(position >= 0 && offset >= 0 && count in 0..64 * 1024 && offset <= buffer.size - count)
        checkCurrent()
        if (count == 0) return 0
        if (position >= length) return -1
        if (!available.tryAcquire()) throw RecordingDocumentException(RecordingDocumentDenial.BUSY)
        readers.incrementAndGet()
        val slot = synchronized(slotsLock) { slots.first { it !in occupied }.also { occupied += it } }
        try {
            checkCurrent()
            // Provider and namespace checks occur on the actual IO worker, never service polling.
            synchronized(proofLock) {
                if (SystemClock.elapsedRealtime() - checkedAt >= 5_000) {
                    backend.proof.inventory(root, backend.entry(entry.location), work.io)
                    checkedAt = SystemClock.elapsedRealtime()
                }
            }
            val spans = RecordingDocumentRanges.readSpans(media.parts.map { it.bytes }, position,
                minOf(count.toLong(), length - position))
            var copied = 0
            for (span in spans) {
                checkCurrent()
                val part = media.parts[span.part]
                if (slot.part != span.part) {
                    slot.descriptor?.close(); slot.descriptor = null
                    slot.descriptor = backend.proof.gateway(root).open(entry.directoryId, part.documentId, false,
                        work.io, RecordingDocumentFileIdentity(part.device, part.inode, part.bytes))
                    slot.part = span.part
                }
                val descriptor = checkNotNull(slot.descriptor)
                if (descriptor.identity().bytes != part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                var consumed = 0
                while (consumed < span.count.toInt()) {
                    val n = descriptor.read(span.offset + consumed, buffer, offset + copied, span.count.toInt() - consumed)
                    if (n <= 0) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    consumed += n; copied += n
                }
                if (descriptor.identity().bytes != part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
            checkCurrent()
            return copied
        } catch (error: Exception) { cancelReads(); throw error }
        finally {
            synchronized(slotsLock) { occupied -= slot }
            available.release()
            if (readers.decrementAndGet() == 0 && closing.get()) release()
        }
    }
    private fun checkCurrent() { if (!isCurrent()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED) }
    override fun cancelReads() { cancelled.set(true); work.io.close() }
    override fun close() {
        closing.set(true); cancelReads()
        if (readers.get() == 0) release()
    }
    private fun release() {
        if (!released.compareAndSet(false, true)) return
        try { work.close() } finally { VideoPlaying.closed(); retired() }
    }
    companion object {
        /** The caller already owns the reservation before acquiring the shared storage lock. */
        fun prepared(backend: AndroidRecordingDocumentBackend, recording: LiveTvRecording,
            work: RecordingDocumentWorkLease, current: () -> Boolean,
            retired: () -> Unit): RecordingDocumentOwnedRead {
            val entry = backend.entry(recording.dir)
            val root = backend.root(entry.rootId)
            val raw = backend.proof.metadata(root, entry, work.io)
            val info = backend.proof.requireMetadata(entry, raw)
            if (entry.recordingId != recording.id || entry.startedAtMs != recording.startedAtMs ||
                info["status"] != kotlinx.serialization.json.JsonPrimitive(com.nuvio.app.features.livetv.record.RecordingStatus.DONE.name) ||
                (info["fileName"] ?: kotlinx.serialization.json.JsonPrimitive("recording.ts")) != kotlinx.serialization.json.JsonPrimitive(recording.fileName) ||
                entry.phase !in setOf(RecordingDocumentPhase.COMPLETE, RecordingDocumentPhase.PUBLISHED, RecordingDocumentPhase.DELETING))
                throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            backend.proof.inventory(root, entry, work.io)
            val media = entry.media.singleOrNull { it.name == recording.fileName && it.complete && it.bytes > 0 }
                ?: throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_LAYOUT)
            if (!media.name.endsWith(".ts", true) && !media.name.endsWith(".mp4", true))
                throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_LAYOUT)
            val gateway = backend.proof.gateway(root)
            for (part in listOf(media.parts.first(), media.parts.last()).distinct()) gateway.open(entry.directoryId, part.documentId, false, work.io,
                RecordingDocumentFileIdentity(part.device, part.inode, part.bytes)).use {
                if (it.identity().bytes != part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            }
            return RecordingDocumentOwnedRead(backend, root, entry, media, recording, work, current, retired)
        }
    }
}
