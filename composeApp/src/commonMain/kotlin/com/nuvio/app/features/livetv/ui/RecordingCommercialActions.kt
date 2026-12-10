package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

@Composable
internal fun RecordingCommercialActions(recording: LiveTvRecording, onAccepted: () -> Unit) {
    if (!remember { RecordingCommercialPlatform.available() }) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    val currentActive = rememberUpdatedState(active)
    // A profile update cannot adopt the already-open sheet's recording or queued action.
    val profile = remember(recording.id, recording.startedAtMs, recording.dir, recording.fileName) { LiveTvPreferences.activeProfile.value }
    val ownerState = remember(recording.id, recording.startedAtMs, recording.dir, recording.fileName) { ProfileRepository.state.value }
    val presence = remember(recording.id, recording.startedAtMs, recording.dir, recording.fileName) { mutableStateOf(true) }
    DisposableEffect(presence) { onDispose { presence.value = false } }
    val selectedProfile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val currentProfileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val state by RecordingCommercialDetection.state.collectAsStateWithLifecycle()
    val pending by RecordingCommercialDetection.pending.collectAsStateWithLifecycle()
    // Capture the opening owner before this asynchronous capability check can suspend.
    val supported by produceState(false, recording.id, recording.startedAtMs, recording.dir, recording.fileName) {
        value = withContext(Dispatchers.IO) { RecordingCommercialPlatform.supports(recording) }
    }
    if (!supported) return
    fun current(): Boolean = presence.value && currentActive.value && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        profile == selectedProfile && profile == LiveTvPreferences.activeProfile.value && profile == ProfileRepository.activeProfileId &&
        currentProfileState.isLoaded && ownerState === currentProfileState && ownerState === ProfileRepository.state.value &&
        LiveTvRecorder.recordings.value.any { it.id == recording.id && it.startedAtMs == recording.startedAtMs &&
            it.dir == recording.dir && it.fileName == recording.fileName && it.status == RecordingStatus.DONE }
    if (!current()) return
    val work = state.takeIf { it.id == recording.id }
    if (recording.id in pending) {
        Text(if (work?.phase == "SCANNING") stringResource(Res.string.livetv_recording_commercial_progress, work.progress)
            else stringResource(Res.string.livetv_recording_commercial_waiting), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        NuvioBottomSheetActionRow(title = stringResource(Res.string.livetv_recording_commercial_cancel), icon = Icons.Default.Stop,
            onClick = { if (current()) { RecordingCommercialDetection.cancel(recording.id); onAccepted() } })
    } else {
        work?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        NuvioBottomSheetActionRow(title = stringResource(Res.string.livetv_recording_commercial_find), icon = Icons.Default.Search,
            onClick = {
                if (current()) {
                    val error = RecordingCommercialDetection.request(recording, profile, ownerState)
                    if (error == null) onAccepted() else NuvioToastController.show(error)
                }
            })
    }
}
