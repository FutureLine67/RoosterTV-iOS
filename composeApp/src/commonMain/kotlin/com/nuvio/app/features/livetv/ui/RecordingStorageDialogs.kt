package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioProgressBar
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.features.downloads.formatBytes
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.isIos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
private fun recordingStorageChoices(): List<RecordingStorageChoice> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    val choices by produceState(emptyList<RecordingStorageChoice>(), lifecycle, active) {
        if (!active) { value = emptyList(); return@produceState }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { value = withContext(Dispatchers.Default) { RecordingPlatform.storageChoices() }; delay(2000) }
        }
    }
    return choices
}

/** A retained tab or disposed/profile-replaced dialog cannot reuse a queued disk action. */
private class RecordingStorageUiOwner(val profile: Int, private val visible: () -> Boolean, private val foreground: () -> Boolean) {
    private val generation = LiveTvPreferences.activeProfileGeneration
    private val profileState = ProfileRepository.state.value
    var present = true
    fun profileIsCurrent(): Boolean = profile > 0 && LiveTvPreferences.activeProfile.value == profile &&
        LiveTvPreferences.activeProfileGeneration == generation && ProfileRepository.state.value === profileState
    fun canShow(): Boolean = present && visible() && profileIsCurrent()
    fun canAct(): Boolean = canShow() && foreground()
    fun close() { present = false }
}

@Composable
private fun rememberRecordingStorageOwner(profile: Int, onInvalidated: () -> Unit): RecordingStorageUiOwner {
    val active = LocalScreenActive.current
    val currentActive = rememberUpdatedState(active)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val owner = remember(profile, lifecycle, active) {
        RecordingStorageUiOwner(profile, { currentActive.value }, { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) })
    }
    val currentProfile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val generation by LiveTvPreferences.activeProfileGenerationFlow.collectAsStateWithLifecycle()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    DisposableEffect(owner) { onDispose { owner.close() } }
    LaunchedEffect(active, currentProfile, generation, profileState, owner) {
        if (!active || profile <= 0 || currentProfile != profile || !owner.profileIsCurrent()) { owner.close(); onInvalidated() }
    }
    SideEffect { if (!owner.profileIsCurrent()) { owner.close(); onInvalidated() } }
    return owner
}

@Composable
private fun storageLabel(choice: RecordingStorageChoice): String = if (choice.isDevice) stringResource(Res.string.livetv_rec_storage_device)
    else choice.label.ifBlank { stringResource(Res.string.livetv_rec_storage_external) }

/** Root settings inserts this row; the dedicated setter writes only the phone-private key. */
@Composable
internal fun RecordingStorageSettingsRow(isTablet: Boolean) {
    if (!RecordingPlatform.available) return
    val settings by LiveTvPreferences.settings.collectAsStateWithLifecycle()
    val choices = recordingStorageChoices()
    val selected = RecordingStorageSelection.normalize(settings.recordingStorage)
    val selectedChoice = if (isIos && selected == RecordingStorageSelection.NETWORK) "" else selected
    val active = LocalScreenActive.current
    var openFor by remember { mutableStateOf<Int?>(null) }
    val label = when {
        selectedChoice == RecordingStorageSelection.NETWORK -> stringResource(Res.string.livetv_rec_storage_network)
        selectedChoice.isEmpty() -> stringResource(Res.string.livetv_rec_storage_device)
        else -> choices.firstOrNull { it.id == selectedChoice }?.let { storageLabel(it) }
            ?: stringResource(if (selectedChoice.startsWith("document-tree:")) Res.string.livetv_rec_document_missing else Res.string.livetv_rec_storage_missing)
    }
    SettingsNavigationRow(title = stringResource(Res.string.livetv_rec_storage_title), description = label,
        isTablet = isTablet, onClick = { if (active) openFor = LiveTvPreferences.activeProfile.value })
    val openedProfile = openFor
    if (openedProfile != null) {
        val owner = rememberRecordingStorageOwner(openedProfile) { openFor = null }
        if (owner.canShow()) DialogSurface(onDismissRequest = { owner.close(); openFor = null }, title = stringResource(Res.string.livetv_rec_storage_title)) {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(choices, key = { it.id }) { choice ->
                    DialogOption(text = storageLabel(choice), description = formatBytes(choice.freeBytes), selected = selectedChoice == choice.id,
                        onClick = choose@{
                            if (!owner.canAct()) return@choose
                            if (LiveTvPreferences.setRecordingStorageChoice(openedProfile, choice.id, owner::canAct)) {
                                owner.close(); openFor = null; LiveTvRecorder.refreshStorage()
                            }
                        })
                }
                if (!isIos && NetworkFolderConfig.fromJson(LiveTvPreferences.currentNetworkFolderJson()) != null) item {
                    DialogOption(text = stringResource(Res.string.livetv_rec_storage_network), selected = selected == RecordingStorageSelection.NETWORK,
                        onClick = choose@{
                            if (!owner.canAct()) return@choose
                            if (LiveTvPreferences.setRecordingStorageChoice(openedProfile, RecordingStorageSelection.NETWORK, owner::canAct)) {
                                owner.close(); openFor = null
                            }
                        })
                }
            }
            RecordingDocumentFolderButtons(openedProfile,
                selected.takeIf { selectedId -> selectedId.startsWith("document-tree:") && choices.none { choice -> choice.id == selectedId } }) { choice ->
                if (choice.ready && owner.canAct() && LiveTvPreferences.setRecordingStorageChoice(openedProfile, choice.id, owner::canAct)) {
                    owner.close(); openFor = null; LiveTvRecorder.refreshStorage()
                }
            }
            DialogButtons { DialogButton(text = stringResource(Res.string.action_cancel), onClick = { owner.close(); openFor = null }) }
        }
    }
}

/** Visible recording screens own refresh/cancel; leaving them never leaves a disk copy running. */
@Composable
internal fun RememberRecordingStorageScreen() {
    val active = LocalScreenActive.current
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val choices = recordingStorageChoices()
    val identity = choices.map { it.id to it.root }
    LaunchedEffect(active, profile, identity) { if (active) LiveTvRecorder.refreshStorage().join() }
    DisposableEffect(active, profile) {
        if (!active) RecordingMoves.cancel()
        onDispose { RecordingMoves.cancel() }
    }
}

@Composable
internal fun RecordingMoveAction(recordings: List<LiveTvRecording>, onStarted: () -> Unit = {}) {
    if (!RecordingPlatform.available || recordings.isEmpty()) return
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val moving by RecordingMoves.state.collectAsStateWithLifecycle()
    var chooseFor by remember(recordings) { mutableStateOf<Int?>(null) }
    val actionOwner = rememberRecordingStorageOwner(profile) { chooseFor = null }
    if (moving.active) {
        NuvioBottomSheetActionRow(title = stringResource(Res.string.livetv_rec_move_stop), icon = Icons.Filled.Stop,
            onClick = { if (actionOwner.canAct()) { RecordingMoves.cancel(); onStarted() } })
    } else {
        NuvioBottomSheetActionRow(title = stringResource(Res.string.livetv_rec_move_action), icon = Icons.Filled.DriveFileMove,
            onClick = { if (actionOwner.canAct()) chooseFor = profile })
    }
    val openedProfile = chooseFor
    if (openedProfile != null) {
        val owner = rememberRecordingStorageOwner(openedProfile) { chooseFor = null }
        val choices = recordingStorageChoices()
        val targets = choices.filter { choice -> recordings.any { !RecordingPlatform.sameRecordingStorage(it.dir, choice.root) } }
        if (owner.canShow()) DialogSurface(onDismissRequest = { owner.close(); chooseFor = null }, title = stringResource(Res.string.livetv_rec_move_title)) {
            if (targets.isEmpty()) Text(stringResource(Res.string.livetv_rec_move_empty), style = MaterialTheme.typography.bodySmall)
            else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(targets, key = { it.id }) { target ->
                    DialogOption(text = storageLabel(target), description = formatBytes(target.freeBytes), selected = false, onClick = choose@{
                        if (!owner.canAct()) return@choose
                        val wanted = recordings.filterNot { RecordingPlatform.sameRecordingStorage(it.dir, target.root) }
                        val problem = RecordingMoves.start(wanted, target.id)
                        if (problem != null) NuvioToastController.show(problem) else { owner.close(); chooseFor = null; onStarted() }
                    })
                }
            }
            RecordingDocumentFolderButtons(openedProfile, reconnectId = null) { choice ->
                if (choice.ready && owner.canAct()) {
                    val problem = RecordingMoves.start(recordings, choice.id)
                    if (problem != null) NuvioToastController.show(problem)
                    else { owner.close(); chooseFor = null; onStarted() }
                }
            }
            DialogButtons { DialogButton(text = stringResource(Res.string.action_cancel), onClick = { owner.close(); chooseFor = null }) }
        }
    }
}

@Composable
internal fun RecordingGroupMoveAction(recordings: List<LiveTvRecording>) {
    val local = recordings.filter { it.status == RecordingStatus.DONE && !NetworkLibrary.isNetwork(it) && !NetworkUploads.isPending(it) }
    if (local.isNotEmpty()) RecordingMoveAction(local)
}

@Composable
internal fun RecordingMoveProgress() {
    val move by RecordingMoves.state.collectAsStateWithLifecycle()
    if (!move.active) return
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(move.title, style = MaterialTheme.typography.bodyMedium)
        NuvioProgressBar(if (move.total > 0) (move.bytes.toDouble() / move.total).toFloat() else 0f)
        DialogButton(text = stringResource(Res.string.livetv_rec_move_stop), onClick = RecordingMoves::cancel)
    }
}
