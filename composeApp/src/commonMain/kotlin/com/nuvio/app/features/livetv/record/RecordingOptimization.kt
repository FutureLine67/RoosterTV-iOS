package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.livetv.data.parseObject
import com.nuvio.app.features.livetv.model.LiveTvLoadReport
import com.nuvio.app.features.livetv.model.LiveTvClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class RecordingOptimizationState(val phase: String, val progress: Int = 0, val message: String? = null) {
    val pending: Boolean get() = phase == "PENDING" || phase == "CONVERTING"
}

/** A persistent, per-recording marker. Old recordings are never silently added to the queue. */
internal object RecordingOptimizationMarker {
    const val FILE = "hevc.json"
    fun decode(raw: String?): RecordingOptimizationState? = runCatching {
        if (raw == null || raw.length > 4096) return null
        val o = parseObject(raw)
        val phase = o.optString("phase")
        if (phase !in setOf("PENDING", "CONVERTING", "DONE", "SKIPPED", "CANCELLED", "FAILED")) return null
        RecordingOptimizationState(if (phase == "CONVERTING") "PENDING" else phase, message = o.optString("message").takeIf(String::isNotBlank))
    }.getOrNull()
    fun encode(state: RecordingOptimizationState): String = buildJsonObject {
        put("version", 1); put("phase", state.phase); state.message?.let { put("message", it.take(1000)) }
    }.toString()
}

/** collectLatest cancels the encoder before another idle interval can start work. */
internal fun launchRecordingOptimizationWorker(scope: CoroutineScope, idle: Flow<Boolean>, paused: suspend () -> Unit = {}, work: suspend () -> Unit): Job =
    scope.launch { idle.collectLatest { ready -> if (ready) { delay(2_000); work() } else paused() } }

/** One local conversion at a time, before the existing SMB upload pipeline. */
internal object RecordingOptimization {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<Map<String, RecordingOptimizationState>>(emptyMap())
    val state: StateFlow<Map<String, RecordingOptimizationState>> = _state.asStateFlow()
    private val wake = MutableStateFlow(0L)
    private val launching = MutableStateFlow(0L)
    private val lock = SynchronizedObject()
    private var started = false
    @kotlin.concurrent.Volatile private var active: Job? = null
    @kotlin.concurrent.Volatile private var activeId: String? = null
    val busy: Boolean get() = activeId != null

    fun start() {
        synchronized(lock) { if (started) return; started = true }
        val idle = combine(LiveTvPreferences.settings, VideoPlaying.open, LiveTvRecorder.writerCount, RecordingOptimizationPlatform.foreground) { settings, playing, writers, foreground ->
            settings.recordingOptimization == "HEVC" && playing == 0 && writers == 0 && foreground
        }
        launchRecordingOptimizationWorker(scope, combine(idle, wake, launching) { ready, _, opening -> ready && opening == 0L }, paused = { NetworkUploads.kick(force = true) }) {
            while (true) {
                if (!canRun()) break
                val rec = LiveTvRecorder.recordings.value.firstOrNull { pending(it) } ?: break
                // The same lock protects conversion, metadata publication and the network publisher.
                RecordingCommercialDetection.beginMediaOpen()
                try {
                RecordingCommercialDetection.awaitClosure()
                NetworkUploads.withStorageLock {
                    if (!canRun() || !pending(rec)) return@withStorageLock
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            set(rec, RecordingOptimizationState("CONVERTING"))
                            RecordingPlatform.keepAlive(true)
                            val result = RecordingOptimizationPlatform.convert(rec) { progress ->
                                _state.update { it + (rec.id to RecordingOptimizationState("CONVERTING", progress.coerceIn(0, 99))) }
                            }
                            set(rec, result)
                            LiveTvLoadReport.add("Recording \"${rec.title}\": HEVC ${result.message ?: result.phase.lowercase()}")
                        } catch (cancelled: CancellationException) {
                            val published = LiveTvRecorder.recordings.value.firstOrNull { it.id == rec.id && it.dir == rec.dir }?.let { it.fileName != rec.fileName } == true
                            if (published) set(rec, RecordingOptimizationState("DONE", 100, "Converted to HEVC"))
                            else if (_state.value[rec.id]?.phase != "CANCELLED") set(rec, RecordingOptimizationState("PENDING", message = "Waiting until playback and recording are idle"))
                            throw cancelled
                        } catch (failure: Exception) {
                            set(rec, RecordingOptimizationState("FAILED", message = "Conversion could not finish; the saved recording was kept"))
                            LiveTvLoadReport.add("Recording \"${rec.title}\": HEVC conversion failed (${failure::class.simpleName ?: "conversion error"}); saved recording kept")
                        }
                    }
                    synchronized(lock) {
                        activeId = rec.id; active = job
                        if (_state.value[rec.id]?.phase == "CANCELLED") job.cancel() else job.start()
                    }
                    try { job.join() } finally { withContext(NonCancellable) { job.cancelAndJoin() }; active = null; activeId = null; LiveTvRecorder.stopServiceIfIdle() }
                }
                } finally { RecordingCommercialDetection.endMediaOpen() }
            }
            NetworkUploads.kick(force = true)
        }
    }

    internal fun canRun(): Boolean = LiveTvPreferences.currentSettings().recordingOptimization == "HEVC" &&
        launching.value == 0L && VideoPlaying.open.value == 0 && !LiveTvRecorder.anyRecording() && LiveTvRecorder.writerCount.value == 0 &&
        !RecordingMoves.busy && RecordingOptimizationPlatform.foreground.value

    /** Protects a URL already handed to the player before its screen enters composition. */
    fun playbackOpening() {
        RecordingMoves.cancel()
        val stamp = LiveTvClock.nowMs().coerceAtLeast(1L)
        launching.value = stamp
        scope.launch { delay(10_000); if (launching.value == stamp) launching.value = 0L }
    }

    fun restore(recordings: List<LiveTvRecording>) {
        val recovered = recordings.mapNotNull { rec ->
            RecordingOptimizationMarker.decode(RecordingPlatform.readText("${rec.dir}/${RecordingOptimizationMarker.FILE}"))?.let { rec.id to it }
        }.toMap()
        _state.update { recovered + it }
        start()
        wake.update { it + 1 }
    }

    fun finished(rec: LiveTvRecording) {
        if (rec.status == RecordingStatus.DONE && LiveTvPreferences.currentSettings().recordingOptimization == "HEVC" && !NetworkLibrary.isNetwork(rec)) {
            set(rec, RecordingOptimizationState("PENDING", message = "Waiting until playback and recording are idle"))
        }
        start()
        wake.update { it + 1 }
    }

    fun pending(rec: LiveTvRecording): Boolean = rec.status == RecordingStatus.DONE &&
        !NetworkLibrary.isNetwork(rec) && _state.value[rec.id]?.pending == true &&
        LiveTvRecorder.recordings.value.any { it.id == rec.id && it.dir == rec.dir &&
            it.startedAtMs == rec.startedAtMs && it.fileName == rec.fileName }

    fun holdsUpload(rec: LiveTvRecording): Boolean = LiveTvPreferences.currentSettings().recordingOptimization == "HEVC" && pending(rec)

    fun retry(rec: LiveTvRecording) {
        if (rec.status != RecordingStatus.DONE || NetworkLibrary.isNetwork(rec)) return
        set(rec, RecordingOptimizationState("PENDING", message = "Waiting until playback and recording are idle"))
        start(); wake.update { it + 1 }
    }

    fun cancel(id: String) {
        LiveTvRecorder.recordings.value.firstOrNull { it.id == id }?.let { set(it, RecordingOptimizationState("CANCELLED", message = "Conversion cancelled; the original recording was kept")) }
        synchronized(lock) { if (activeId == id) active?.cancel() }
        NetworkUploads.kick(force = true)
    }

    suspend fun cancelAndJoin(id: String) {
        cancel(id)
        val job = synchronized(lock) { active.takeIf { activeId == id } }
        job?.cancelAndJoin()
    }

    fun forget(id: String) { _state.update { it - id } }

    private fun set(rec: LiveTvRecording, state: RecordingOptimizationState) {
        // A failed marker write is terminal in this run; it must never block a valid recording's upload.
        val stored = runCatching { RecordingPlatform.writeText("${rec.dir}/${RecordingOptimizationMarker.FILE}", RecordingOptimizationMarker.encode(state)) }.isSuccess
        _state.update { it + (rec.id to if (stored) state else RecordingOptimizationState("FAILED", message = "Could not save conversion status")) }
    }
}

internal expect object RecordingOptimizationPlatform {
    val foreground: StateFlow<Boolean>
    fun unavailableReason(): String?
    suspend fun convert(recording: LiveTvRecording, progress: (Int) -> Unit): RecordingOptimizationState
}
