package com.nuvio.app.core.concurrent

import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.isIos
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlin.concurrent.Volatile

/** Restrict optional work only. Player, source and subtitle requests must always progress. */
internal object PlaybackMemory {
    @Volatile var pressure = false
        private set

    val playing: Boolean get() = VideoPlaying.movieOpen.value || VideoPlaying.open.value > 0
    val compact: Boolean get() = isIos && (pressure || playing || backgroundRefreshPause.active)

    fun updatePressure(low: Boolean) {
        if (low && !pressure) backgroundRefreshPause.onMemoryWarning()
        pressure = low
    }

    suspend fun awaitBackgroundSlot() {
        if (!isIos) return
        // A low reading alone must never prevent Home from loading indefinitely.
        while (playing || backgroundRefreshPause.active) {
            if (playing) {
                combine(VideoPlaying.movieOpen, VideoPlaying.open) { movie, players ->
                    !movie && players == 0
                }.first { it }
            }
            backgroundRefreshPause.awaitRecovery()
        }
    }
}
