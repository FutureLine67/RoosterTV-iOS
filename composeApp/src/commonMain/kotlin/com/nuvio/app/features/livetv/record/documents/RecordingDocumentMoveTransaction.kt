package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.RecordingMoveResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Transaction policy only. The adapter owns IDs, journal, bounded IO and fresh whole-copy proofs;
 * its caller owns the storage mutex, recorder identity CAS and media reservation. */
internal class RecordingDocumentMoveTransaction(private val access: RecordingDocumentMoveAccess) {
    suspend fun move(progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult {
        var published = false
        var uncertainPublication = false
        var deleteStarted = false
        fun current() = runCatching(access::isCurrent).getOrDefault(false)
        suspend fun proof(verify: suspend () -> Boolean): Boolean {
            currentCoroutineContext().ensureActive()
            if (!current()) return false
            val valid = try { verify() } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            currentCoroutineContext().ensureActive()
            return valid && current()
        }
        fun requireCurrent() { check(current()) { "Recording move permission changed" } }
        try {
            require(access.source.isNotBlank() && access.destination.isNotBlank() && access.source != access.destination && access.totalBytes > 0)
            currentCoroutineContext().ensureActive(); requireCurrent()
            check(proof(access::verifySource)) { "The original recording changed before copying" }
            var copied = 0L
            access.copy { bytes, total ->
                requireCurrent()
                check(total == access.totalBytes && bytes in copied..total) { "Invalid recording copy progress" }
                copied = bytes; progress(bytes, total)
            }
            currentCoroutineContext().ensureActive(); requireCurrent()
            check(proof(access::verifySource)) { "The original recording changed while copying" }
            check(proof(access::verifyDestination)) { "The copied recording could not be verified" }
            requireCurrent()
            var callbackStarted = false
            val accepted = try {
                access.publishDestination { destination ->
                    requireCurrent()
                    check(!callbackStarted && destination == access.destination) { "Recording move publication changed" }
                    callbackStarted = true
                    publish(destination).also { if (it) published = true }
                }
            } catch (failure: Throwable) {
                // A callback may throw after changing recorder state. An uncertain accepted
                // publication is not permission to discard its only visible destination.
                uncertainPublication = callbackStarted
                throw failure
            }
            if (accepted && !published) uncertainPublication = true
            check(accepted && published) { "Recording changed before the move could be published" }
            currentCoroutineContext().ensureActive()
            val sourceIntact = proof(access::verifySource)
            val destinationIntact = proof(access::verifyDestination)
            if (!sourceIntact || !destinationIntact || !current()) {
                // Destination verification may take time. Re-prove the original AFTER a
                // failed destination proof before asking the coordinator to restore it.
                val restore = !destinationIntact && !deleteStarted && current() && proof(access::verifySource) && current()
                return RecordingMoveResult(access.destination, false, restore)
            }
            currentCoroutineContext().ensureActive(); requireCurrent()
            // The adapter immediately rechecks both complete copies/current before first
            // delete. Any false/throw can mean partial deletion; never request fallback.
            deleteStarted = true
            val removed = try { access.deleteSource() } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            return RecordingMoveResult(access.destination, removed, false)
        } finally {
            try {
                if (!published && !uncertainPublication) withContext(NonCancellable) {
                    // Cleanup failure retains an owned incomplete journal for recovery; it
                    // must not replace the original cancellation or authorize source loss.
                    try { access.discardUnpublished() } catch (_: Exception) { }
                }
            } finally { access.close() }
        }
    }
}
