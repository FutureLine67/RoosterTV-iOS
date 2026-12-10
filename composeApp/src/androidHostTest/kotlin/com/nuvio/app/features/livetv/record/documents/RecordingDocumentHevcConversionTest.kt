package com.nuvio.app.features.livetv.record.documents

import android.app.Application
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingOptimizationState
import com.nuvio.app.features.livetv.record.RecordingStatus
import com.nuvio.app.features.livetv.record.optimize.HevcConversionResult
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingDocumentHevcConversionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy { temporary.newFolder("private-cache") }
    private val workCount = AtomicInteger()
    private val encoderCount = AtomicInteger()
    private val room = RecordingDocumentHevcConversion.RESERVE + 1000

    private class Access(
        override val sourceBytes: Long = 100,
        override val inputExtension: String = "ts",
        val destinationRoom: Long? = RecordingDocumentHevcConversion.RESERVE + 1000,
    ) : RecordingDocumentOptimizationAccess {
        override val recording = LiveTvRecording("rec-one", "channel", "Channel", null, "Saved program",
            startedAtMs = 1, stopAtMs = 1001, status = RecordingStatus.DONE, durationSec = 1.0,
            sizeBytes = sourceBytes, dir = "doc-recording:00000000-0000-0000-0000-000000000001:00000000-0000-0000-0000-000000000002")
        val admitted = AtomicBoolean(true)
        var staged = 0
        var published = 0
        var closed = 0
        var output: ByteArray? = null
        var afterStage: () -> Unit = {}
        var publicationError: Throwable? = null
        override fun destinationFreeBytes() = destinationRoom
        override fun isCurrent() = admitted.get()
        override suspend fun stageInput(destination: File, progress: (Long, Long) -> Unit) {
            staged++
            destination.writeBytes(ByteArray(sourceBytes.toInt()) { 7 })
            progress(sourceBytes, sourceBytes)
            afterStage()
        }
        override suspend fun publishOutput(output: File, progress: (Long, Long) -> Unit): RecordingOptimizationState {
            published++
            publicationError?.let { throw it }
            this.output = output.readBytes()
            progress(output.length(), output.length())
            return RecordingOptimizationState("DONE", 100, "Converted to HEVC")
        }
        override fun close() { closed++ }
    }

    private fun conversion(free: () -> Long? = { room }, unavailable: String? = null,
        transform: suspend (File, File, (Int) -> Unit) -> HevcConversionResult = { _, output, progress ->
            output.writeBytes(ByteArray(80) { 3 }); progress(100); HevcConversionResult.Ready(80, 1000, "test-hardware-boundary")
        }): RecordingDocumentHevcConversion = RecordingDocumentHevcConversion(
        object : RecordingDocumentHevcEncoder {
            override fun unavailableReason() = unavailable
            override suspend fun convert(input: File, output: File, progress: (Int) -> Unit): HevcConversionResult {
                encoderCount.incrementAndGet()
                return transform(input, output, progress)
            }
        }, free, { workCount.incrementAndGet(); RecordingDocumentHevcWork.open(root) },
    )

    private fun assertRetired(access: Access) {
        assertEquals(1, access.closed)
        val parent = File(root, "recording-hevc-staging")
        assertTrue(!parent.exists() || parent.listFiles().orEmpty().isEmpty(), "No owned native workspace remains")
    }

    @Test fun unknownInsufficientOrOverflowingBudgetsSkipBeforeOpeningNativeWorkOrReadingSource() = runBlocking {
        data class Budget(val bytes: Long = 100, val internal: Long? = room, val destination: Long? = room)
        for (budget in listOf(Budget(bytes = 0), Budget(bytes = Long.MAX_VALUE), Budget(internal = null),
            Budget(destination = null), Budget(internal = 1), Budget(destination = 1))) {
            val access = Access(budget.bytes, destinationRoom = budget.destination)
            assertEquals("SKIPPED", conversion(free = { budget.internal }).convert(access, {}) { true }.phase)
            assertEquals(0, access.staged); assertEquals(0, access.published); assertRetired(access)
        }
        assertEquals(0, workCount.get()); assertEquals(0, encoderCount.get())
    }

    @Test fun unsupportedLayoutOrActualEncoderUnavailableSkipsWithoutNativeStaging() = runBlocking {
        for ((access, encoder) in listOf(Access(inputExtension = "mkv") to conversion(),
            Access() to conversion(unavailable = "No hardware HEVC encoder"))) {
            assertEquals("SKIPPED", encoder.convert(access, {}) { true }.phase)
            assertEquals(0, access.staged); assertEquals(0, access.published); assertRetired(access)
        }
        assertEquals(0, workCount.get()); assertEquals(0, encoderCount.get())
    }

    @Test fun capacityLossAfterStagingDoesNotStartEncoderOrPublish() = runBlocking {
        val reads = AtomicInteger()
        val access = Access()
        assertEquals("SKIPPED", conversion(free = { if (reads.incrementAndGet() == 1) room else 1 }).convert(access, {}) { true }.phase)
        assertEquals(1, access.staged); assertEquals(0, encoderCount.get()); assertEquals(0, access.published)
        assertRetired(access)
    }

    @Test fun skippedMissingEmptyMismatchedOrNotSmallerOutputsNeverPublishAndRetireStaging() = runBlocking {
        for (mode in 0..4) {
            val access = Access()
            val result = conversion { _, output, _ ->
                when (mode) {
                    0 -> HevcConversionResult.Skipped("Feature preservation refused")
                    1 -> HevcConversionResult.Ready(80, 1000, "test")
                    2 -> { output.writeBytes(byteArrayOf()); HevcConversionResult.Ready(0, 1000, "test") }
                    3 -> { output.writeBytes(ByteArray(70)); HevcConversionResult.Ready(80, 1000, "test") }
                    else -> { output.writeBytes(ByteArray(100)); HevcConversionResult.Ready(100, 1000, "test") }
                }
            }.convert(access, {}) { true }
            assertEquals("SKIPPED", result.phase); assertEquals(0, access.published); assertRetired(access)
        }
    }

    @Test fun sourceRevokedAfterStageCannotReachTheEncoderOrPublication() = runBlocking {
        val access = Access().apply { afterStage = { admitted.set(false) } }
        assertFailsWith<CancellationException> { conversion().convert(access, {}) { true } }
        assertEquals(0, encoderCount.get()); assertEquals(0, access.published); assertRetired(access)
    }

    @Test fun alreadyCancelledCallerStillClosesAcquiredAccessBeforeDispatchCanReject() = runBlocking {
        val access = Access()
        val converter = conversion()
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext()[Job]!!.cancel()
            assertFailsWith<CancellationException> { converter.convert(access, {}) { true } }
        }
        task.join()
        assertEquals(0, access.staged); assertEquals(0, access.published)
        assertEquals(0, workCount.get()); assertEquals(0, encoderCount.get()); assertRetired(access)
    }

    @Test fun cancellationWaitsForNativeRetirementBeforeClosingInputOrAccess() = runBlocking {
        val access = Access()
        val started = CompletableDeferred<File>()
        val retiring = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val converter = conversion { input, _, _ ->
            started.complete(input)
            try { awaitCancellation() }
            finally { withContext(NonCancellable) { retiring.complete(Unit); release.await() } }
        }
        val task = async { converter.convert(access, {}) { true } }
        try {
            val input = withTimeout(3000) { started.await() }
            task.cancel()
            withTimeout(3000) { retiring.await() }
            assertTrue(input.isFile); assertEquals(0, access.closed); assertFalse(task.isCompleted)
            release.complete(Unit)
            withTimeout(3000) { task.join() }
            assertFalse(input.exists()); assertEquals(0, access.published); assertRetired(access)
        } finally { release.complete(Unit); task.cancelAndJoin() }
    }

    @Test fun permissionLossCancelsAnInFlightEncoderWithoutWaitingForAProgressCallback() = runBlocking {
        val access = Access()
        val started = CompletableDeferred<Unit>()
        val allowed = AtomicBoolean(true)
        val converter = conversion { _, _, _ -> started.complete(Unit); awaitCancellation() }
        val task = async { converter.convert(access, {}) { allowed.get() } }
        try {
            withTimeout(3000) { started.await() }; allowed.set(false)
            withTimeout(3000) { task.join() }
            assertTrue(task.isCancelled); assertEquals(0, access.published); assertRetired(access)
        } finally { task.cancelAndJoin() }
    }

    @Test fun publicationFailureClosesAccessAndOnlyRemovesItsOwnedNativeCopies() = runBlocking {
        val original = temporary.newFile("saved-original.ts").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val access = Access().apply { publicationError = IOException("Synthetic provider write failure") }
        assertFailsWith<IOException> { conversion().convert(access, {}) { true } }
        assertContentEquals(byteArrayOf(1, 2, 3), original.readBytes())
        assertEquals(1, access.published); assertRetired(access)
    }

    @Test fun verifiedSmallerOutputIsPublishedOnceAndOnlyPublicationCanReportDone() = runBlocking {
        val access = Access()
        val progress = mutableListOf<Int>()
        val result = conversion().convert(access, { progress += it }) { true }
        assertEquals("DONE", result.phase); assertEquals(100, result.progress)
        assertEquals(1, access.staged); assertEquals(1, access.published)
        assertContentEquals(ByteArray(80) { 3 }, access.output)
        assertTrue(progress.isNotEmpty() && progress.all { it in 0..99 })
        assertRetired(access)
    }

    @Test fun cleanupRejectsForeignDirectoriesAndChangedInputIdentityWithoutWalkingThem() {
        val work = RecordingDocumentHevcWork.open(root)
        val input = work.input("ts").apply { writeBytes(ByteArray(100)) }
        work.requireInput(input, 100)
        assertTrue(input.setLastModified(input.lastModified() + 10_000))
        assertFailsWith<IllegalStateException> { work.requireInput(input, 100) }
        val foreign = File(input.parentFile, "foreign").apply { mkdir() }
        val keep = File(foreign, "keep").apply { writeText("do not delete") }
        assertFailsWith<IllegalStateException> { work.close() }
        assertEquals("do not delete", keep.readText()); assertTrue(input.isFile)
    }

    @Test fun ordinaryFilePathsStayOnTheExistingConverterAndMalformedDocumentAttemptsFailClosed() = runBlocking {
        val rec = Access().recording
        assertNull(RecordingDocumentOptimization.convertIfDocument(rec.copy(dir = "/owned/ordinary-recording"), {}))
        for (invalid in listOf("doc-recording:bad", "doc-pending:bad")) {
            assertTrue(RecordingDocumentOptimization.documentAttempt(invalid))
            assertEquals("SKIPPED", RecordingDocumentOptimization.convertIfDocument(rec.copy(dir = invalid), {})?.phase)
        }
    }
}
