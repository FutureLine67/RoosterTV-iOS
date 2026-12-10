package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingStatus
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Actual adapter + registry + common transaction. Provider IO is deliberately a separate seam. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class RecordingDocumentMoveAdapterTest {
    private class Store : RecordingDocumentStateStore {
        var bytes: String? = null
        var writes = 0
        var failWriteAt = -1
        override fun read() = bytes?.let { RecordingDocumentStoredState.Present(it) } ?: RecordingDocumentStoredState.Absent
        override fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean {
            writes++
            if (writes == failWriteAt || bytes != expected || !current()) return false
            bytes = next; return true
        }
    }
    private class Source : RecordingDocumentMoveSource {
        override val location = "/managed/source"
        override val info = "{\"opaque\":true}"
        override val files = listOf(RecordingDocumentMoveFile("recording.ts", 3, true))
        override val hashes = mapOf("recording.ts" to "unchanged")
        var proofs = 0
        var deleted = false
        var checksDuringDelete = 0
        override fun open(name: String): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3))
        override fun verify(): Boolean { proofs++; return !deleted }
        override fun delete(beforeDelete: () -> Boolean): Boolean {
            checksDuringDelete++
            if (!beforeDelete()) return false
            deleted = true; return true
        }
    }
    private class Destination : RecordingDocumentMoveDestination {
        override val location = "/managed/destination"
        var copied = false
        var published = false
        var discarded = false
        var fullProofs = 0
        var failFullProofAt = -1
        var fast = true
        var cleanupWasOpen = false
        override fun copy(source: RecordingDocumentMoveSource, progress: (Long, Long) -> Unit) {
            copied = true; progress(source.totalBytes, source.totalBytes)
        }
        override fun verify(source: RecordingDocumentMoveSource): Boolean {
            fullProofs++
            if (fullProofs == failFullProofAt) fast = false
            return copied && fast
        }
        override fun fastProof() = fast
        override fun publish(): Boolean { published = true; return true }
        override fun discard(cleanupLease: RecordingDocumentIoLease) {
            cleanupLease.check(); cleanupWasOpen = true; discarded = true
        }
    }
    private class Fixture {
        val store = Store()
        val registry = RecordingDocumentRegistry(store).also { checkNotNull(it.state()) }
        val backend = mockk<AndroidRecordingDocumentBackend>().also { fake -> every { fake.registry } returns registry }
        val source = Source()
        val destination = Destination()
        var current = true
        val lease = RecordingDocumentIoLease { current }
        val rec = LiveTvRecording("movie", "channel", "Channel", null, "Title", startedAtMs = 100,
            stopAtMs = 200, status = RecordingStatus.DONE, dir = source.location)
        val access = RecordingDocumentMoveAdapter(backend, source, destination, rec, lease) { current }
        fun selected() = registry.state()!!.selected.single().location
    }

    @Test fun durableSelectionPrecedesRecorderCasAndDeletion() = runBlocking {
        val f = Fixture()
        val result = f.access.move({ _, _ -> }) { location ->
            assertEquals(f.destination.location, location)
            assertEquals(location, f.selected())
            assertFalse(f.source.deleted)
            assertTrue(f.destination.published)
            true
        }
        assertTrue(result.sourceRemoved)
        assertTrue(f.source.deleted)
        assertEquals(1, f.source.checksDuringDelete)
        assertEquals(3, f.destination.fullProofs)
        assertFalse(f.destination.discarded)
    }

    @Test fun rejectedCasRestoresSourceHintAndDiscardsOnlyCandidate() = runBlocking {
        val f = Fixture()
        val error = runCatching { f.access.move({ _, _ -> }) { false } }.exceptionOrNull()
        assertNotNull(error)
        assertEquals(f.source.location, f.selected())
        assertFalse(f.source.deleted)
        assertTrue(f.destination.discarded)
    }

    @Test fun failedDurableSelectionNeverCallsRecorderCasOrDeletesOriginal() = runBlocking {
        val f = Fixture(); f.store.failWriteAt = 1
        var callback = false
        assertNotNull(runCatching { f.access.move({ _, _ -> }) { callback = true; true } }.exceptionOrNull())
        assertFalse(callback)
        assertFalse(f.source.deleted)
        assertTrue(f.destination.discarded)
        assertTrue(f.registry.state()!!.selected.isEmpty())
    }

    @Test fun failedRollbackRetainsBothCopiesRatherThanDiscardingUncertainSelection() = runBlocking {
        val f = Fixture(); f.store.failWriteAt = 2
        assertNotNull(runCatching { f.access.move({ _, _ -> }) { false } }.exceptionOrNull())
        assertEquals(f.destination.location, f.selected())
        assertFalse(f.source.deleted)
        assertFalse(f.destination.discarded)
    }

    @Test fun cleanupUsesFreshOwnedLeaseAfterIoLeaseRetirement() = runBlocking {
        val f = Fixture(); f.lease.close()
        f.access.discardUnpublished()
        assertTrue(f.destination.cleanupWasOpen)
    }

    @Test fun destinationChangeAtDeleteBoundaryKeepsOriginal() = runBlocking {
        val f = Fixture()
        f.destination.copy(f.source) { _, _ -> }
        f.destination.fast = false
        assertFalse(f.access.deleteSource())
        assertFalse(f.source.deleted)
        assertEquals(0, f.source.checksDuringDelete)
    }

    @Test fun postPublicationCorruptionRestoresDurableSourceSelectionBeforeReturningFallback() = runBlocking {
        val f = Fixture(); f.destination.failFullProofAt = 2
        val result = f.access.move({ _, _ -> }) { true }
        assertTrue(result.restoreSource)
        assertFalse(result.sourceRemoved)
        assertEquals(4, f.source.proofs)
        val reloaded = RecordingDocumentRegistry(f.store).state()!!
        assertEquals(f.source.location, reloaded.selected.single().location)
        assertFalse(f.source.deleted)
        assertFalse(f.destination.discarded)
    }

    @Test fun failedFallbackHintAcknowledgmentDoesNotClaimDurableRestorationOrDeleteEitherCopy() = runBlocking {
        val f = Fixture(); f.destination.failFullProofAt = 2; f.store.failWriteAt = 2
        assertNotNull(runCatching { f.access.move({ _, _ -> }) { true } }.exceptionOrNull())
        assertEquals(f.destination.location, f.selected())
        assertFalse(f.source.deleted)
        assertFalse(f.destination.discarded)
    }
}
