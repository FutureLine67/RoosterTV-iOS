package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileState
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

internal data class RecordingCommercialWorkState(val id: String? = null, val phase: String = "IDLE", val progress: Int = 0,
    val message: String? = null)

internal class RecordingCommercialNewCaptures {
    private data class Grant(val recording: LiveTvRecording, val profile: Int, val ownerKey: String?, val snapshot: Any?)
    private val captures = LinkedHashMap<String, Grant>()
    fun started(recording: LiveTvRecording, profile: Int, enabled: Boolean, ownerKey: String? = null, snapshot: Any? = null) {
        if (enabled && recording.status == RecordingStatus.RECORDING && captures.size < 64)
            captures[recording.id] = Grant(recording, profile, ownerKey, snapshot)
    }
    fun finished(recording: LiveTvRecording, profile: Int, enabled: Boolean, ownerKey: String? = null, snapshot: Any? = null): Int? {
        val grant = captures.remove(recording.id) ?: return null
        val sameOwner = if (grant.ownerKey != null) grant.ownerKey == ownerKey else grant.snapshot === snapshot
        return grant.profile.takeIf { enabled && sameOwner && it == profile && recording.status == RecordingStatus.DONE &&
            grant.recording.startedAtMs == recording.startedAtMs && grant.recording.dir == recording.dir }
    }
    fun clear() { captures.clear() }
    fun remove(id: String) { captures.remove(id) }
}

/** Deliberate authorization exists only in this process. Imported pending metadata is never read. */
internal class RecordingCommercialRequests {
    data class Request(val recording: LiveTvRecording, val profile: Int, val manual: Boolean, val ownerState: Any?)
    private val requests = LinkedHashMap<String, Request>()
    fun add(recording: LiveTvRecording, profile: Int, manual: Boolean, ownerState: Any? = null): Boolean {
        if (recording.status != RecordingStatus.DONE || recording.durationSec <= 0 || !recording.durationSec.isFinite() ||
            RecordingCommercialMetadata.sidecarName(recording.fileName) == null || requests.size >= 64) return false
        requests[recording.id] = Request(recording, profile, manual, ownerState)
        return true
    }
    fun first() = requests.values.firstOrNull()
    fun remove(id: String) { requests.remove(id) }
    fun clear() { requests.clear() }
    fun contains(request: Request) = requests[request.recording.id] === request
    fun remove(request: Request): Boolean {
        if (!contains(request)) return false
        requests.remove(request.recording.id)
        return true
    }
    fun ids(): Set<String> = requests.keys.toSet()
    fun invalidate(profile: Int, detectNew: Boolean, ownerState: Any? = null) {
        requests.entries.removeAll { it.value.profile != profile || (!it.value.manual && !detectNew) ||
            (ownerState != null && it.value.ownerState !== ownerState) }
    }
}

/** No startup catalogue sweep, persistence or background service. A newly finished local recording
 * or a current manual action can queue one scan. Every attempt is foreground/idle/charging only. */
internal object RecordingCommercialDetection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val requests = RecordingCommercialRequests()
    private val authorizedNew = RecordingCommercialNewCaptures()
    private val mutableOptions = MutableStateFlow(RecordingCommercialOptions())
    val options = mutableOptions.asStateFlow()
    private val mutableState = MutableStateFlow(RecordingCommercialWorkState())
    val state = mutableState.asStateFlow()
    private val mutablePending = MutableStateFlow(emptySet<String>())
    val pending = mutablePending.asStateFlow()
    private var worker: Job? = null
    private var active: Job? = null
    private var activeId: String? = null
    private var activeManual = false
    private var mediaOpenings = 0
    val busy: Boolean get() = synchronized(lock) { activeId != null && active?.isCompleted == false }
    fun protects(id: String): Boolean = synchronized(lock) { activeId == id && active?.isCompleted == false }
    private fun detectEnabled(): Boolean = LiveTvPreferences.currentSettings().detectCommercials

    /** Root calls this only from the three fresh phone-private preference choices. */
    fun configure(value: RecordingCommercialOptions) {
        mutableOptions.value = value
        val detect = detectEnabled()
        synchronized(lock) { requests.invalidate(LiveTvPreferences.activeProfile.value, detect, ProfileRepository.state.value); publishQueueLocked() }
        synchronized(lock) { if (!detect) authorizedNew.clear() }
        if (!detect) synchronized(lock) { active.takeUnless { activeManual } }?.cancel()
    }

    /** Called only by the actual new capture path, never loader/sync/backup recovery. */
    fun started(recording: LiveTvRecording) {
        val profile = LiveTvPreferences.activeProfile.value
        if (!detectEnabled() || profile != ProfileRepository.activeProfileId) return
        val snapshot = ProfileRepository.state.value
        if (!snapshot.isLoaded) return
        synchronized(lock) { authorizedNew.started(recording, profile, true, ownerKey(snapshot, profile), snapshot) }
    }
    fun finished(recording: LiveTvRecording) {
        val profile = LiveTvPreferences.activeProfile.value
        val snapshot = ProfileRepository.state.value
        val authorization = synchronized(lock) { authorizedNew.finished(recording, profile, detectEnabled() && snapshot.isLoaded, ownerKey(snapshot, profile), snapshot) } ?: return
        enqueue(recording, manual = false, ownerProfile = authorization, ownerState = snapshot)
    }
    /** Returns a user-visible rejection, or null when the explicit request was accepted. */
    fun request(recording: LiveTvRecording, ownerProfile: Int, ownerState: Any): String? =
        enqueue(recording, manual = true, ownerProfile = ownerProfile, ownerState = ownerState)

    private fun ownerKey(state: ProfileState, profile: Int): String? = state.activeProfile?.takeIf {
        state.isLoaded && it.profileIndex == profile && it.userId.isNotBlank() && it.id.isNotBlank()
    }?.let { "${it.userId.length}:${it.userId}${it.id.length}:${it.id}" }

    private fun enqueue(recording: LiveTvRecording, manual: Boolean, ownerProfile: Int, ownerState: Any): String? {
        if (!RecordingCommercialPlatform.available()) return "Commercial detection is unavailable on this device"
        if (NetworkLibrary.isNetwork(recording) || recording.status != RecordingStatus.DONE)
            return "Choose a finished recording saved on this device"
        val profile = ownerProfile
        if (profile != LiveTvPreferences.activeProfile.value || profile != ProfileRepository.activeProfileId ||
            !ProfileRepository.state.value.isLoaded || ProfileRepository.state.value !== ownerState)
            return "The active profile changed"
        synchronized(lock) {
            if (!requests.add(recording, profile, manual, ownerState)) return "This recording cannot be checked for commercials"
            publishQueueLocked()
            if (worker?.isCompleted != false) startWorkerLocked()
        }
        return null
    }

    fun cancel(id: String? = null) {
        synchronized(lock) {
            if (id != null) { requests.remove(id); authorizedNew.remove(id) } else { requests.clear(); authorizedNew.clear() }
            publishQueueLocked()
            if (id == null || activeId == id) active?.cancel()
        }
    }
    private fun publishQueueLocked() { mutablePending.value = requests.ids() }

    private fun startWorkerLocked() {
        worker = scope.launch(start = CoroutineStart.LAZY) { work() }.also { it.start() }
    }

    /** Reserve before media preparation, then wait until the native child has actually died.
     * Metadata requests do not reserve or interrupt detector work. */
    fun beginMediaOpen() { synchronized(lock) { mediaOpenings++; active?.cancel() } }
    suspend fun awaitClosure() {
        val task = synchronized(lock) { active }
        check(task !== currentCoroutineContext()[Job])
        task?.cancelAndJoin()
    }
    fun endMediaOpen() { synchronized(lock) { mediaOpenings = (mediaOpenings - 1).coerceAtLeast(0) } }

    private fun current(request: RecordingCommercialRequests.Request, expected: LiveTvRecording): Boolean =
        request.profile == LiveTvPreferences.activeProfile.value && request.profile == ProfileRepository.activeProfileId &&
        request.ownerState === ProfileRepository.state.value && ProfileRepository.state.value.isLoaded &&
        (request.manual || detectEnabled()) && synchronized(lock) { requests.contains(request) && mediaOpenings == 0 } &&
        RecordingOptimizationPlatform.foreground.value && VideoPlaying.open.value == 0 &&
        LiveTvRecorder.writerCount.value == 0 && !LiveTvRecorder.anyRecording() &&
        !RecordingMoves.busy && !RecordingOptimization.busy && !NetworkUploads.busy &&
        OfflineRecordings.state.value.progress.isEmpty() &&
        LiveTvRecorder.recordings.value.any { it.id == expected.id && it.startedAtMs == expected.startedAtMs &&
            it.dir == expected.dir && it.fileName == expected.fileName && it.durationSec == expected.durationSec && it.status == RecordingStatus.DONE }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun work() {
        try {
            while (currentCoroutineContext().isActive) {
                val profile = LiveTvPreferences.activeProfile.value
                val request = synchronized(lock) {
                    requests.invalidate(profile, detectEnabled(), ProfileRepository.state.value)
                    publishQueueLocked()
                    requests.first()
                } ?: return
                // HEVC may have completed before this attempt; resolve the latest media of this
                // authorized recording. Moving it elsewhere does not silently authorize a new path.
                val expected = LiveTvRecorder.recordings.value.firstOrNull { it.id == request.recording.id &&
                    it.startedAtMs == request.recording.startedAtMs && it.dir == request.recording.dir && it.status == RecordingStatus.DONE }
                if (expected == null) { synchronized(lock) { requests.remove(request); publishQueueLocked() }; continue }
                mutableState.value = RecordingCommercialWorkState(expected.id, "WAITING", message = "Waiting for a cool, charging, idle foreground device")
                // Scan the final saved media, rather than carry guessed offsets through a
                // pending conversion. The shared storage mutex still serializes manual retries.
                if (LiveTvPreferences.currentSettings().recordingOptimization == "HEVC" && RecordingOptimization.pending(expected)) { delay(500); continue }
                if (!current(request, expected) || !RecordingCommercialPlatform.environmentReady()) { delay(500); continue }
                var completed = false
                NetworkUploads.withStorageLock {
                    if (!current(request, expected) || !RecordingCommercialPlatform.environmentReady()) return@withStorageLock
                    // Pending SMB recordings retain the existing capture-then-upload behavior.
                    if (NetworkUploads.isPending(expected)) { completed = true; return@withStorageLock }
                    if (!RecordingCommercialPlatform.supports(expected)) {
                        mutableState.value = RecordingCommercialWorkState(expected.id, "SKIPPED", message = "This recording backend cannot be checked on this device")
                        completed = true; return@withStorageLock
                    }
                    val task = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                        mutableState.value = RecordingCommercialWorkState(expected.id, "SCANNING")
                        val result = RecordingCommercialPlatform.scan(expected, { current(request, expected) }) {
                            mutableState.value = RecordingCommercialWorkState(expected.id, "SCANNING", it.coerceIn(0, 99))
                        }
                        currentCoroutineContext().ensureActive()
                        if (current(request, expected)) {
                            val published = LiveTvRecorder.publishCommercials(expected, result) { current(request, expected) }
                            if (!current(request, expected)) return@launch
                            mutableState.value = if (published) RecordingCommercialWorkState(expected.id, "DONE", 100,
                                "Commercial check finished; the saved video was kept unchanged") else
                                RecordingCommercialWorkState(expected.id, "FAILED", message = "Recording metadata changed; saved video kept unchanged")
                            completed = true
                        }
                        } catch (cancelled: CancellationException) {
                            mutableState.value = RecordingCommercialWorkState(expected.id,
                                if (synchronized(lock) { requests.contains(request) }) "WAITING" else "CANCELLED", message =
                                    "Commercial check stopped; the saved video was kept unchanged")
                            throw cancelled
                        }
                        catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            val revoked = !current(request, expected) || !RecordingCommercialPlatform.environmentReady()
                            completed = !revoked // Fail once; revoked work can wait for another idle foreground interval.
                            mutableState.value = RecordingCommercialWorkState(expected.id, if (revoked) "WAITING" else "FAILED", message =
                                "The commercial check stopped; the saved video was kept unchanged")
                        }
                    }
                    synchronized(lock) {
                        activeId = expected.id; active = task; activeManual = request.manual
                        if (current(request, expected)) task.start() else task.cancel()
                    }
                    val observer = scope.launch {
                        val signals = launch {
                        merge(VideoPlaying.open.map { Unit }, LiveTvRecorder.writerCount.map { Unit },
                            LiveTvPreferences.activeProfile.map { Unit }, mutableOptions.map { Unit },
                            ProfileRepository.state.map { Unit },
                            RecordingOptimizationPlatform.foreground.map { Unit }, RecordingMoves.state.map { Unit },
                            RecordingOptimization.state.map { Unit }, NetworkUploads.state.map { Unit }, OfflineRecordings.state.map { Unit }).collect {
                            if (!current(request, expected)) task.cancel()
                        }
                        }
                        try {
                            while (isActive) {
                                // Covers initial/final streamed hashes as well as the native child.
                                if (!current(request, expected) || !RecordingCommercialPlatform.environmentReady()) task.cancel()
                                delay(250)
                            }
                        } finally { signals.cancelAndJoin() }
                    }
                    try { task.join() } finally {
                        withContext(NonCancellable) { observer.cancelAndJoin(); task.cancelAndJoin() }
                        if (task.isCancelled && mutableState.value.id == expected.id && mutableState.value.phase == "SCANNING")
                            mutableState.value = RecordingCommercialWorkState(expected.id,
                                if (synchronized(lock) { requests.contains(request) }) "WAITING" else "CANCELLED")
                        synchronized(lock) { if (active === task) { active = null; activeId = null; activeManual = false } }
                    }
                }
                if (completed) synchronized(lock) { requests.remove(request); publishQueueLocked() }
                delay(500)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        finally {
            synchronized(lock) { worker = null; if (requests.first() != null) startWorkerLocked() }
            NetworkUploads.kick(force = true)
        }
    }
}
