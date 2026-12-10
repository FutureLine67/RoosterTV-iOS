package com.nuvio.app.features.watchstats

import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Player-owned active time. Call from the same dispatcher as [scope]. */
internal class WatchStatsSession(
    private val scope: CoroutineScope,
    private val repository: WatchStatsRecorder = WatchStatsRepository,
    private val wallTime: () -> Long = EpisodeReleaseDatePlatform::nowEpochMs,
    private val elapsedTime: () -> Long = monotonicClock(),
) {
    private var activity: WatchActivity? = null
    private var generation = 0L
    private var played = false
    private var firstPlayPending = false
    private var startedAtMs = 0L
    private var startedElapsedMs = 0L
    private var checkpoint: Job? = null

    fun update(activity: WatchActivity?, playing: Boolean) {
        if (!repository.trackingEnabled.value || activity == null) {
            close()
            return
        }
        val previous = this.activity
        if (previous == null || previous.profileId != activity.profileId || previous.kind != activity.kind || previous.key != activity.key) {
            close()
            generation = repository.generation(activity.profileId)
        }
        if (!playing) stopInterval()
        this.activity = activity
        if (!playing || checkpoint != null) return
        if (!played) {
            firstPlayPending = true
            played = true
        }
        beginInterval()
        checkpoint = scope.launch(start = CoroutineStart.LAZY) {
            launch {
                repository.trackingEnabled.first { !it }
                close()
            }
            while (isActive) {
                delay(60_000)
                saveInterval()
                beginInterval()
            }
        }
        checkpoint?.start()
    }

    fun close() {
        stopInterval()
        activity = null
        played = false
        firstPlayPending = false
    }

    private fun stopInterval() {
        val job = checkpoint ?: return
        saveInterval()
        checkpoint = null
        job.cancel()
    }

    private fun beginInterval() {
        startedAtMs = wallTime()
        startedElapsedMs = elapsedTime()
    }

    private fun saveInterval() {
        val current = activity ?: return
        val duration = (elapsedTime() - startedElapsedMs).coerceAtLeast(0)
        repository.record(current, startedAtMs, duration, if (firstPlayPending) 1 else 0, generation)
        firstPlayPending = false
    }
}

private fun monotonicClock(): () -> Long {
    val start = TimeSource.Monotonic.markNow()
    return { start.elapsedNow().inWholeMilliseconds }
}
