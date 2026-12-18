package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.model.LiveTvClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Coordinates background reads with the first screen becoming visible. */
internal object AppSettled {
    private val drawnAt = MutableStateFlow(0L)

    @kotlin.concurrent.Volatile
    private var startedAt = 0L

    fun noteStarted() {
        if (startedAt == 0L) startedAt = LiveTvClock.nowMs()
    }

    fun markDrawn() {
        if (drawnAt.value == 0L) drawnAt.value = LiveTvClock.nowMs()
    }

    /** True after the first screen has been drawn for [afterMs], or [fallbackMs] after startup. */
    fun settledFor(afterMs: Long, fallbackMs: Long): Boolean {
        val now = LiveTvClock.nowMs()
        val drawn = drawnAt.value
        if (drawn > 0L) return now - drawn >= afterMs
        noteStarted()
        return now - startedAt >= fallbackMs
    }

    /** Waits for the first screen, but never longer than [maxWaitMs]. */
    suspend fun awaitDrawn(maxWaitMs: Long) {
        withTimeoutOrNull(maxWaitMs) { drawnAt.first { it > 0L } }
    }
}
