package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator

/** Updates Media3's byte target in place so pressure never requires restarting a movie. */
@UnstableApi
internal class AdaptiveVodLoadControl(
    private val bufferAllocator: DefaultAllocator,
    minBufferMs: Int,
    maxBufferMs: Int,
    bufferForPlaybackMs: Int,
    bufferForPlaybackAfterRebufferMs: Int,
    private val configuredTargetBytes: Int?,
    private val limit: AdaptiveVodBufferLimit,
) : DefaultLoadControl(
    bufferAllocator,
    minBufferMs,
    maxBufferMs,
    bufferForPlaybackMs,
    bufferForPlaybackAfterRebufferMs,
    C.LENGTH_UNSET,
    false,
    // Old samples can fill a shrunken budget and leave no space ahead of the playhead.
    0,
    false,
) {
    private class SelectedTracks(
        val playerId: PlayerId,
        val groups: TrackGroupArray,
        val selections: Array<out ExoTrackSelection?>,
        val baseBytes: Int,
    )

    // Media3 calls these methods on the playback thread.
    private var selectedTracks: SelectedTracks? = null
    private var targetBytes = 0
    private val allocatorFootprint = { bufferAllocator.memoryFootprint.toLong() }
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelectionArray: Array<out ExoTrackSelection?>,
    ) {
        selectedTracks = SelectedTracks(
            parameters.playerId,
            trackGroups,
            trackSelectionArray,
            configuredTargetBytes ?: super.calculateTargetBufferBytes(trackSelectionArray),
        )
        updateTarget(parameters, force = true)
    }

    override fun calculateTargetBufferBytes(trackSelectionArray: Array<out ExoTrackSelection?>): Int = targetBytes

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        updateTarget(parameters)
        return super.shouldContinueLoading(parameters)
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        updateTarget(parameters)
        return super.shouldStartPlayback(parameters)
    }

    override fun onPrepared(playerId: PlayerId) {
        super.onPrepared(playerId)
        clearSelection(playerId)
    }

    override fun onStopped(playerId: PlayerId) {
        super.onStopped(playerId)
        clearSelection(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        super.onReleased(playerId)
        clearSelection(playerId)
    }

    private fun clearSelection(playerId: PlayerId) {
        if (selectedTracks?.playerId != playerId) return
        selectedTracks = null
        targetBytes = 0
        limit.reset()
    }

    private fun updateTarget(parameters: LoadControl.Parameters, force: Boolean = false) {
        val tracks = selectedTracks?.takeIf { it.playerId == parameters.playerId } ?: return
        val timeline = parameters.timeline
        val index = timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid)
        val onDemand = index != C.INDEX_UNSET &&
            !timeline.getWindow(timeline.getPeriod(index, period).windowIndex, window).isLive
        val target = if (onDemand) limit.targetBytes(tracks.baseBytes, allocatorFootprint) else tracks.baseBytes
        if (!force && target == targetBytes) return
        targetBytes = target
        // This updates the per-player byte target and trims unused allocator blocks.
        super.onTracksSelected(parameters, tracks.groups, tracks.selections)
    }
}
