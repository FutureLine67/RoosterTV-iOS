package com.nuvio.app.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/** Creates the process-wide phone controller. Keep one instance above individual screens. */
@Composable
fun rememberConnectController(): ConnectController {
    val scope = rememberCoroutineScope()
    val controller = remember(scope) {
        ConnectController(
            api = ConnectClient(createApiHttpClient(), platformConnectBaseUrl()),
            installations = ConnectInstallationStore(platformConnectKeyValueStore()),
            tokenProvider = { SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken },
        )
    }
    // Sign-out or an account switch drops guest grants, staged items and leases held for the old account.
    val authState by AuthRepository.state.collectAsStateWithLifecycle()
    val accountUserId = (authState as? AuthState.Authenticated)?.userId
    var lastAccountUserId by remember(controller) { mutableStateOf<String?>(accountUserId) }
    LaunchedEffect(controller, accountUserId) {
        val previous = lastAccountUserId
        lastAccountUserId = accountUserId
        if (previous != null && previous != accountUserId) controller.onAccountChanged()
    }
    return controller
}

/**
 * App-level entry for Rooster TV Remote and Play on TV. The remote does not need a selected item
 * and never issues a play command just by opening.
 */
@Composable
fun ConnectGlobalHost(
    controller: ConnectController = rememberConnectController(),
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    val viewer = rememberConnectViewerFor(controller)

    LaunchedEffect(state.localCutoverActive) {
        while (controller.state.value.localCutoverActive) {
            delay(2_000)
            controller.refreshActiveSnapshot()
        }
    }

    if (!state.hostOpen) {
        OutlinedButton(
            onClick = { scope.launch { controller.openHostAndLoadDevices() } },
            modifier = modifier,
        ) { Text("Rooster TV") }
        return
    }

    Surface(modifier = modifier.widthIn(max = 440.dp), tonalElevation = 6.dp) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rooster TV", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { controller.closeHost() }) { Text("Close") }
            }
            state.error?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { controller.clearError() }) { Text("Dismiss") }
            }

            if (state.isGuest) {
                Text("Guest: ${state.guest?.guestLabel ?: "Guest"} · ${state.guest?.receiverName ?: "TV"}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { controller.clearGuest() }) { Text("Leave guest session") }
                    if (state.selectedReceiverId != null) {
                        TextButton(onClick = {
                            val guestViewer = viewer
                            if (guestViewer != null) scope.launch { controller.requestControl(guestViewer) }
                        }) {
                            Text("Connect remote")
                        }
                    }
                }
            }

            state.stagedTitle?.let { title ->
                Text("Selected: $title", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.stagedCanHandoff) {
                        Button(
                            enabled = state.selectedDevice != null && !state.busy,
                            onClick = { scope.launch { controller.sendStagedHandoff() } },
                        ) { Text("Send this stream") }
                    }
                    OutlinedButton(
                        enabled = state.selectedDevice != null && !state.busy,
                        onClick = { scope.launch { controller.playStagedUsingTv() } },
                    ) { Text("Play using TV") }
                    TextButton(onClick = { controller.clearStaged() }) { Text("Clear") }
                }
                if (!state.stagedCanHandoff) {
                    Text("Pick a stream on the phone to send this stream. You can still use this TV's sources.")
                }
                if (state.selectedDevice == null) Text("Choose a TV below.")
            }

            when (val phase = state.phase) {
                is ConnectPhase.WaitingForApproval -> {
                    if (state.pendingId != null) {
                        Text("Waiting for approval on the TV")
                        if (phase.approvals.isEmpty() && state.pendingPurpose == null) {
                            Text("TV approval is needed.")
                        }
                        phase.approvals.forEach { Text("TV approval: ${connectApprovalLabel(it)}") }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { scope.launch { controller.refreshPending() } }) {
                                Text("Check approval")
                            }
                            if (state.pendingPurpose != null && state.pendingPurpose != "transferControl") {
                                Button(onClick = { scope.launch { controller.refreshPending() } }) {
                                    Text("Check TV")
                                }
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    if (state.hasRemote) controller.disconnectPhone() else {
                                        controller.cancelPending()
                                        if (state.selectedReceiverId != null && !state.isGuest) {
                                            controller.refreshSnapshot(viewer, state.selectedReceiverId)
                                        }
                                    }
                                }
                            }) { Text("Cancel request") }
                        }
                    } else {
                        Text("Waiting for approval on the TV")
                        Button(onClick = { scope.launch { controller.loadDevices() } }) { Text("Refresh") }
                    }
                }
                is ConnectPhase.GuestGate -> {
                    Text("The TV is waiting for someone to choose a profile.")
                    Button(onClick = {
                        scope.launch { controller.refreshSnapshot(viewer, state.selectedReceiverId) }
                    }) { Text("Check again") }
                }
                else -> Unit
            }

            if (state.isGuest) {
                if (state.selectedReceiverId != null && state.snapshot?.guestGate == true) {
                    Text("This TV must choose a profile before a guest can play.")
                }
            } else {
                Text("TVs on this account")
                if (state.devices.isEmpty() && !state.busy && state.phase is ConnectPhase.DevicesReady) {
                    Text("No TVs found. Open Rooster TV on the TV and try again.")
                }
                state.devices.forEach { device ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(device.name)
                                Text(
                                    listOfNotNull(
                                        device.platform.takeIf { it.isNotBlank() },
                                        device.presence.replace('_', ' '),
                                        device.status.replace('_', ' '),
                                    ).joinToString(" · "),
                                )
                            }
                            if (state.selectedReceiverId == device.receiverId) {
                                Text("Selected")
                            } else {
                                TextButton(onClick = { controller.selectReceiver(device.receiverId) }) { Text("Select") }
                            }
                        }
                        if (state.selectedReceiverId == device.receiverId) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { scope.launch { controller.endGuestSession(device.receiverId) } }) {
                                    Text("End guest session")
                                }
                                TextButton(onClick = { scope.launch { controller.removeReceiver(device.receiverId) } }) {
                                    Text("Remove this TV")
                                }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { scope.launch { controller.loadDevices() } }) { Text("Refresh TVs") }
                    if (state.selectedReceiverId != null) {
                        TextButton(onClick = { scope.launch { controller.refreshSnapshot(viewer) } }) {
                            Text("Refresh state")
                        }
                    }
                }
            }

            if (!state.isGuest) {
                Spacer(Modifier.width(4.dp))
                Text("Pair as guest")
                OutlinedTextField(
                    value = code,
                    onValueChange = { raw -> code = raw.filter { it in '0'..'9' }.take(ConnectLimits.PAIR_CODE_DIGITS) },
                    label = { Text("8-digit TV code") },
                    singleLine = true,
                )
                Button(
                    enabled = normalizeGuestCode(code) != null && !state.busy,
                    onClick = { scope.launch { controller.pairAsGuest(code) } },
                ) { Text("Pair as guest") }
            }

            if (state.hasRemote && state.snapshot?.current != null) {
                val current = state.snapshot?.current
                if (current != null) {
                    Text(
                        "Playing on TV · ${current.state} · ${formatConnectTime(current.positionMs)}",
                        fontWeight = FontWeight.Medium,
                    )
                }
                ConnectRemoteControls(controller, state, viewer)
            } else if (state.hasRemote) {
                Text("Remote connected")
                ConnectRemoteControls(controller, state, viewer)
            } else if (state.selectedDevice != null && viewer != null && !state.busy) {
                OutlinedButton(onClick = { scope.launch { controller.requestControl(viewer) } }) {
                    Text("Connect remote")
                }
            }
            if (state.hasRemote) {
                TextButton(onClick = { scope.launch { controller.disconnectPhone() } }) {
                    Text("Disconnect phone")
                }
            }
        }
    }
}

@Composable
fun ConnectRemoteButton(
    controller: ConnectController,
    modifier: Modifier = Modifier,
    label: String = "Rooster TV",
) {
    val scope = rememberCoroutineScope()
    OutlinedButton(
        onClick = {
            controller.openHost()
            scope.launch { controller.loadDevices() }
        },
        modifier = modifier,
    ) { Text(label) }
}

@Composable
private fun ConnectRemoteControls(
    controller: ConnectController,
    state: ConnectUiState,
    viewer: ConnectViewerContext?,
) {
    val scope = rememberCoroutineScope()
    val current = state.snapshot?.current
    val activeViewer = controller.activeViewerOrNull() ?: viewer
    var scrubFraction by remember(current?.sessionId, current?.itemId) { mutableStateOf<Float?>(null) }
    fun remote(key: String) {
        val latest = controller.state.value.snapshot?.current
        scope.launch {
            when (key) {
                "play" -> controller.setPlaying(true, activeViewer)
                "pause" -> controller.setPlaying(false, activeViewer)
                "rewind" -> controller.seekTo(((latest?.positionMs ?: 0L) - 10_000L).coerceAtLeast(0L), activeViewer)
                "forward" -> controller.seekTo((latest?.positionMs ?: 0L) + 10_000L, activeViewer)
                "stop" -> controller.stopPlayback(activeViewer)
                "info" -> controller.showInfo(activeViewer)
                "infoOff" -> controller.dismissInfo(activeViewer)
                "live" -> controller.goLive(activeViewer)
                else -> controller.navigate(key, activeViewer)
            }
        }
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        RemoteDpad(onKey = { key -> remote(key) })
    }
    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
        RemoteIconButton(Icons.Rounded.ArrowBack, "Back", "Back") { remote("back") }
        RemoteIconButton(Icons.Rounded.Home, "Home", "Home") { remote("appHome") }
        RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { remote("info") }
        RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { remote("infoOff") }
    }
    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Top,
    ) {
        RemoteIconButton(Icons.Rounded.FastRewind, "Back 10 seconds", "-10s") { remote("rewind") }
        RemoteIconButton(Icons.Rounded.PlayArrow, "Play", "Play", filled = true, size = 54.dp) { remote("play") }
        RemoteIconButton(Icons.Rounded.Pause, "Pause", "Pause", filled = true, size = 54.dp) { remote("pause") }
        RemoteIconButton(Icons.Rounded.Stop, "Stop", "Stop", filled = true, size = 54.dp) { remote("stop") }
        RemoteIconButton(Icons.Rounded.FastForward, "Forward 10 seconds", "+10s") { remote("forward") }
    }
    Spacer(Modifier.height(8.dp))

    if (current == null) return

    val duration = current.durationMs?.takeIf { it > 0L }
    if (duration != null && current.seekable) {
        val fraction = scrubFraction ?: ((current.positionMs.coerceIn(0L, duration)).toFloat() / duration.toFloat())
        Slider(
            value = fraction.coerceIn(0f, 1f),
            onValueChange = { scrubFraction = it },
            onValueChangeFinished = {
                val selected = scrubFraction
                scrubFraction = null
                if (selected != null) {
                    scope.launch { controller.seekTo((selected * duration).toLong(), activeViewer) }
                }
            },
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (current.contentKind == "live" || current.contentKind == "catchup") {
            OutlinedButton(onClick = { remote("live") }) { Text("Go live") }
        }
        if (current.nextOffered) {
            OutlinedButton(onClick = { scope.launch { controller.cancelNext(activeViewer) } }) { Text("Cancel next") }
        }
    }
    if (current.nextOffered) {
        Text("Up Next: the next item is ready on the TV.")
    }

    current.tracks?.audio?.takeIf { it.isNotEmpty() }?.let { tracks ->
        Text("Audio tracks · revision ${current.trackRevision}", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            tracks.take(6).forEach { track ->
                val selected = track.id == current.audioTrackId || (current.audioTrackId == null && track.selected)
                TextButton(onClick = { scope.launch { controller.setAudioTrack(track.id, activeViewer) } }) {
                    Text((if (selected) "✓ " else "") + track.displayName)
                }
            }
        }
    }
    current.tracks?.subtitles?.let { tracks ->
        Text("Subtitles · revision ${current.trackRevision}", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { scope.launch { controller.setSubtitleTrack(null, activeViewer) } }) {
                Text(if (current.subtitleTrackId == null) "✓ Off" else "Off")
            }
            tracks.take(6).forEach { track ->
                val selected = track.id == current.subtitleTrackId || (current.subtitleTrackId == null && track.selected)
                TextButton(onClick = { scope.launch { controller.setSubtitleTrack(track.id, activeViewer) } }) {
                    Text((if (selected) "✓ " else "") + track.displayName)
                }
            }
        }
    }
    TextButton(onClick = { scope.launch { controller.refreshSnapshot(activeViewer, state.selectedReceiverId) } }) {
        Text("Refresh TV state")
    }
}

/**
 * Play on TV entry for a detail or player surface. Stages the item under the verified viewer,
 * opens the TV sheet, and does not resolve anything until the user chooses Send or Play using TV.
 */
@Composable
fun ConnectPlayOnTvActions(
    controller: ConnectController,
    viewerProvider: () -> ConnectViewerContext?,
    itemProvider: () -> ConnectTransferItem?,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    val viewer = viewerProvider()
    val item = itemProvider()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            onClick = {
                val currentViewer = viewerProvider() ?: return@OutlinedButton
                val currentItem = itemProvider() ?: return@OutlinedButton
                scope.launch { controller.stageTransfer(currentViewer, currentItem) }
            },
            enabled = viewer != null && item != null && !state.busy,
        ) { Text("Play on TV") }
        state.error?.let { Text(it) }
    }
}

@Composable
fun ConnectActionButton(
    controller: ConnectController,
    viewer: ConnectViewerContext?,
    action: String,
    label: String,
    args: JsonObject = buildJsonObject { },
) {
    val scope = rememberCoroutineScope()
    TextButton(onClick = { scope.launch { controller.sendCommand(viewer, action, args) } }) { Text(label) }
}

private fun connectApprovalLabel(purpose: String): String = when (purpose) {
    "replacePlayback" -> "Replace what's playing"
    "hostSource" -> "Use this TV's source"
    "profileUnlock" -> "Unlock the TV profile"
    "transferControl" -> "Transfer remote control"
    else -> purpose
}

/** A round D-pad: arrow keys around a center OK key, as on a physical TV remote. */
@Composable
private fun RemoteDpad(onKey: (String) -> Unit) {
    Box(modifier = Modifier.size(204.dp)) {
        Box(
            modifier = Modifier
                .size(204.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        )
        DpadKey(Icons.Rounded.KeyboardArrowUp, "Up", Modifier.align(Alignment.TopCenter)) { onKey("up") }
        DpadKey(Icons.Rounded.KeyboardArrowDown, "Down", Modifier.align(Alignment.BottomCenter)) { onKey("down") }
        DpadKey(Icons.Rounded.KeyboardArrowLeft, "Left", Modifier.align(Alignment.CenterStart)) { onKey("left") }
        DpadKey(Icons.Rounded.KeyboardArrowRight, "Right", Modifier.align(Alignment.CenterEnd)) { onKey("right") }
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(70.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .clickable { onKey("select") },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "OK",
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
private fun DpadKey(icon: ImageVector, description: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(30.dp),
        )
    }
}

/** A round remote key with an icon and a short caption below it. */
@Composable
private fun RemoteIconButton(
    icon: ImageVector,
    description: String,
    label: String,
    filled: Boolean = false,
    size: Dp = 46.dp,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(
                    if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = if (filled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.52f),
            )
        }
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

private fun formatConnectTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}
