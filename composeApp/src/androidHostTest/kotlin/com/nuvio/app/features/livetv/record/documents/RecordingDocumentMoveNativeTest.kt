package com.nuvio.app.features.livetv.record.documents

import android.app.Application
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.ManagedRecordingStorage
import com.nuvio.app.features.livetv.record.RecordingStatus
import com.nuvio.app.features.livetv.record.RecordingStorageChoice
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.Comparator
import kotlin.test.*

/** Real files/FileChannels/managed roots, without IO mocks or DocumentsProvider claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingDocumentMoveNativeTest {
    private lateinit var fixture: File
    private lateinit var originalRoot: File
    private lateinit var destinationRoot: File
    private lateinit var original: File
    private lateinit var recording: LiveTvRecording
    private lateinit var storage: ManagedRecordingStorage
    private lateinit var lease: RecordingDocumentIoLease
    private val destinationId = "app-volume:ABCD-1234"
    private val bytes = ByteArray(180_123) { (it % 251).toByte() }
    private val marker = "33333333-3333-4333-8333-333333333333"
    private fun destination() = File(destinationRoot, recording.id)
    @Before fun setup() {
        fixture = Files.createTempDirectory("nuvio-native-move-").toFile()
        originalRoot = File(fixture, "internal").apply { check(mkdir()) }
        destinationRoot = File(fixture, "external").apply { check(mkdir()) }
        original = File(originalRoot, "rec1").apply { check(mkdir()) }
        recording = LiveTvRecording("rec1", "channel", "Channel", null, "Show", startedAtMs = 1, stopAtMs = 100_001,
            status = RecordingStatus.DONE, durationSec = 100.0, dir = original.path)
        File(original, recording.fileName).writeBytes(bytes)
        File(original, "info.json").writeText(recording.toJson().toString().dropLast(1) + ",\"future\":\"keep unchanged\"}")
        File(original, "recording.edl").writeText("5 15 0\n")
        storage = ManagedRecordingStorage { listOf(RecordingStorageChoice("", "Internal", originalRoot.path, Long.MAX_VALUE),
            RecordingStorageChoice(destinationId, "External", destinationRoot.path, Long.MAX_VALUE)) }
        lease = RecordingDocumentIoLease { true }
    }
    @After fun cleanup() {
        lease.close()
        // Never follow a test link during teardown.
        Files.walk(fixture.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }
    private fun source() = RecordingDocumentNativeSource(storage, recording, lease).also { assertTrue(it.verify()) }
    private fun target(free: Long = Long.MAX_VALUE) = RecordingDocumentNativeDestination(storage, destinationId, recording, lease) { free }
    private fun discard(target: RecordingDocumentNativeDestination) = RecordingDocumentIoLease { true }.use(target::discard)
    private fun originalKept() { assertTrue(original.isDirectory); assertContentEquals(bytes, File(original, recording.fileName).readBytes()) }

    @Test fun metadataLastExclusivePublicationKeepsRawMetadataSidecarsAndExactMediaBeforeSourceRemoval() {
        val source = source(); val target = target()
        val raw = File(original, "info.json").readText()
        val progress = mutableListOf<Long>()
        target.copy(source) { copied, total -> assertEquals(source.totalBytes, total); progress += copied }
        assertFalse(File(destination(), "info.json").exists(), "An incomplete candidate is not a recording")
        assertTrue(target.verify(source)); originalKept()
        assertTrue(target.publish()); assertTrue(target.verify(source))
        assertEquals(raw, File(destination(), "info.json").readText())
        assertEquals("5 15 0\n", File(destination(), "recording.edl").readText())
        assertContentEquals(bytes, File(destination(), recording.fileName).readBytes())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b }); assertEquals(source.totalBytes, progress.last())
        assertTrue(source.delete(target::fastProof)); assertFalse(original.exists())
        assertTrue(target.fastProof())
    }
    @Test fun siblingChangesAndParentMtimesDoNotInvalidateCapturedDirectoryIdentity() {
        val source = source()
        Files.setLastModifiedTime(originalRoot.toPath(), FileTime.fromMillis(originalRoot.lastModified() + 20_000))
        File(originalRoot, "unrelated").writeText("keep")
        assertTrue(source.verify())
        val target = target()
        target.copy(source) { _, _ -> }
        Files.setLastModifiedTime(destinationRoot.toPath(), FileTime.fromMillis(destinationRoot.lastModified() + 20_000))
        File(destinationRoot, "unrelated").writeText("keep too")
        assertTrue(target.verify(source)); assertTrue(target.publish()); assertTrue(target.fastProof())
        assertEquals("keep", File(originalRoot, "unrelated").readText())
    }
    @Test fun recognizedPreviousMoveMarkerIsOwnershipOnlyAndCanBeRemovedWithItsExactSource() {
        File(original, ".move-owner").writeText(marker)
        val source = source(); val target = target()
        assertFalse(source.files.any { it.name == ".move-owner" }); assertFalse(source.hashes.containsKey(".move-owner"))
        target.copy(source) { _, _ -> }; assertTrue(target.publish()); assertTrue(target.verify(source))
        assertNotEquals(marker, File(destination(), ".move-owner").readText())
        assertTrue(source.delete(target::fastProof)); assertFalse(original.exists())
    }
    @Test fun changedOrMalformedLegacyMarkerNeverBecomesMediaOrSourceDeletionAuthority() {
        File(original, ".move-owner").writeText("not a recognized token")
        assertFailsWith<IllegalStateException> { RecordingDocumentNativeSource(storage, recording, lease) }
        File(original, ".move-owner").writeText(marker)
        val source = source()
        val time = File(original, ".move-owner").lastModified()
        File(original, ".move-owner").writeText("44444444-4444-4444-8444-444444444444")
        File(original, ".move-owner").setLastModified(time)
        assertFalse(source.verify()); assertFalse(source.delete { true }); originalKept()
    }
    @Test fun preexistingFinalDirectoryOrDanglingLinkIsNeverReplaced() {
        val held = destination().apply { check(mkdir()) }
        val sentinel = File(held, "keep").apply { writeText("another owner") }
        assertFailsWith<IllegalStateException> { target() }
        assertEquals("another owner", sentinel.readText()); originalKept()
        sentinel.delete(); held.delete()
        val missing = File(fixture, "not-created")
        Files.createSymbolicLink(held.toPath(), missing.toPath())
        assertFailsWith<IllegalStateException> { target() }
        assertTrue(Files.isSymbolicLink(held.toPath())); assertFalse(missing.exists()); originalKept()
    }
    @Test fun unexpectedInfoAtPublicationCannotBeOverwrittenOrClaimedByCleanup() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }
        val foreign = File(destination(), "info.json").apply { writeText("foreign metadata") }
        assertFailsWith<IllegalStateException> { target.publish() }
        discard(target)
        assertEquals("foreign metadata", foreign.readText()); originalKept()
    }
    @Test fun fullReadbackRejectsSameLengthMediaCorruptionEvenWithRestoredTimestamp() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }; assertTrue(target.publish()); assertTrue(target.verify(source))
        val media = File(destination(), recording.fileName)
        val time = media.lastModified(); media.writeBytes(bytes.copyOf().also { it[99]++ }); media.setLastModified(time)
        assertFalse(target.verify(source)); originalKept()
        discard(target)
        assertFalse(destination().exists(), "No recorder CAS accepted this private candidate; cancellation cleanup needs no media rehash")
        originalKept()
    }
    @Test fun replacedRawMetadataIsDetectedAndConservativelyRetained() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }; assertTrue(target.publish())
        val info = File(destination(), "info.json")
        val time = info.lastModified()
        val replacement = info.readText().replace("keep unchanged", "lost unchanged")
        assertEquals(info.length(), replacement.encodeToByteArray().size.toLong())
        info.writeText(replacement); info.setLastModified(time)
        assertFalse(target.fastProof()); assertFalse(target.verify(source))
        discard(target); assertEquals(replacement, info.readText()); originalKept()
    }
    @Test fun unknownNewFilesPreventAllCandidateDiscard() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }
        val unknown = File(destination(), "unknown.txt").apply { writeText("not transaction-owned") }
        discard(target)
        assertEquals("not transaction-owned", unknown.readText())
        assertTrue(File(destination(), recording.fileName).exists()); originalKept()
    }
    @Test fun cancelledCopyClosesActualStreamsAndFreshCleanupCanRemoveItsFullyAccountedPrefix() {
        val source = source(); val target = target()
        var cancelled = false
        assertFailsWith<CancellationException> {
            target.copy(source) { copied, _ -> if (copied > File(original, "info.json").length()) {
                cancelled = true; lease.close(); throw CancellationException("Fixture cancel after completed write")
            } }
        }
        assertTrue(cancelled); discard(target)
        assertFalse(destination().exists()); originalKept()
    }
    @Test fun cancelledAfterCopyUsesFreshCleanupLeaseRatherThanTheRetiredMainLease() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }; lease.close()
        discard(target)
        assertFalse(destination().exists()); originalKept()
    }
    @Test fun replacedDestinationDirectoryCannotBeDiscardedUsingTheOldToken() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }
        val retired = File(destinationRoot, "retired")
        Files.move(destination().toPath(), retired.toPath()); check(destination().mkdir())
        val foreign = File(destination(), "keep").apply { writeText("different namespace") }
        discard(target)
        assertEquals("different namespace", foreign.readText()); assertTrue(File(retired, recording.fileName).exists()); originalKept()
    }
    @Test fun replacedOwnerTokenLosesCleanupAuthorityOverEvenItsPreviouslyCreatedFiles() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }
        File(destination(), ".move-owner").writeText(marker)
        discard(target)
        assertEquals(marker, File(destination(), ".move-owner").readText())
        assertTrue(File(destination(), recording.fileName).exists()); originalKept()
    }
    @Test fun sourceInventoryOrContentChangeAtDeleteAdmissionPreservesItsMedia() {
        val source = source()
        File(original, "unknown.txt").writeText("new data")
        assertFalse(source.delete { true }); originalKept()
        File(original, "unknown.txt").delete()
        assertFalse(source.delete {
            File(original, recording.fileName).writeBytes(bytes.copyOf().also { it[0]++ }); true
        })
        assertTrue(File(original, recording.fileName).exists()); assertTrue(File(original, "info.json").exists())
    }
    @Test fun noFollowSourceAndExclusiveOutputCannotReadOrTruncateLinkedForeignFiles() {
        val foreign = File(fixture, "outside.ts").apply { writeText("foreign bytes") }
        val media = File(original, recording.fileName)
        Files.delete(media.toPath()); Files.createSymbolicLink(media.toPath(), foreign.toPath())
        assertFailsWith<IllegalStateException> { RecordingDocumentNativeSource(storage, recording, lease) }
        assertFails { MoveNativeFiles.output(foreign, lease) }
        val link = File(fixture, "output-link")
        Files.createSymbolicLink(link.toPath(), foreign.toPath())
        assertFails { MoveNativeFiles.output(link, lease) }
        assertEquals("foreign bytes", foreign.readText()); assertTrue(Files.isSymbolicLink(link.toPath()))
    }
    @Test fun lowSpaceKeepsSourceAndDiscardsOnlyTheKnownEmptyCandidate() {
        val source = source(); val target = target(free = 0)
        assertFailsWith<IllegalStateException> { target.copy(source) { _, _ -> } }
        discard(target)
        assertFalse(destination().exists()); originalKept()
    }
    @Test fun removedDestinationRootIsNotRecreatedByCleanupOrFastProof() {
        val source = source(); val target = target()
        target.copy(source) { _, _ -> }
        val retired = File(fixture, "detached-volume")
        Files.move(destinationRoot.toPath(), retired.toPath())
        assertFalse(target.fastProof()); discard(target)
        assertFalse(destinationRoot.exists())
        assertTrue(File(retired, "rec1/recording.ts").exists()); originalKept()
    }

}
