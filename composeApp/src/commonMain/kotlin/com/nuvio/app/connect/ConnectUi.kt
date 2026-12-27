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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.appIconPainter

/**
 * The Rooster TV Connect button: the rooster logo in a round button with a warm orange
 * shadow, used on the app chrome and in the player toolbar.
 */
@Composable
fun RoosterConnectButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    contentDescription: String = "Rooster TV Connect",
) {
    val glow = Color(0xFFFF7A18)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            glow.copy(alpha = 0.88f),
                            glow.copy(alpha = 0.34f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .size(size * 0.8f)
                .shadow(
                    elevation = size * 0.22f,
                    shape = CircleShape,
                    ambientColor = glow,
                    spotColor = glow,
                )
                .clip(CircleShape)
                .background(Color(0xFF191A1F)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = appIconPainter(AppIconResource.RoosterConnect),
                contentDescription = contentDescription,
                tint = Color.Unspecified,
                modifier = Modifier.size(size * 0.76f),
            )
        }
    }
}

/**
 * Orange bar at the top of the screen while this phone is connected to a TV in full handoff.
 * Tapping the bar opens the Connect sheet, where handoff can be ended or the TV separated.
 */
@Composable
fun ConnectHandoffBarHost(modifier: Modifier = Modifier) {
    val controller = ConnectRuntime.controller
    val ui by controller.ui.collectAsState()
    if (!ui.handoffActive) return
    val receiverName = ui.selectedReceiver?.name?.takeIf { it.isNotBlank() } ?: "Rooster TV"
    val orange = Color(0xFFFF7A18)
    val onOrange = Color(0xFF1F1300)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(orange)
            .statusBarsPadding()
            .clickable { controller.launch { openSheet() } }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = appIconPainter(AppIconResource.RoosterConnect),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Handoff on \u00b7 $receiverName",
            color = onOrange,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = "Manage",
            color = onOrange,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Global entry for Rooster TV Connect: one rooster button that opens the Connect sheet with
 * the stream handoff, Chromecast, AirPlay, paired TVs and the remote. The sheet itself is
 * hosted here too, so it still opens from the player toolbar where [showButton] is false.
 */
@Composable
fun ConnectOverlayHost(modifier: Modifier = Modifier, showButton: Boolean = true) {
    val controller = ConnectRuntime.controller
    val ui by controller.ui.collectAsState()
    var code by remember { mutableStateOf("") }

    DisposableEffect(ui.sheetVisible) {
        if (ui.sheetVisible) controller.startObserving() else controller.stopObserving()
        onDispose { }
    }

    if (showButton) {
        // Keep the rooster below the orange handoff bar while handoff is on.
        Box(modifier = modifier.statusBarsPadding().padding(top = if (ui.handoffActive) 46.dp else 6.dp, end = 10.dp)) {
            RoosterConnectButton(
                onClick = { controller.launch { openSheet() } },
                size = 58.dp,
            )
        }
    }

    if (ui.sheetVisible) {
        Dialog(onDismissRequest = {
            controller.closeSheet()
            controller.stopObserving()
        }) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painter = appIconPainter(AppIconResource.RoosterConnect),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Rooster TV Connect", style = MaterialTheme.typography.titleLarge)
                        }
                        TextButton(onClick = {
                            controller.closeSheet()
                            controller.stopObserving()
                        }) { Text("Close") }
                    }
                    if (ui.busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Working...")
                        }
                    }
                    ui.error?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error)
                    }
                    ui.notice?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))

                    ui.selectedReceiver?.let { connected ->
                        val receiverName = connected.name.ifBlank { "Rooster TV" }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (ui.handoffActive) Color(0xFFFF7A18).copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    if (ui.handoffActive) "Handoff is on \u00b7 $receiverName" else "Handoff is off \u00b7 $receiverName",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    if (ui.handoffActive) "Every play on this phone starts on the TV."
                                    else "Plays stay on this phone. The remote still works.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (ui.handoffActive) {
                                        Button(onClick = { controller.endHandoff() }, enabled = !ui.busy) {
                                            Text("End handoff")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { controller.startHandoff() },
                                            enabled = !ui.busy && !connected.blocked,
                                        ) { Text("Start handoff") }
                                    }
                                    OutlinedButton(
                                        onClick = { controller.launch { separateFromTv() } },
                                        enabled = !ui.busy,
                                    ) { Text("Separate from TV") }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (ui.mode == ConnectMode.Guest) {
                        Text(
                            "Guest access: ${ui.guestLabel ?: "Guest"}. Watch data belongs to your profile.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(onClick = { controller.launch { leaveGuest() } }) {
                            Text("Leave guest mode")
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    Text("Cast from this phone", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Send the phone stream with Chromecast or AirPlay. The TV does not need the Rooster TV app.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { ConnectRuntime.castFromSheet() },
                            enabled = !ui.busy,
                        ) {
                            Icon(Icons.Rounded.Cast, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Chromecast")
                        }
                        OutlinedButton(
                            onClick = { ConnectRuntime.airPlayFromSheet() },
                            enabled = !ui.busy,
                        ) {
                            Icon(Icons.Rounded.Airplay, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AirPlay")
                        }
                    }
                    Spacer(Modifier.height(8.dp))

                    Text("TVs on this account", style = MaterialTheme.typography.titleMedium)
                    Text("TVs signed in to your account connect directly. A guest TV shows an 8-digit code; enter it below.")
                    if (ui.mode == ConnectMode.Account && !ui.signedIn) {
                        Text("Sign in on this phone to find your account TVs automatically.")
                    }
                    if (ui.directory.isEmpty() && ui.mode == ConnectMode.Account) {
                        Text("No account TVs found yet. Open Rooster TV on the TV and sign in there.")
                    }
                    ui.directory.forEach { receiver ->
                        val selected = ui.selectedReceiver?.receiverId == receiver.receiverId
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(receiver.name.ifBlank { "Rooster TV" })
                                val detail = buildString {
                                    append(receiver.platform.ifBlank { "TV" })
                                    if (receiver.presence.isNotBlank()) append(" | ").append(receiver.presence)
                                    append(" | ").append(receiver.status.ifBlank { "unknown" })
                                    if (receiver.blocked) append(" | blocked on this phone")
                                    if (selected) append(" | selected")
                                }
                                Text(detail, style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(
                                onClick = { controller.launch { selectReceiver(receiver) } },
                                enabled = !ui.busy && !receiver.blocked,
                            ) { Text(if (selected) "Connected" else "Connect") }
                        }
                    }
                    if (ui.mode == ConnectMode.Account && ui.signedIn) {
                        TextButton(onClick = { controller.launch { refreshDirectory() } }) { Text("Refresh list") }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("Connect with code", style = MaterialTheme.typography.titleMedium)
                    Text("For a TV that is not signed in, type the 8-digit code shown on the TV or receiver.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = code,
                            onValueChange = { value -> code = value.filter { it.isDigit() }.take(8) },
                            label = { Text("TV code") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { controller.launch { pairGuest(code) } },
                            enabled = !ui.busy && code.length == 8,
                        ) { Text("Connect") }
                    }

                    val selected = ui.selectedReceiver
                    if (selected != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Selected TV: ${selected.name.ifBlank { "Rooster TV" }}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        ui.snapshot?.let { snapshot ->
                            Text("State: ${snapshot.availability.ifBlank { "unknown" }} | revision ${snapshot.revision}")
                            snapshot.current?.let { current ->
                                val title = current.preview?.title?.takeIf { it.isNotBlank() } ?: "TV playback"
                                Text("Now: $title | ${current.state ?: "unknown"} | ${formatConnectTime(current.positionMs)}")
                            }
                            snapshot.occupiedBy?.let { busyBy -> Text("Occupied by: $busyBy") }
                            snapshot.pending?.let { pending ->
                                Text("Request: ${pending.status ?: "pending"}")
                            }
                        }
                        if (ui.waitingForApproval) {
                            Text("Waiting for approval on the TV. The TV keeps playing until someone approves.")
                            val pendingId = ui.snapshot?.pending?.pendingId
                            if (pendingId != null) {
                                TextButton(onClick = { controller.launch { cancelPending() } }) { Text("Cancel request") }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { controller.launch { sendCurrentStream() } },
                                enabled = !ui.busy,
                            ) { Text("Send this stream") }
                            OutlinedButton(
                                onClick = { controller.launch { playUsingTv() } },
                                enabled = !ui.busy,
                            ) { Text("Play using TV") }
                        }
                        ui.localPlayback.title?.let { title ->
                            Text(
                                "Phone item: $title at ${formatConnectTime(ui.localPlayback.positionMs)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (ui.mode == ConnectMode.Guest) {
                            Text(
                                "Play using TV needs approval on the TV. Guest watch data stays with the guest.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text("Rooster TV Remote", style = MaterialTheme.typography.titleMedium)
                    Text("The remote works without playing anything on the phone.")
                    val readyForRemote = ui.selectedReceiver != null
                    if (!readyForRemote) {
                        Text("Select a TV or pair with a code first.")
                    } else {
                        if (ui.mode == ConnectMode.Guest) {
                            // Visitors get playback controls for their own session only; the TV ignores navigation keys from a guest.
                            Text(
                                "Guest remote: playback controls only. Navigation keys are for account phones.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            ) {
                                RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { controller.pressRemote("info") }
                                RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { controller.pressRemote("infoOff") }
                            }
                        } else {
                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                RemoteDpad(onKey = { key -> controller.pressRemote(key) })
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            ) {
                                RemoteIconButton(Icons.Rounded.ArrowBack, "Back", "Back") { controller.pressRemote("back") }
                                RemoteIconButton(Icons.Rounded.Home, "Home", "Home") { controller.pressRemote("appHome") }
                                RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { controller.pressRemote("info") }
                                RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { controller.pressRemote("infoOff") }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.Top,
                        ) {
                            RemoteIconButton(Icons.Rounded.FastRewind, "Back 10 seconds", "-10s") { controller.pressRemote("rewind") }
                            RemoteIconButton(Icons.Rounded.PlayArrow, "Play", "Play", filled = true, size = 54.dp) { controller.pressRemote("play") }
                            RemoteIconButton(Icons.Rounded.Pause, "Pause", "Pause", filled = true, size = 54.dp) { controller.pressRemote("pause") }
                            RemoteIconButton(Icons.Rounded.Stop, "Stop", "Stop", filled = true, size = 54.dp) { controller.pressRemote("stop") }
                            RemoteIconButton(Icons.Rounded.FastForward, "Forward 10 seconds", "+10s") { controller.pressRemote("forward") }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { controller.pressRemote("live") }, enabled = !ui.busy) { Text("Go live") }
                            OutlinedButton(onClick = { controller.launch { cancelNext() } }, enabled = !ui.busy) { Text("Cancel next") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { controller.launch { setRate(0.5) } }, enabled = !ui.busy) { Text("0.5x") }
                            OutlinedButton(onClick = { controller.launch { setRate(1.0) } }, enabled = !ui.busy) { Text("1x") }
                            OutlinedButton(onClick = { controller.launch { setRate(1.5) } }, enabled = !ui.busy) { Text("1.5x") }
                            OutlinedButton(onClick = { controller.launch { setRate(2.0) } }, enabled = !ui.busy) { Text("2x") }
                        }
                        if (ui.snapshot?.allowedActions?.contains("setQuality") == true) {
                            OutlinedButton(
                                onClick = { controller.launch { setQuality("auto") } },
                                enabled = !ui.busy,
                            ) { Text("Auto quality") }
                        }
                        ui.snapshot?.current?.let { current ->
                            if (current.nextOffered) {
                                Text(
                                    "The TV is offering the next episode. It will not advance until the TV confirms.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            current.tracks?.audio?.takeIf { it.isNotEmpty() }?.let { tracks ->
                                Text("Audio track on the TV", style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    tracks.forEach { track ->
                                        val label = track.label?.takeIf { it.isNotBlank() }
                                            ?: track.language?.takeIf { it.isNotBlank() }
                                            ?: track.id
                                        if (track.selected) {
                                            Button(onClick = {}, enabled = false) { Text(label) }
                                        } else {
                                            OutlinedButton(
                                                onClick = { controller.launch { setAudioTrack(track.id) } },
                                                enabled = !ui.busy,
                                            ) { Text(label) }
                                        }
                                    }
                                }
                            }
                            current.tracks?.subtitles?.takeIf { it.isNotEmpty() }?.let { tracks ->
                                Text("Subtitles on the TV", style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = { controller.launch { setSubtitleTrack(null) } },
                                        enabled = !ui.busy,
                                    ) { Text("Off") }
                                    tracks.forEach { track ->
                                        val label = track.label?.takeIf { it.isNotBlank() }
                                            ?: track.language?.takeIf { it.isNotBlank() }
                                            ?: track.id
                                        if (track.selected) {
                                            Button(onClick = {}, enabled = false) { Text(label) }
                                        } else {
                                            OutlinedButton(
                                                onClick = { controller.launch { setSubtitleTrack(track.id) } },
                                                enabled = !ui.busy,
                                            ) { Text(label) }
                                        }
                                    }
                                }
                            }
                        }
                        ui.lastCommand?.let { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
                        if (ui.mode == ConnectMode.Account) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { controller.launch { endGuestSession() } }, enabled = !ui.busy) { Text("End guest session") }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { controller.launch { refreshSnapshot() } }, enabled = !ui.busy && ui.mode == ConnectMode.Account || !ui.busy) { Text("Refresh state") }
                            if (ui.mode == ConnectMode.Account) {
                                OutlinedButton(onClick = { controller.launch { renewLease() } }, enabled = !ui.busy) { Text("Renew control") }
                                OutlinedButton(onClick = { controller.launch { blockThisPhoneOnReceiver() } }, enabled = !ui.busy) { Text("Block this phone") }
                                OutlinedButton(onClick = { controller.launch { removeSelectedReceiver() } }, enabled = !ui.busy) { Text("Remove TV") }
                            }
                        }
                    }
                }
            }
        }
    }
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
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    else "$minutes:${seconds.toString().padStart(2, '0')}"
}
