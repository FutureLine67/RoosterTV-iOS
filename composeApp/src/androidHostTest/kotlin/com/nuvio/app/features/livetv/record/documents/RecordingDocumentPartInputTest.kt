package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingStatus
import io.mockk.every
import io.mockk.just
import io.mockk.Runs
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real logical reader and real digests; resolver/FD implementation has separate native QA. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class RecordingDocumentPartInputTest {
    private class Fixture(payloads: List<ByteArray>, sealed: List<ByteArray> = payloads, val truncated: Boolean = false) {
        var current = true
        val lease = RecordingDocumentIoLease { current }
        val gateway = mockk<AndroidRecordingDocuments>()
        val proof = mockk<RecordingDocumentProof>()
        val backend = mockk<AndroidRecordingDocumentBackend>()
        val root = RecordingDocumentRoot("document-tree:00000000-0000-0000-0000-000000000001", "tree", "provider", "root", "namespace", "marker",
            "00000000-0000-0000-0000-000000000002", 1, "Test", 1)
        val media = RecordingDocumentMedia("recording.ts", sealed.mapIndexed { index, bytes ->
            RecordingDocumentPart("part-$index", bytes.size.toLong(), RecordingDocumentBytes.sha256(bytes), 1, index.toLong() + 1)
        }, true)
        val entry = RecordingDocumentEntry(root.id, 1, "00000000-0000-0000-0000-000000000003", "movie", 100,
            "folder", "owner", "info", 1, listOf(media), RecordingDocumentPhase.COMPLETE, "0".repeat(64))
        val observedSizes = payloads.map { it.size.toLong() }.toMutableList()
        val descriptors = payloads.mapIndexed { index, bytes ->
            mockk<RecordingDocumentDescriptor>().also { fd ->
                every { fd.identity() } answers { RecordingDocumentFileIdentity(1, index.toLong() + 1, observedSizes[index]) }
                every { fd.read(any(), any(), any(), any()) } answers {
                    val position = firstArg<Long>().toInt()
                    if (truncated || position >= bytes.size) -1 else {
                        val count = minOf(arg<Int>(3), bytes.size - position)
                        bytes.copyInto(secondArg<ByteArray>(), thirdArg<Int>(), position, position + count)
                        count
                    }
                }
                every { fd.close() } just Runs
            }
        }
        init {
            every { backend.proof } returns proof
            every { proof.gateway(root) } returns gateway
            every { gateway.open(entry.directoryId, any(), false, lease, any(), any()) } answers {
                descriptors[secondArg<String>().removePrefix("part-").toInt()]
            }
        }
        fun input() = RecordingDocumentPartInput(backend, root, entry, media, lease)
    }

    @Test fun sealedPartsBecomeOneExactLogicalByteStream() {
        val first = ByteArray(70001) { (it % 251).toByte() }
        val second = byteArrayOf(9, 8, 7)
        val f = Fixture(listOf(first, second))
        f.input().use { assertArrayEquals(first + second, it.readBytes()) }
        f.descriptors.forEach { fd -> verify(exactly = 1) { fd.close() } }
    }

    @Test fun corruptedPartIsRejectedBeforeOpeningNextPart() {
        val f = Fixture(listOf(byteArrayOf(2), byteArrayOf(3)), listOf(byteArrayOf(1), byteArrayOf(3)))
        f.input().use { input -> assertNotNull(runCatching { input.readBytes() }.exceptionOrNull()) }
        verify(exactly = 0) { f.descriptors[1].read(any(), any(), any(), any()) }
    }

    @Test fun prematureProviderEofCannotBecomeSuccessfulShortCopy() {
        val f = Fixture(listOf(byteArrayOf(1, 2, 3)), truncated = true)
        f.input().use { assertNotNull(runCatching { it.readBytes() }.exceptionOrNull()) }
    }

    @Test fun retiredPermissionRejectsNextReadAndCloseIsIdempotent() {
        val f = Fixture(listOf(byteArrayOf(1, 2)))
        val input = f.input()
        assertEquals(1, input.read())
        f.current = false
        assertNotNull(runCatching { input.read() }.exceptionOrNull())
        input.close(); input.close()
        verify(exactly = 1) { f.descriptors.single().close() }
    }

    @Test fun zeroLengthReadDoesNotOpenAProviderDescriptor() {
        val f = Fixture(listOf(byteArrayOf(1)))
        f.input().use { assertEquals(0, it.read(ByteArray(0))) }
        verify(exactly = 0) { f.gateway.open(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun unresolvedRetiredMediaRejectsMoveBeforeAnyProviderCopyOrDelete() {
        val f = Fixture(listOf(byteArrayOf(1)))
        val old = f.media.copy(name = "original.ts", parts = f.media.parts.map { it.copy(documentId = "retired-part") })
        val entry = f.entry.copy(retiredMedia = listOf(old))
        val rec = LiveTvRecording("movie", "channel", "Channel", null, "Title", startedAtMs = 100,
            stopAtMs = 200, status = RecordingStatus.DONE, dir = entry.location)
        assertNotNull(runCatching { RecordingDocumentOwnedMoveSource(f.backend, f.root, entry, rec, f.lease) }.exceptionOrNull())
        verify(exactly = 0) { f.proof.metadata(any(), any(), any()) }
        verify(exactly = 0) { f.gateway.open(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun appendedBytesAfterFinalReadCannotBecomeAcceptedEofProof() {
        val f = Fixture(listOf(byteArrayOf(1), byteArrayOf(2)))
        f.input().use { input ->
            assertEquals(1, input.read())
            // The original prefix/hash is unchanged, but a sealed part has grown.
            f.observedSizes[0] = 2
            assertNotNull(runCatching { input.read() }.exceptionOrNull())
        }
        verify(exactly = 0) { f.descriptors[1].read(any(), any(), any(), any()) }
    }
}
