package com.nuvio.app.features.livetv.record.documents

import com.nuvio.app.features.livetv.record.LiveTvRecorder
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.*

/** Owns preparation until the player route accepts it. A stale result never opens a player. */
internal class RecordingPlaybackCommand(
    private val scope: CoroutineScope,
    private val prepare: suspend (LiveTvRecording, () -> Boolean) -> RecordingDocumentPlaybackHandle? =
        { recording, current -> RecordingDocumentPlayback.prepare(recording, current) },
    private val nativeUrl: suspend (LiveTvRecording) -> String = { recording -> LiveTvRecorder.playUrl(recording) },
) {
    private val owner = atomic<Any?>(null)
    private var pending: Job? = null

    fun cancel() { owner.value = null; pending?.cancel(); pending = null }

    fun start(
        recording: LiveTvRecording,
        current: () -> Boolean,
        createLaunch: suspend (String) -> PlayerLaunch,
        navigate: (PlayerLaunch) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        cancel()
        val token = Any()
        owner.value = token
        val next = scope.launch(start = CoroutineStart.LAZY) {
            val context = currentCoroutineContext()
            fun admitted() = context.isActive && owner.value === token && current()
            var handle: RecordingDocumentPlaybackHandle? = null
            var handedOff = false
            try {
                if (!admitted()) return@launch
                handle = prepare(recording, ::admitted)
                if (!admitted()) return@launch
                val url = handle?.url ?: nativeUrl(recording)
                if (!admitted()) return@launch
                val request = createLaunch(url)
                if (!admitted() || (handle != null && !handle.adoptPlayer())) return@launch
                // Navigation is synchronous on the UI scope. Its route becomes the owner;
                // the command's completion must not retire an accepted recording read.
                navigate(request)
                handedOff = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (admitted()) onError(failure) }
            finally {
                try { if (!handedOff) handle?.close() }
                finally { if (owner.compareAndSet(token, null)) pending = null }
            }
        }
        pending = next
        next.start()
    }
}
