package com.nuvio.app.core.concurrent

import kotlinx.coroutines.delay
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** One process-wide pause. Further memory warnings extend it without scheduling more jobs. */
internal val backgroundRefreshPause = BackgroundRefreshPause()

internal class BackgroundRefreshPause(private val clock: TimeSource = TimeSource.Monotonic) {
    @Volatile private var resumeAt: TimeMark? = null

    fun onMemoryWarning() {
        resumeAt = clock.markNow() + 30.seconds
    }

    val active: Boolean get() = resumeAt?.hasNotPassedNow() == true

    suspend fun awaitRecovery() {
        while (true) {
            val deadline = resumeAt ?: return
            val remaining = -deadline.elapsedNow()
            if (remaining <= Duration.ZERO) return
            delay(remaining)
        }
    }
}
