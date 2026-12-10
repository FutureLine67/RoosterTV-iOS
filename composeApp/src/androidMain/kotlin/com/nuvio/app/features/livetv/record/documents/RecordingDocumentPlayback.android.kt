package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState

internal actual object RecordingDocumentPlayback {
    private val external by lazy { RecordingExternalPlaybackCommand() }
    actual fun externalOwner(): RecordingExternalPlaybackCommand? = external
    private val sessions = ConcurrentHashMap<String, Handle>()
    private val reads = Semaphore(2) // released after real IO retirement, not prompt UI close
    private val reading = ConcurrentHashMap<String, AtomicInteger>()
    private val owners = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    actual fun owns(url: String): Boolean = sessions[url]?.isCurrent() == true
    actual fun handle(url: String): RecordingDocumentPlaybackHandle? = sessions[url]?.takeIf { it.isCurrent() }
    actual fun protects(location: String): Boolean = (reading[location]?.get() ?: 0) > 0
    actual fun releasePlayer(url: String) { sessions[url]?.releasePlayer() }

    @OptIn(InternalCoroutinesApi::class)
    actual suspend fun prepare(recording: LiveTvRecording, current: () -> Boolean): RecordingDocumentPlaybackHandle? {
        if (!recording.dir.startsWith("doc-")) return null
        if (RecordingDocumentIds.location(recording.dir) == null)
            throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
        val context = RecordingPlatform.context() ?: throw RecordingDocumentException(RecordingDocumentDenial.UNREGISTERED)
        val command = currentCoroutineContext()
        val profile = LiveTvPreferences.activeProfile.value
        val generation = LiveTvPreferences.activeProfileGeneration
        val account = ProfileRepository.state.value.activeProfile?.let { it.userId to it.id }
        val authenticatedUser = (AuthRepository.state.value as? AuthState.Authenticated)?.userId
        val mode = AtomicInteger(PREPARED)
        fun durableCurrent(): Boolean = profile > 0 &&
            (AuthRepository.state.value as? AuthState.Authenticated)?.userId == authenticatedUser &&
            LiveTvPreferences.activeProfile.value == profile &&
            ProfileRepository.activeProfileId == profile && LiveTvPreferences.activeProfileGeneration == generation &&
            ProfileRepository.state.value.activeProfile?.let { it.userId to it.id } == account &&
            LiveTvRecorder.recordings.value.any { it.id == recording.id && it.startedAtMs == recording.startedAtMs &&
                it.dir == recording.dir && it.fileName == recording.fileName && it.status == RecordingStatus.DONE }
        fun admitted() = durableCurrent() && (mode.get() != PREPARED || command.isActive && current())
        if (!admitted()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        RecordingMoves.cancel()
        RecordingOptimization.playbackOpening()
        val backend = RecordingDocumentsAndroid.backend(context)
        var work: RecordingDocumentWorkLease? = null
        var read: RecordingDocumentOwnedRead? = null
        var server: RecordingDocumentRangeServer? = null
        var handle: Handle? = null
        var handedOff = false
        var cancellation: DisposableHandle? = null
        if (!reads.tryAcquire()) throw RecordingDocumentException(RecordingDocumentDenial.BUSY)
        val count = checkNotNull(reading.compute(recording.dir) { _, prior -> (prior ?: AtomicInteger()).also { it.incrementAndGet() } })
        fun retired() {
            reading.compute(recording.dir) { _, live ->
                check(live === count)
                if (count.decrementAndGet() == 0) null else count
            }
            reads.release()
        }
        VideoPlaying.opened()
        try {
            withContext(Dispatchers.Default) {
                val root = backend.root(backend.entry(recording.dir).rootId)
                work = backend.begin(root, ::admitted)
                val held = checkNotNull(work)
                cancellation = command[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                    if (it != null) held.io.close() // reservation stays until actual worker retirement
                }
                checkNotNull(work).awaitReady() // C1 join before the non-reentrant storage mutex
                NetworkUploads.withStorageLock {
                    withContext(backend.io) {
                        val lease = checkNotNull(work)
                        val before = backend.entry(recording.dir)
                        val marker = RecordingRetention.playback(recording)
                        val saved = runCatching {
                            val after = backend.writeText(before, RecordingRetention.PLAYBACK_FILE, marker, null, lease.io, ::admitted)
                            backend.readText(after, RecordingRetention.PLAYBACK_FILE, lease.io) == marker
                        }.getOrDefault(false)
                        val days = RecordingRetention.effectiveDays(LiveTvPreferences.currentSettings().recordingKeepDays,
                            (LiveTvPreferences.rawDevice.value[RecordingRetention.CONFIRMED_DAYS_KEY] as? com.nuvio.app.features.livetv.data.PrefValue.Int)?.value)
                        if (!saved && days > 0) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
                        read = RecordingDocumentOwnedRead.prepared(backend, recording, lease, ::admitted, ::retired)
                        server = RecordingDocumentRangeServer.start(checkNotNull(read))
                    }
                }
            }
            command.ensureActive()
            if (!admitted()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            val result = Handle(context, checkNotNull(server), mode, ::durableCurrent,
                { command.isActive && current() })
            handle = result
            check(sessions.putIfAbsent(result.url, result) == null)
            // A pure-memory recorder hook records URL/id/start/dir for existing progress/C1 readers.
            LiveTvRecorder.registerDocumentPlayback(recording, result.url)
            result.observe()
            handedOff = true
            return result
        } finally {
            cancellation?.dispose() // adoption has its own durable owner, not the completed command Job
            if (!handedOff) {
                if (handle != null) handle?.close()
                else if (server != null) server?.close()
                else if (read != null) read?.close()
                else { work?.close(); VideoPlaying.closed(); retired() }
            }
        }
    }
    private class Handle(private val context: android.content.Context,
        private val server: RecordingDocumentRangeServer, private val mode: AtomicInteger,
        private val durableCurrent: () -> Boolean, private val commandCurrent: () -> Boolean,
    ) : RecordingDocumentPlaybackHandle {
        override val url get() = server.url
        override val sessionId get() = server.sessionId
        override val title get() = server.title
        private val closed = AtomicBoolean(false)
        private var observer: Job? = null
        fun observe() {
            val preparedAt = android.os.SystemClock.elapsedRealtime()
            observer = owners.launch {
                while (isActive && isCurrent() && (mode.get() != PREPARED ||
                        android.os.SystemClock.elapsedRealtime() - preparedAt < 10_000)) delay(500)
                close()
            }
        }
        override fun isCurrent() = !closed.get() && durableCurrent() && server.isCurrent() &&
            (mode.get() != PREPARED || commandCurrent())
        override fun adoptPlayer(): Boolean {
            if (!isCurrent() || !commandCurrent() || !mode.compareAndSet(PREPARED, PLAYER)) return false
            if (!durableCurrent()) { close(); return false }
            return true
        }
        override suspend fun startExternal(): Boolean {
            if (!isCurrent()) { close(); return false }
            val prior = mode.get()
            if (prior == EXTERNAL) return true
            if (prior !in setOf(PREPARED, PLAYER) || !mode.compareAndSet(prior, EXTERNAL_PENDING)) return false
            var acknowledged = false
            try {
                acknowledged = RecordingDocumentPlaybackService.start(context, this) && isCurrent()
                if (acknowledged) mode.set(EXTERNAL)
                return acknowledged
            } finally { if (!acknowledged) close() }
        }
        override fun stopExternal() { RecordingDocumentPlaybackService.stop(context, this); close() }
        fun releasePlayer() { if (mode.get() in setOf(PREPARED, PLAYER)) close() }
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            sessions.remove(url, this)
            observer?.cancel()
            server.close() // prompt; the server retires real IO before read.close releases work
            if (mode.get() in setOf(EXTERNAL_PENDING, EXTERNAL)) RecordingDocumentPlaybackService.stop(context, this)
        }
    }
    private const val PREPARED = 0
    private const val PLAYER = 1
    private const val EXTERNAL_PENDING = 2
    private const val EXTERNAL = 3
}
