package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.RecordingMoveResult
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingDocumentMoveTransactionTest {
    private class Access : RecordingDocumentMoveAccess {
        override val source = "doc-recording:original"
        override val destination = "doc-recording:copied"
        val expected = linkedMapOf("recording.ts" to ByteArray(257) { it.toByte() },
            "info.json" to "{\"id\":\"one\",\"future\":\"keep\",\"phoneCommercialMediaName\":\"recording.ts\"}".encodeToByteArray(),
            "recording.edl" to "5 15 0\n".encodeToByteArray())
        var original = expected.mapValues { it.value.copyOf() }.toMutableMap()
        var copied = mutableMapOf<String, ByteArray>()
        override val totalBytes = expected.values.sumOf { it.size.toLong() }
        var admitted = true
        var sourceAvailable = true
        var destinationAvailable = true
        var destinationOwned = true
        var accepted = false
        var closes = 0
        var discards = 0
        var deletions = 0
        var sourceProofs = 0
        var destinationProofs = 0
        val events = mutableListOf<String>()
        var copyWork: (suspend Access.((Long, Long) -> Unit) -> Unit)? = null
        var sourceProof: (suspend Access.(Int) -> Unit)? = null
        var destinationProof: (suspend Access.(Int) -> Unit)? = null
        var afterPublication: (() -> Unit)? = null
        var publishResult = true
        var publishWithoutCallback = false
        var throwAfterPublish = false
        var deleteWork: (suspend Access.() -> Boolean)? = null
        var discardFails = false
        var retiring = false
        override fun isCurrent() = admitted && closes == 0
        private fun same(files: Map<String, ByteArray>) = files.keys == expected.keys && expected.all { (name, bytes) -> files[name]?.contentEquals(bytes) == true }
        fun originalIntact() = sourceAvailable && same(original)
        fun destinationIntact() = destinationAvailable && destinationOwned && same(copied)
        override suspend fun copy(progress: (Long, Long) -> Unit) {
            events += "copy"
            val action = copyWork
            if (action != null) action(this, progress) else {
                var bytes = 0L
                expected.forEach { (name, value) -> copied[name] = value.copyOf(); bytes += value.size; progress(bytes, totalBytes) }
            }
        }
        override suspend fun verifySource(): Boolean {
            events += "source-proof"; sourceProofs++; sourceProof?.invoke(this, sourceProofs)
            return originalIntact()
        }
        override suspend fun verifyDestination(): Boolean {
            events += "destination-proof"; destinationProofs++; destinationProof?.invoke(this, destinationProofs)
            return destinationIntact()
        }
        override suspend fun publishDestination(publish: (String) -> Boolean): Boolean {
            events += "publish"
            if (publishWithoutCallback) return true
            val result = publishResult && publish(destination)
            accepted = result
            if (result) afterPublication?.invoke()
            if (throwAfterPublish) error("Adapter failed after callback")
            return result
        }
        override suspend fun deleteSource(): Boolean {
            events += "delete"; deletions++
            val action = deleteWork
            if (action != null) return action(this)
            if (!isCurrent() || !originalIntact() || !destinationIntact()) return false
            original.clear(); return true
        }
        override suspend fun discardUnpublished() {
            events += "discard"; discards++
            check(!accepted && !retiring)
            if (discardFails) error("Cleanup unavailable")
            if (destinationOwned) copied.clear()
        }
        override fun close() { check(!retiring); events += "close"; closes++ }
        suspend fun move(publish: (String) -> Boolean = { true }): RecordingMoveResult =
            RecordingDocumentMoveTransaction(this).move({ _, _ -> }, publish)
    }

    @Test fun successReprovesWholeCopiesAfterAcceptanceBeforeAnySourceDelete() = runTest {
        val access = Access()
        val result = access.move()
        assertTrue(result.sourceRemoved); assertFalse(result.restoreSource)
        assertEquals(access.destination, result.destination)
        assertTrue(access.original.isEmpty()); assertTrue(access.destinationIntact())
        assertContentEquals(access.expected.getValue("info.json"), access.copied.getValue("info.json"))
        assertContentEquals(access.expected.getValue("recording.edl"), access.copied.getValue("recording.edl"))
        val published = access.events.indexOf("publish")
        assertEquals(listOf("source-proof", "destination-proof", "delete", "close"), access.events.drop(published + 1))
        assertEquals(0, access.discards); assertEquals(1, access.closes)
    }
    @Test fun changedOriginalBeforeCopyCannotCreateOrPublishADestination() = runTest {
        val access = Access().apply { original.getValue("recording.ts")[0]++ }
        assertFailsWith<IllegalStateException> { access.move() }
        assertFalse(access.events.contains("copy")); assertFalse(access.accepted)
        assertEquals(0, access.deletions); assertEquals(1, access.closes)
    }
    @Test fun failedPartialCopyDiscardsOnlyItsCandidateAndKeepsTheOriginal() = runTest {
        val access = Access().apply { copyWork = { _ -> copied["recording.ts"] = byteArrayOf(1); error("Copy failed") } }
        assertFailsWith<IllegalStateException> { access.move() }
        assertTrue(access.originalIntact()); assertTrue(access.copied.isEmpty())
        assertEquals(1, access.discards); assertEquals(0, access.deletions); assertFalse(access.accepted)
    }
    @Test fun replacedUnpublishedCandidateIsRetainedRatherThanBlindlyDeleted() = runTest {
        val access = Access().apply { copyWork = { _ -> copied["replacement"] = byteArrayOf(1); destinationOwned = false; error("Destination replaced") } }
        assertFailsWith<IllegalStateException> { access.move() }
        assertTrue(access.copied.containsKey("replacement")); assertTrue(access.originalIntact()); assertEquals(0, access.deletions)
    }
    @Test fun corruptionBeforePublicationCannotBeAccepted() = runTest {
        val access = Access().apply { destinationProof = { n -> if (n == 1) copied.getValue("recording.ts")[5]++ } }
        assertFailsWith<IllegalStateException> { access.move() }
        assertFalse(access.accepted); assertEquals(0, access.deletions); assertTrue(access.originalIntact())
    }
    @Test fun rejectedRecorderPublicationKeepsSourceAndDiscardsUnpublishedDestination() = runTest {
        val access = Access()
        assertFailsWith<IllegalStateException> { access.move { false } }
        assertTrue(access.originalIntact()); assertTrue(access.copied.isEmpty()); assertEquals(0, access.deletions)
    }
    @Test fun acceptedSameLengthMediaCorruptionRestoresOnlyTheFullyIntactOriginal() = runTest {
        val access = Access().apply { afterPublication = { copied.getValue("recording.ts")[5]++ } }
        val result = access.move()
        assertFalse(result.sourceRemoved); assertTrue(result.restoreSource)
        assertTrue(access.originalIntact()); assertFalse(access.destinationIntact())
        assertEquals(0, access.deletions); assertEquals(0, access.discards); assertEquals(4, access.sourceProofs)
    }
    @Test fun acceptedMissingMediaAndReplacedRawMetadataBothRetainSourceAndRequestGuardedFallback() = runTest {
        for (metadata in listOf(false, true)) {
            val access = Access().apply { afterPublication = {
                if (metadata) copied["info.json"] = "{\"future\":\"changed\"}".encodeToByteArray() else copied.remove("recording.ts")
            } }
            val result = access.move()
            assertTrue(result.restoreSource); assertFalse(result.sourceRemoved)
            assertEquals(0, access.deletions); assertEquals(0, access.discards); assertTrue(access.originalIntact())
        }
    }
    @Test fun acceptedSourceCorruptionNeverSelectsThatSourceOrStartsDeletion() = runTest {
        val access = Access().apply { afterPublication = { original.getValue("recording.ts")[0]++ } }
        val result = access.move()
        assertFalse(result.restoreSource); assertFalse(result.sourceRemoved)
        assertTrue(access.destinationIntact()); assertEquals(0, access.deletions)
    }
    @Test fun originalChangedWhileDestinationWasBeingVerifiedCannotBecomeFallback() = runTest {
        val access = Access().apply { destinationProof = { n -> if (n == 2) {
            copied.remove("recording.ts"); original.getValue("info.json")[0]++
        } } }
        val result = access.move()
        assertFalse(result.restoreSource); assertFalse(result.sourceRemoved); assertEquals(0, access.deletions)
    }
    @Test fun revokedProfileOrRemovedVolumeAfterPublicationCannotDeleteOrFallback() = runTest {
        for (revoke in listOf(false, true)) {
            val access = Access().apply { destinationProof = { n -> if (n == 2) {
                destinationAvailable = false; if (revoke) admitted = false else sourceAvailable = false
            } } }
            val result = access.move()
            assertFalse(result.restoreSource); assertFalse(result.sourceRemoved)
            assertEquals(0, access.deletions); assertEquals(0, access.discards)
        }
    }
    @Test fun failedOrPartialDeletionNeverFallsBackToThePossiblyDamagedSource() = runTest {
        for (throwFailure in listOf(false, true)) {
            val access = Access().apply { deleteWork = {
                original.remove("recording.ts")
                if (throwFailure) error("Drive removed during delete") else false
            } }
            val result = access.move()
            assertFalse(result.restoreSource); assertFalse(result.sourceRemoved)
            assertTrue(access.destinationIntact()); assertEquals(1, access.deletions); assertEquals(0, access.discards)
        }
    }
    @Test fun adapterReproofAtFirstDeleteCanRetainBothCopiesWithoutSourceFallback() = runTest {
        val access = Access().apply { deleteWork = { copied.getValue("recording.ts")[0]++; false } }
        val result = access.move()
        assertFalse(result.sourceRemoved); assertFalse(result.restoreSource); assertTrue(access.originalIntact())
    }
    @Test fun cancellationRetiresCopyChildrenBeforeUnpublishedCleanupAndClose() = runTest {
        val entered = CompletableDeferred<Unit>()
        val access = Access().apply { copyWork = { _ ->
            coroutineScope {
                retiring = true; entered.complete(Unit)
                try { awaitCancellation() } finally { withContext(NonCancellable) { delay(50); retiring = false; events += "copy-retired" } }
            }
        } }
        val task = launch { access.move() }
        entered.await(); task.cancelAndJoin()
        assertTrue(task.isCancelled); assertTrue(access.originalIntact())
        assertEquals(listOf("copy-retired", "discard", "close"), access.events.takeLast(3)); assertEquals(0, access.deletions)
    }
    @Test fun cancellationAfterAcceptedPublicationRetainsDestinationUntilActualProofRetires() = runTest {
        val entered = CompletableDeferred<Unit>()
        val access = Access().apply { sourceProof = { n -> if (n == 3) {
            retiring = true; entered.complete(Unit)
            try { awaitCancellation() } finally { withContext(NonCancellable) { delay(50); retiring = false } }
        } } }
        val task = launch { access.move() }
        entered.await(); task.cancelAndJoin()
        assertTrue(task.isCancelled); assertTrue(access.originalIntact()); assertTrue(access.destinationIntact())
        assertEquals(0, access.discards); assertEquals(0, access.deletions); assertEquals(1, access.closes)
    }
    @Test fun acceptedCallbackFollowedByAdapterFailureNeverDiscardsTheVisibleDestination() = runTest {
        val access = Access().apply { throwAfterPublish = true }
        assertFailsWith<IllegalStateException> { access.move() }
        assertTrue(access.accepted); assertTrue(access.destinationIntact()); assertTrue(access.originalIntact())
        assertEquals(0, access.discards); assertEquals(0, access.deletions)
    }
    @Test fun uncertainAdapterAcceptanceWithoutACallbackFailsClosedAndRetainsTheCandidate() = runTest {
        val access = Access().apply { publishWithoutCallback = true }
        assertFailsWith<IllegalStateException> { access.move() }
        assertTrue(access.destinationIntact()); assertTrue(access.originalIntact()); assertEquals(0, access.discards)
    }
    @Test fun cleanupFailureDoesNotMaskCopyFailureAndStillClosesTheOwnedAccess() = runTest {
        val access = Access().apply { discardFails = true; copyWork = { _ -> error("Copy failed") } }
        val failure = assertFailsWith<IllegalStateException> { access.move() }
        assertEquals("Copy failed", failure.message); assertEquals(1, access.closes); assertTrue(access.originalIntact())
    }
    @Test fun invalidProgressCannotAuthorizePublicationOrDelete() = runTest {
        val access = Access().apply { copyWork = { progress -> progress(totalBytes + 1, totalBytes) } }
        assertFailsWith<IllegalStateException> { access.move() }
        assertTrue(access.originalIntact()); assertFalse(access.accepted); assertEquals(0, access.deletions)
    }
}
