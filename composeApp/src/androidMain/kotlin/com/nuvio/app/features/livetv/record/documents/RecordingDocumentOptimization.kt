package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingOptimization
import com.nuvio.app.features.livetv.record.RecordingOptimizationState
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.record.optimize.AndroidHevcOptimizer
import com.nuvio.app.features.livetv.record.optimize.HevcConversionResult
import com.nuvio.app.features.livetv.record.optimize.HevcOptimizationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The ordinary file converter keeps its existing path. Document handles never become File URIs. */
internal object RecordingDocumentOptimization {
    suspend fun convertIfDocument(recording: LiveTvRecording, progress: (Int) -> Unit): RecordingOptimizationState? {
        if (!documentAttempt(recording.dir)) return null
        if (RecordingDocumentIds.location(recording.dir) == null)
            return skipped("The recording location is incomplete; the original recording was kept")
        return withContext(Dispatchers.IO) {
            val context = RecordingPlatform.context()
                ?: return@withContext skipped("Recording conversion is not ready on this device")
            val job = currentCoroutineContext()[Job]
            fun current() = job?.isActive == true && RecordingOptimization.canRun()
            try {
                val optimizer = AndroidHevcOptimizer(context)
                val cache = context.cacheDir.canonicalFile
                val access = RecordingDocumentsAndroid.optimizationAccess(context, recording, ::current)
                RecordingDocumentHevcConversion(
                    encoder = object : RecordingDocumentHevcEncoder {
                        override fun unavailableReason() = optimizer.unavailableReason()
                        override suspend fun convert(input: File, output: File, progress: (Int) -> Unit) =
                            optimizer.convert(input, output, progress)
                    },
                    internalFreeBytes = { cache.usableSpace.takeIf { it > 0 } },
                    openWork = { RecordingDocumentHevcWork.open(cache) },
                ).convert(access, progress, ::current)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (denied: RecordingDocumentException) {
                skipped(when (denied.reason) {
                    RecordingDocumentDenial.NO_SPACE, RecordingDocumentDenial.UNKNOWN_CAPACITY ->
                        "Not enough verified temporary space; the original recording was kept"
                    RecordingDocumentDenial.RECONNECT -> "Reconnect the recording folder before converting"
                    else -> "The recording folder is not ready for conversion; the original recording was kept"
                })
            }
        }
    }

    internal fun documentAttempt(location: String) = location.startsWith("doc-recording:") || location.startsWith("doc-pending:")
}

internal interface RecordingDocumentHevcEncoder {
    fun unavailableReason(): String?
    suspend fun convert(input: File, output: File, progress: (Int) -> Unit): HevcConversionResult
}

/** One injected orchestration path is used by both Android and hardware-independent host cases.
 * Its caller already owns the storage mutex and an awaited media-open reservation. */
internal class RecordingDocumentHevcConversion(
    private val encoder: RecordingDocumentHevcEncoder,
    private val internalFreeBytes: () -> Long?,
    private val openWork: () -> RecordingDocumentHevcWork,
) {
    suspend fun convert(access: RecordingDocumentOptimizationAccess, progress: (Int) -> Unit,
        allowed: () -> Boolean): RecordingOptimizationState = access.use {
        // Ownership begins before dispatch: a cancelled caller can reject withContext
        // without entering its body, but must still close the acquired access.
        withContext(Dispatchers.IO) {
            fun current() = allowed() && access.isCurrent()
            currentCoroutineContext().ensureActive()
            if (!current()) throw CancellationException("Recording conversion admission changed")
            if (access.inputExtension !in setOf("ts", "mp4"))
                return@withContext skipped("This recording format cannot be converted safely")
            encoder.unavailableReason()?.let { return@withContext skipped(it) }
            val sourceBytes = access.sourceBytes
            if (!RecordingDocumentAdmission.conversionBudget(sourceBytes, internalFreeBytes(), access.destinationFreeBytes(), RESERVE))
                return@withContext skipped("Not enough verified temporary space; the original recording was kept")
            coroutineScope {
                val owner = currentCoroutineContext()[Job]
                // Permission revocation also cancels an in-flight native transformer/body read;
                // its own finally must finish before local inputs are eligible for cleanup.
                val monitor = launch {
                    while (isActive) {
                        if (!current()) { owner?.cancel(CancellationException("Recording conversion admission changed")); break }
                        delay(250)
                    }
                }
                try {
                    fun checkCurrent() {
                        if (owner?.isActive != true || !current()) throw CancellationException("Recording conversion admission changed")
                    }
                    openWork().use { work ->
                        checkCurrent()
                        val input = work.input(access.inputExtension)
                        val output = work.output
                        progress(0)
                        access.stageInput(input) { done, total ->
                            checkCurrent(); progress(portion(done, total, 0, 15))
                        }
                        checkCurrent()
                        work.requireInput(input, sourceBytes)
                        // Recheck measured capacity after staging; sourceBytes is now already
                        // occupied internally, so the remaining output + reserve must still fit.
                        val remaining = internalFreeBytes()
                        if (remaining == null || sourceBytes > Long.MAX_VALUE - RESERVE || remaining < sourceBytes + RESERVE)
                            return@coroutineScope skipped("Temporary space changed; the original recording was kept")
                        when (val result = encoder.convert(input, output) { value ->
                            checkCurrent(); progress(15 + value.coerceIn(0, 100) * 75 / 100)
                        }) {
                            is HevcConversionResult.Skipped -> skipped(result.reason)
                            is HevcConversionResult.Ready -> {
                                checkCurrent()
                                work.requireInput(input, sourceBytes)
                                if (!work.validOutput(result.bytes) || !HevcOptimizationPolicy.worthwhile(sourceBytes, result.bytes))
                                    return@coroutineScope skipped("HEVC did not produce a verified smaller file; the original recording was kept")
                                access.publishOutput(output) { done, total ->
                                    checkCurrent(); progress(portion(done, total, 90, 99))
                                }
                            }
                        }
                    }
                } finally { withContext(NonCancellable) { monitor.cancelAndJoin() } }
            }
        }
    }

    private fun portion(done: Long, total: Long, from: Int, to: Int): Int = if (total <= 0) from
        else from + ((done.coerceIn(0, total).toDouble() / total) * (to - from)).toInt()

    companion object { const val RESERVE = 256L * 1024 * 1024 }
}

private fun skipped(reason: String) = RecordingOptimizationState("SKIPPED", message = reason)
