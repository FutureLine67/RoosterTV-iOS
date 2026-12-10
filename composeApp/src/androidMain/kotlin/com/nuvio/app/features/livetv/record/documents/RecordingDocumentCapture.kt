package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.NetworkUploads
import kotlinx.coroutines.*
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class RecordingDocumentCaptureFinish(val complete: Boolean, val bytes: Long,
    val reason: RecordingDocumentDenial? = null)

/** One held sink across HTTP retries/HLS pieces; borrowed stream close never closes the session. */
internal class RecordingDocumentCapture private constructor(
    internal val backend: AndroidRecordingDocumentBackend,
    internal val root: RecordingDocumentRoot,
    val location: String,
    private val work: RecordingDocumentWorkLease,
    private val exists: () -> Boolean,
    private val partBytes: Long,
) {
    private class Part(val id: String, val device: Long, val inode: Long, var bytes: Long = 0,
        var hash: String = "", var descriptor: RecordingDocumentDescriptor? = null,
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256"))
    private class Media(var name: String, val parts: MutableList<Part> = mutableListOf())
    private val lock = Any()
    private val stopped = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val borrowed = AtomicBoolean(false)
    private val media = linkedMapOf<String, Media>()
    @Volatile private var lengths = emptyMap<String, Long>()
    @Volatile private var failure: RecordingDocumentDenial? = null
    @Volatile private var finishResult: RecordingDocumentCaptureFinish? = null
    @Volatile private var cleanup: RecordingDocumentWorkLease? = null
    private var lastSpaceCheck = 0L
    private var checkedBytes = 0L

    fun size(name: String): Long = lengths[name] ?: 0
    fun totalBytes(): Long = lengths.values.sum()
    fun isFinalizing(): Boolean = finished.get() && finishResult == null
    fun check() {
        failure?.let { throw RecordingDocumentException(it) }
        if (stopped.get() || finished.get() || !exists()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        work.io.check()
    }
    fun metadataFailed() { failure = RecordingDocumentDenial.IO_FAILED }
    /** Called on IO before each network request, and periodically while a raw stream continues. */
    fun checkDestination() {
        try {
            check()
            val entry = backend.entry(location)
            backend.proof.owned(root, entry, work.io).requireGrant(work.io, writable = true)
            if ((backend.proof.freeBytes(root, work.io) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)) < AndroidRecordingDocumentBackend.RESERVE)
                throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
        } catch (error: Exception) {
            if (!stopped.get()) failure = (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED
            throw error
        }
    }
    /** Prompt cancellation only; finalization/recovery does not happen on the UI thread. */
    fun stopWrites(forced: Boolean = false) {
        if (forced) failure = RecordingDocumentDenial.INCOMPLETE
        stopped.set(true)
        work.io.close()
        if (forced) cleanup?.io?.close()
    }
    private fun snapshot(complete: Boolean = false): List<RecordingDocumentMedia> = media.values.filter { !complete || it.parts.isNotEmpty() }.map { item ->
        RecordingDocumentMedia(item.name, item.parts.map { RecordingDocumentPart(it.id, it.bytes, it.hash, it.device, it.inode) }, complete)
    }
    private fun cacheLengths() { lengths = media.mapValues { (_, value) -> value.parts.sumOf { it.bytes } } }
    private fun publish(lease: RecordingDocumentIoLease, complete: Boolean = false): RecordingDocumentEntry {
        lease.check()
        val before = backend.entry(location)
        val next = before.copy(media = snapshot(complete), phase = if (complete) RecordingDocumentPhase.COMPLETE else RecordingDocumentPhase.CAPTURING)
        if (!backend.registry.replace(before, next) { exists() }) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        return next
    }
    private fun newPart(item: Media): Part {
        check()
        if (item.parts.size >= RecordingDocumentMedia.MAX_PARTS) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
        val current = backend.entry(location)
        val gateway = backend.proof.owned(root, current, work.io)
        if ((backend.proof.freeBytes(root, work.io) ?: throw RecordingDocumentException(RecordingDocumentDenial.UNKNOWN_CAPACITY)) < AndroidRecordingDocumentBackend.RESERVE)
            throw RecordingDocumentException(RecordingDocumentDenial.NO_SPACE)
        val node = gateway.create(current.directoryId, "media-${UUID.randomUUID()}.part", false, work.io)
        val descriptor = gateway.open(current.directoryId, node.id, true, work.io, maximumBytes = partBytes)
        try {
            val identity = descriptor.identity()
            if (identity.device != root.volumeDevice || identity.bytes != 0L) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            val part = Part(node.id, identity.device, identity.inode, descriptor = descriptor)
            item.parts += part
            try { publish(work.io) } catch (error: Exception) { item.parts.remove(part); throw error }
            return part
        } catch (error: Exception) { descriptor.close(); throw error }
    }
    private fun seal(part: Part, lease: RecordingDocumentIoLease) {
        val current = backend.entry(location)
        val descriptor = part.descriptor ?: backend.proof.owned(root, current, lease).open(current.directoryId, part.id,
            true, lease, RecordingDocumentFileIdentity(part.device, part.inode, part.bytes), partBytes)
        try {
            if (descriptor.identity().bytes != part.bytes) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            descriptor.sync()
            if (part.hash.isEmpty()) part.hash = RecordingDocumentBytes.hex(part.digest.digest())
        } finally { descriptor.close(); part.descriptor = null }
    }

    fun borrow(name: String, append: Boolean): OutputStream {
        require(RecordingDocumentIds.child(name))
        check()
        if (!borrowed.compareAndSet(false, true)) throw RecordingDocumentException(RecordingDocumentDenial.BUSY)
        try {
            synchronized(lock) {
                if (!append && (media[name]?.parts?.sumOf { it.bytes } ?: 0) > 0) {
                    if (media.size >= 16) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
                    val old = media.remove(name)!!
                    old.parts.lastOrNull()?.let { seal(it, work.io) }
                    old.name = "unused-${UUID.randomUUID()}.bin"
                    media[old.name] = old // retain discarded protocol prefixes; never silently reclaim media
                }
                media.getOrPut(name) { Media(name) }
                cacheLengths()
            }
            return object : OutputStream() {
                private val closed = AtomicBoolean(false)
                override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
                override fun write(buffer: ByteArray, offset: Int, count: Int) {
                    require(offset >= 0 && count >= 0 && offset <= buffer.size - count)
                    if (closed.get()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                    var consumed = 0
                    while (consumed < count) {
                        val take = minOf(64 * 1024, count - consumed)
                        appendBytes(name, buffer, offset + consumed, take)
                        consumed += take
                    }
                }
                override fun flush() { if (!closed.get() && !stopped.get()) checkpoint() }
                override fun close() {
                    if (!closed.compareAndSet(false, true)) return
                    try { if (!stopped.get()) checkpoint() } finally { borrowed.set(false) }
                }
            }
        } catch (error: Exception) { borrowed.set(false); throw error }
    }

    private fun appendBytes(name: String, buffer: ByteArray, offset: Int, count: Int) = synchronized(lock) {
        check()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSpaceCheck >= 1_000 || totalBytes() - checkedBytes >= 8 * 1024 * 1024) {
            try { checkDestination() } catch (error: Exception) {
                failure = (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED
                throw RecordingDocumentException(failure!!, error)
            }
            lastSpaceCheck = now; checkedBytes = totalBytes()
        }
        val item = media.getValue(name)
        var used = 0
        try {
            while (used < count) {
                var part = item.parts.lastOrNull()
                if (part == null || part.bytes == partBytes) {
                    part?.let { seal(it, work.io) }
                    part = newPart(item)
                }
                val target = requireNotNull(part)
                val descriptor = target.descriptor ?: throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
                val take = minOf((count - used).toLong(), partBytes - target.bytes).toInt()
                var written = 0
                descriptor.write(target.bytes, buffer, offset + used, take) { n ->
                    // Account each completed pwrite even if cancellation closes the descriptor
                    // before its final stat. Finalization compares the exact known prefix.
                    target.digest.update(buffer, offset + used + written, n)
                    target.bytes += n; written += n
                    cacheLengths()
                }
                used += take
            }
        } catch (error: Exception) {
            if (!stopped.get()) failure = (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED
            throw RecordingDocumentException(failure ?: RecordingDocumentDenial.CHANGED, error)
        }
    }

    private fun checkpoint() = synchronized(lock) {
        check()
        try {
            media.values.mapNotNull { it.parts.lastOrNull()?.descriptor }.forEach { it.sync() }
            publish(work.io)
        } catch (error: Exception) {
            if (!stopped.get()) failure = (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED
            throw RecordingDocumentException(failure ?: RecordingDocumentDenial.CHANGED, error)
        }
    }

    /** Call from the recording job's finally, before DONE/HEVC/upload. The IO owner is joined. */
    suspend fun finish(): RecordingDocumentCaptureFinish = withContext(NonCancellable + backend.io) {
        finishResult?.let { return@withContext it }
        if (!finished.compareAndSet(false, true)) return@withContext RecordingDocumentCaptureFinish(false, totalBytes(), RecordingDocumentDenial.BUSY)
        stopped.set(true)
        work.io.close()
        val finalLease = backend.begin(root, exists)
        cleanup = finalLease
        try {
            finalLease.awaitReady()
            val result = synchronized(lock) {
                try {
                    // Old descriptors were closed on cancellation. Reopen exact inode/device
                    // under a fresh cleanup lease, sync, and seal the byte counts actually written.
                    media.values.forEach { item -> item.parts.forEach { part -> part.descriptor = null; seal(part, finalLease.io) } }
                    val prior = backend.entry(location)
                    val complete = failure == null && media.values.any { it.parts.any { part -> part.bytes > 0 } }
                    val next = prior.copy(media = snapshot(complete = complete),
                        phase = if (complete) RecordingDocumentPhase.COMPLETE else RecordingDocumentPhase.RECOVERY_REQUIRED)
                    backend.proof.inventory(root, next, finalLease.io)
                    if (!backend.registry.replace(prior, next, exists)) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                    RecordingDocumentCaptureFinish(complete, totalBytes(), failure ?: if (complete) null else RecordingDocumentDenial.INCOMPLETE)
                } catch (error: Exception) {
                    val prior = backend.registry.entry(location)
                    if (prior != null) backend.registry.replace(prior, prior.copy(phase = RecordingDocumentPhase.RECOVERY_REQUIRED), exists)
                    RecordingDocumentCaptureFinish(false, totalBytes(), (error as? RecordingDocumentException)?.reason ?: RecordingDocumentDenial.IO_FAILED)
                }
            }
            finishResult = result
            result
        } catch (error: Exception) {
            RecordingDocumentCaptureFinish(false, totalBytes(), (error as? RecordingDocumentException)?.reason
                ?: RecordingDocumentDenial.IO_FAILED).also { finishResult = it }
        } finally { cleanup = null; finalLease.close(); work.close() }
    }

    companion object {
        @OptIn(InternalCoroutinesApi::class)
        suspend fun create(backend: AndroidRecordingDocumentBackend, root: RecordingDocumentRoot,
            recordingId: String, startedAtMs: Long, current: () -> Boolean, exists: () -> Boolean,
            partBytes: Long = RecordingDocumentMedia.PART_BYTES): RecordingDocumentCapture {
            require(partBytes in 1..RecordingDocumentMedia.PART_BYTES)
            val accepted = AtomicBoolean(false)
            val work = backend.begin(root) { exists() && (accepted.get() || current()) }
            val cancelled = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                if (it != null) work.io.close()
            }
            try {
                work.awaitReady()
                val entry = NetworkUploads.withStorageLock {
                    withContext(backend.io) { backend.allocate(root, recordingId, startedAtMs, work.io, current) }
                }
                accepted.set(true)
                return RecordingDocumentCapture(backend, root, entry.location, work, exists, partBytes)
            } catch (error: Throwable) { work.close(); throw error }
            finally { cancelled?.dispose() }
        }
    }
}
