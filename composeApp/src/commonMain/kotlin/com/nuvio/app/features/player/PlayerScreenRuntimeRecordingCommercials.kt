package com.nuvio.app.features.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.player.LiveTvPlayback
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

internal class RecordingCommercialPlayerState(val recording: LiveTvRecording, val view: RecordingCommercialViewing, val profileState: Any) {
    var shown by mutableStateOf<CommercialBreak?>(null)
    var loaded by mutableStateOf(false)
    var present = true
    var active = true
    var resumed by mutableStateOf(false)
    var boundController: PlayerEngineController? = null
}

private fun PlayerScreenRuntime.commercialCurrent(owner: RecordingCommercialPlayerState): Boolean {
    val id = owner.view.identity
    return owner.present && owner.active && owner.resumed && recordingCommercials === owner &&
        ProfileRepository.state.value === owner.profileState && ProfileRepository.state.value.isLoaded &&
        profileId == id.profile && LiveTvPreferences.activeProfile.value == id.profile && ProfileRepository.activeProfileId == id.profile &&
        activeSourceUrl == id.sourceUrl && playerControllerSourceUrl == id.sourceUrl &&
        LiveTvPlayback.isRecording(id.sourceUrl) && activeVideoId == "recording:${id.id}" &&
        LiveTvRecorder.openedRecording(activeVideoId, activeSourceUrl)?.let {
            it.id == id.id && it.startedAtMs == id.startedAtMs && it.dir == id.dir && it.fileName == id.fileName &&
                it.status == RecordingStatus.DONE && it.durationSec == owner.recording.durationSec
        } == true
}

/** Reads markers once per actual saved-recording open, only after a local skip choice and a
 * supported native seekable engine admit them. No provider request or player-tick file IO. */
@Composable
internal fun PlayerScreenRuntime.RememberRecordingCommercials() {
    val rec = LiveTvRecorder.openedRecording(activeVideoId, activeSourceUrl) ?: return
    if (rec.status != RecordingStatus.DONE) return
    val capturedProfile = profileId
    val capturedUrl = activeSourceUrl
    val owner = remember(this, capturedProfile, capturedUrl, rec.id, rec.startedAtMs, rec.dir, rec.fileName) {
        RecordingCommercialPlayerState(rec, RecordingCommercialViewing(RecordingCommercialViewIdentity(
            capturedProfile, rec.id, rec.startedAtMs, rec.dir, rec.fileName, capturedUrl)), ProfileRepository.state.value)
    }
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    LaunchedEffect(owner, profileState) { if (profileState !== owner.profileState) owner.shown = null }
    val active = LocalScreenActive.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val choices by RecordingCommercialDetection.options.collectAsState()
    val controller = playerController
    SideEffect { owner.active = active; owner.boundController = controller }
    DisposableEffect(owner) {
        recordingCommercials = owner
        onDispose {
            owner.present = false; owner.shown = null; owner.view.close()
            if (recordingCommercials === owner) recordingCommercials = null
        }
    }
    DisposableEffect(owner, lifecycle) {
        owner.resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, _ ->
            owner.resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!owner.resumed) owner.shown = null
        }
        lifecycle.addObserver(observer)
        onDispose {
            owner.resumed = false; owner.shown = null
            lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(owner, controller, active, owner.resumed, choices.showSkip || choices.autoSkip) {
        if (owner.loaded || controller == null || !active || !owner.resumed || (!choices.showSkip && !choices.autoSkip)) return@LaunchedEffect
        snapshotFlow { Triple(playbackSnapshot, initialLoadCompleted, initialSeekApplied) }
            .first { (snapshot, loaded, initialized) -> snapshot.isSeekable && !snapshot.isLoading && loaded && initialized &&
                controller.currentSeekPositionMs() != null }
        fun choicesCurrent() = LiveTvPreferences.currentSettings().let { it.showCommercialSkip || it.autoSkipCommercials }
        if (!commercialCurrent(owner) || !choicesCurrent() || controller !== playerController || controller.currentSeekPositionMs() == null) return@LaunchedEffect
        try {
            val markers = NetworkUploads.withStorageLock {
                RecordingCommercialPlatform.markers(rec) { commercialCurrent(owner) && choicesCurrent() && controller === playerController }
            }
            if (commercialCurrent(owner) && choicesCurrent() && controller === playerController) { owner.view.publish(markers); owner.loaded = true }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (owner.present && commercialCurrent(owner) && choicesCurrent()) owner.loaded = true } // Broken/removed metadata never retries per tick.
    }
    LaunchedEffect(owner, controller, active, owner.resumed, choices) {
        if (controller == null || !active || !owner.resumed) { owner.shown = null; return@LaunchedEffect }
        snapshotFlow { Triple(playbackSnapshot, initialSeekApplied && initialLoadCompleted, owner.loaded) }.collectLatest { (snapshot, initialized, loaded) ->
            owner.shown = null
            if (!loaded || !initialized || !commercialCurrent(owner) || controller !== playerController ||
                playbackSnapshotKey != activePlaybackKey || errorMessage != null || snapshot.isLoading || snapshot.isEnded ||
                isScrubbingTimeline || scrubbingPositionMs != null || !snapshot.isSeekable || snapshot.durationMs <= 0) return@collectLatest
            val position = controller.currentSeekPositionMs() ?: return@collectLatest
            val target = activeInitialPositionMs.takeIf { it > 0 } ?: activeInitialProgressFraction?.takeIf { it > 0 }
                ?.let { (snapshot.durationMs * it).toLong() }
            owner.view.observe(controller, target, position, loaded = true)
            val fresh = LiveTvPreferences.currentSettings()
            owner.shown = owner.view.shown(position, choices.showSkip && fresh.showCommercialSkip)
            val seek = if (choices.autoSkip && fresh.autoSkipCommercials && snapshot.isPlaying)
                controller.currentSeekPositionMs(requirePlaying = true)?.let { owner.view.automatic(it, true, true, scrubbing = false) }
                else null
            if (seek != null && commercialCurrent(owner) && controller === playerController)
                controller.seekTo(seek.coerceAtMost((snapshot.durationMs - 1).coerceAtLeast(0)))
        }
    }
}

internal fun PlayerScreenRuntime.skipRecordingCommercial(owner: RecordingCommercialPlayerState, shown: CommercialBreak) {
    // No suspension between this fresh query, all identity checks, and the native relative seek.
    val controller = playerController ?: return
    if (!commercialCurrent(owner) || owner.boundController !== controller || !LiveTvPreferences.currentSettings().showCommercialSkip ||
        errorMessage != null || playbackSnapshot.isLoading || playbackSnapshot.isEnded || !playbackSnapshot.isSeekable ||
        playbackSnapshotKey != activePlaybackKey || !initialLoadCompleted || !initialSeekApplied || playbackSnapshot.durationMs <= 0 ||
        isScrubbingTimeline || scrubbingPositionMs != null || playerControlsLocked) return
    val position = controller.currentSeekPositionMs() ?: return
    val initial = activeInitialPositionMs.takeIf { it > 0 } ?: activeInitialProgressFraction?.takeIf { it > 0 }
        ?.let { (playbackSnapshot.durationMs * it).toLong() }
    owner.view.observe(controller, initial, position, loaded = true)
    val target = owner.view.manual(shown, position, permitted = commercialCurrent(owner)) ?: return
    controller.seekTo(target.coerceAtMost((playbackSnapshot.durationMs - 1).coerceAtLeast(0)))
}

@Composable
internal fun BoxScope.RecordingCommercialSkipOverlay(runtime: PlayerScreenRuntime) {
    val owner = runtime.recordingCommercials ?: return
    val shown = owner.shown ?: return
    if (!runtime.commercialCurrent(owner) || !LiveTvPreferences.currentSettings().showCommercialSkip || runtime.playerControlsLocked || runtime.pausedOverlayVisible) return
    RecordingCommercialSkipButton(onSkip = { runtime.skipRecordingCommercial(owner, shown) }, modifier = Modifier
        .align(Alignment.BottomStart).padding(start = runtime.sliderEdgePadding, bottom = runtime.overlayBottomPadding))
}
