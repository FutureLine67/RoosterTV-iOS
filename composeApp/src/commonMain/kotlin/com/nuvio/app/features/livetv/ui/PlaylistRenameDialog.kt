package com.nuvio.app.features.livetv.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileState
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.livetv_playlist_rename_error
import nuvio.composeapp.generated.resources.livetv_field_name
import nuvio.composeapp.generated.resources.livetv_rec_rename
import org.jetbrains.compose.resources.stringResource

internal class PlaylistRenameOwner(private val allowed: () -> Boolean) {
    var present = true
    fun current() = present && allowed()
}

private class PlaylistRenameProfileKey(private val value: ProfileState) {
    override fun equals(other: Any?) = other is PlaylistRenameProfileKey && other.value === value
    override fun hashCode() = 0
}

@Composable
internal fun rememberPlaylistRenameOwner(): PlaylistRenameOwner {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val state by ProfileRepository.state.collectAsStateWithLifecycle()
    val snapshot = state.let { ProfileRepository.state.value }
    val generation = LiveTvPreferences.activeProfileGeneration
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = rememberUpdatedState(LocalScreenActive.current)
    val owner = remember(profile, PlaylistRenameProfileKey(snapshot), generation, lifecycle) {
        val expectedProfile = profile
        val expectedGeneration = generation
        val expectedSnapshot = snapshot
        PlaylistRenameOwner {
            active.value && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && expectedProfile > 0 && expectedSnapshot.isLoaded &&
                LiveTvPreferences.activeProfile.value == expectedProfile && ProfileRepository.activeProfileId == expectedProfile &&
                LiveTvPreferences.activeProfileGeneration == expectedGeneration && ProfileRepository.state.value === expectedSnapshot
        }
    }
    DisposableEffect(owner) { onDispose { owner.present = false } }
    return owner
}

/** The request keeps the exact callback/source snapshot that opened the editor. */
internal class PlaylistRenameRequest(val choice: PlaylistChoice, private val allowed: () -> Boolean,
    private val save: (String) -> Boolean) {
    var present = true
    fun current() = present && allowed()
    fun commit(name: String) = current() && save(name)
}

@Composable
internal fun PlaylistRenameDialog(request: PlaylistRenameRequest, onDismiss: () -> Unit) {
    var name by remember(request) { mutableStateOf(request.choice.name) }
    var failed by remember(request) { mutableStateOf(false) }
    DisposableEffect(request) { onDispose { request.present = false } }
    fun close() { request.present = false; onDismiss() }
    DialogSurface(onDismissRequest = ::close, title = stringResource(Res.string.livetv_rec_rename) + ": " + request.choice.name) {
        NuvioInputField(value = name, onValueChange = { name = it; failed = false }, placeholder = stringResource(Res.string.livetv_field_name))
        if (failed) Text(stringResource(Res.string.livetv_playlist_rename_error),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.nuvio.colors.danger)
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = ::close)
            DialogButton(text = stringResource(Res.string.action_save), style = DialogButtonStyle.Primary,
                enabled = name.trim().isNotEmpty() && name.trim() != request.choice.name, onClick = {
                    if (!request.current()) close()
                    else {
                        val saved = runCatching { request.commit(name) }.getOrDefault(false)
                        if (saved) close() else failed = true
                    }
                })
        }
    }
}
