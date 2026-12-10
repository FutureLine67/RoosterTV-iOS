package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.DefaultAllocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdaptiveVodLoadControlTest {
    @Test
    fun customMovieBudgetStartsAtByteLimitWhileLiveKeepsTimePriority() {
        val wasEnabled = NuvioExoPlayerPerformanceHelper.enabled
        NuvioExoPlayerPerformanceHelper.enabled = false
        try {
            val settings = PlaybackBufferSettings(
                enabled = true,
                minBufferMs = 15_000,
                maxBufferMs = 45_000,
                bufferForPlaybackMs = 3_000,
                bufferForPlaybackAfterRebufferMs = 5_000,
                targetBufferSizeMb = PlaybackBufferSettings.MIN_TARGET_MB,
            )
            for (isVod in listOf(true, false)) {
                var budget = 0
                val loadControl = NuvioExoPlayerPerformanceHelper.buildLoadControl(
                    RuntimeEnvironment.getApplication(),
                    bufferSettings = settings,
                    enforceVodBudget = isVod,
                    onExplicitByteBudget = { _, bytes, minMs ->
                        budget = bytes
                        assertEquals(if (isVod) 0 else settings.minBufferMs, minMs)
                    },
                )
                assertTrue(budget > 0)
                val backBufferUs = if (isVod) 0L else settings.backBufferDurationMs * 1_000L
                assertEquals(backBufferUs, loadControl.getBackBufferDurationUs(PlayerId.UNSET))
                withPrepared(loadControl, parameters(live = !isVod)) {
                    withAllocated(loadControl, budget) {
                        for (rebuffering in listOf(false, true)) {
                            val params = parameters(live = !isVod, rebuffering = rebuffering)
                            assertEquals(!isVod, loadControl.shouldContinueLoading(params))
                            assertEquals(isVod, loadControl.shouldStartPlayback(params))
                        }
                    }
                }
            }
        } finally {
            NuvioExoPlayerPerformanceHelper.enabled = wasEnabled
        }
    }

    @Test
    fun runtimePressureShrinksTheTargetAndLiveWindowsNeverUseThatTarget() {
        var now = 0L
        var usedHeapMb = 29L
        var samples = 0
        val pressure = AdaptiveVodBufferLimit({ now }) {
            samples++
            AdaptiveVodBufferLimit.MemorySample(128L * MIB, usedHeapMb * MIB, null, 0L, false)
        }
        val control = AdaptiveVodLoadControl(
            bufferAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            minBufferMs = 15_000,
            maxBufferMs = 45_000,
            bufferForPlaybackMs = 3_000,
            bufferForPlaybackAfterRebufferMs = 5_000,
            configuredTargetBytes = 40 * MIB,
            limit = pressure,
        )
        val movie = parameters(rebuffering = true)
        val live = parameters(live = true, rebuffering = true)
        withPrepared(control, movie) {
            assertEquals(0L, control.getBackBufferDurationUs(PlayerId.UNSET))
            withAllocated(control, 12 * MIB) {
                assertTrue(control.shouldContinueLoading(movie))
                assertFalse(control.shouldStartPlayback(movie))
                now = 1_000L
                usedHeapMb = 123
                assertFalse(control.shouldContinueLoading(movie))
                assertTrue(control.shouldStartPlayback(movie))
                assertEquals(2, samples)

                now = 2_000L
                assertTrue(control.shouldContinueLoading(live))
                assertFalse(control.shouldStartPlayback(live))
                assertEquals(2, samples)
            }
        }
    }

    private fun parameters(live: Boolean = false, rebuffering: Boolean = false): LoadControl.Parameters {
        val timeline: Timeline = SinglePeriodTimeline(60_000_000L, !live, live, live, null, MediaItem.EMPTY)
        return LoadControl.Parameters(
            PlayerId.UNSET, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
            0L, 1_000_000L, 1f, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET,
        )
    }

    private fun withPrepared(control: DefaultLoadControl, params: LoadControl.Parameters, block: () -> Unit) {
        control.onPrepared(PlayerId.UNSET)
        try {
            control.onTracksSelected(params, TrackGroupArray.EMPTY, emptyArray())
            block()
        } finally {
            control.onStopped(PlayerId.UNSET)
            control.onReleased(PlayerId.UNSET)
        }
    }

    private fun withAllocated(control: DefaultLoadControl, bytes: Int, block: () -> Unit) {
        val allocator = control.allocator
        val size = allocator.individualAllocationLength
        val allocations = List((bytes + size - 1) / size) { allocator.allocate() }
        try {
            block()
        } finally {
            allocations.forEach(allocator::release)
        }
    }

    private companion object {
        const val MIB = 1024 * 1024
    }
}
