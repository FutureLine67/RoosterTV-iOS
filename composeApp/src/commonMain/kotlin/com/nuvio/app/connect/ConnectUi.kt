package com.nuvio.app.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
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
    val receiver = ui.selectedReceiver
    val receiverName = receiver?.name?.takeIf { it.isNotBlank() } ?: "Rooster TV"
    val receiverOffline = receiver?.status == "offline" || receiver?.presence == "offline"
    val orange = Color(0xFFFF7A18)
    val onOrange = Color(0xFF1F1300)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(orange)
            .statusBarsPadding()
            .clickable(
                role = Role.Button,
                onClickLabel = "Manage Rooster TV Connect handoff",
            ) { controller.launch { openSheet() } }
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
            text = if (receiverOffline) {
                "Handoff on \u00b7 $receiverName \u00b7 TV offline"
            } else {
                "Handoff on \u00b7 $receiverName"
            },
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
    androidx.compose.runtime.LaunchedEffect(controller) {
        while (true) {
            controller.reconcileAnonymousReceipts()
            kotlinx.coroutines.delay(60_000L)
        }
    }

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
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF23252F),
                contentColor = Color.White,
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

                    if (!ui.remoteVisible || ui.selectedReceiver == null) {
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
                                onClick = { controller.launch { if (sendCurrentStream() != null) showRemote() } },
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

                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Rooster TV Remote", style = MaterialTheme.typography.titleMedium)
                    if (ui.remoteVisible) {
                        TextButton(onClick = controller::closeRemote) { Text("Devices and pairing") }
                    }
                    ui.selectedReceiver?.let { receiver ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val offline = receiver.status == "offline" || receiver.presence == "offline"
                            Box(Modifier.size(8.dp).background(
                                if (offline) Color(0xFFE87A6C) else if (ui.handoffActive) Color(0xFFFF7A18) else Color(0xFF49D47C),
                                CircleShape,
                            ))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when {
                                    ui.handoffActive && offline -> "Handoff on · ${receiver.name.ifBlank { "Rooster TV" }} · TV offline"
                                    ui.handoffActive -> "Handoff on · ${receiver.name.ifBlank { "Rooster TV" }}"
                                    offline -> "${receiver.name.ifBlank { "Rooster TV" }} · TV offline"
                                    else -> "${receiver.name.ifBlank { "Rooster TV" }} · Connected"
                                },
                                color = if (ui.handoffActive) Color(0xFFFF7A18) else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    val readyForRemote = ui.selectedReceiver != null
                    if (!readyForRemote) {
                        Text("Select a TV or pair with a code first.")
                    } else {
                        val supportedActions = ui.selectedReceiver?.capabilities?.actions
                            ?: if (ui.mode == ConnectMode.Guest) listOf("setPlaying", "seekTo", "stop", "showInfo", "dismissInfo") else emptyList()
                        val supportedNavigation = ui.selectedReceiver?.capabilities?.navigation.orEmpty()
                        ui.snapshot?.current?.let { current ->
                            val duration = current.durationMs
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF363943)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val artwork = current.preview?.artworkUrl
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Playing item", tint = Color(0xFFFF7A18))
                                    if (artwork != null) {
                                        AsyncImage(
                                            model = artwork,
                                            contentDescription = current.preview?.title ?: "Playing item",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(current.preview?.title ?: "Now playing", style = MaterialTheme.typography.titleSmall)
                                    current.preview?.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                            if ("seekTo" in supportedActions && current.seekable && duration != null && duration > 0L) {
                                var scrubPosition by remember(current.sessionId) { mutableStateOf<Float?>(null) }
                                val position = (scrubPosition ?: current.positionMs.toFloat())
                                    .coerceIn(0f, duration.toFloat())
                                Slider(
                                    value = position,
                                    onValueChange = { scrubPosition = it },
                                    valueRange = 0f..duration.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFFFF7A18),
                                        activeTrackColor = Color(0xFFFF7A18),
                                    ),
                                    onValueChangeFinished = {
                                        val target = scrubPosition?.toLong()
                                        scrubPosition = null
                                        if (target != null) controller.launch { seekTo(target) }
                                    },
                                    enabled = !ui.busy,
                                )
                                Text("${formatConnectTime(position.toLong())} / ${formatConnectTime(duration)}")
                            }
                        }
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
                                if ("showInfo" in supportedActions && ui.snapshot?.current != null) RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { controller.pressRemote("info") }
                                if ("dismissInfo" in supportedActions && ui.snapshot?.current != null) RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { controller.pressRemote("infoOff") }
                            }
                        } else {
                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (supportedNavigation.containsAll(listOf("up", "down", "left", "right", "select"))) {
                                    RemoteDpad(onKey = { key -> controller.pressRemote(key) })
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            ) {
                                if ("back" in supportedNavigation) RemoteIconButton(Icons.Rounded.ArrowBack, "Back", "Back") { controller.pressRemote("back") }
                                if ("appHome" in supportedNavigation) RemoteIconButton(Icons.Rounded.Home, "Home", "Home") { controller.pressRemote("appHome") }
                                if ("showInfo" in supportedActions && ui.snapshot?.current != null) RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { controller.pressRemote("info") }
                                if ("dismissInfo" in supportedActions && ui.snapshot?.current != null) RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { controller.pressRemote("infoOff") }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.Top,
                        ) {
                            if ("seekTo" in supportedActions && ui.snapshot?.current?.seekable == true) {
                                RemoteIconButton(Icons.Rounded.FastRewind, "Back 10 seconds", "-10s") { controller.pressRemote("rewind") }
                            }
                            if ("setPlaying" in supportedActions && ui.snapshot?.current != null) {
                                RemoteIconButton(Icons.Rounded.PlayArrow, "Play", "Play", filled = true, size = 54.dp) { controller.pressRemote("play") }
                                RemoteIconButton(Icons.Rounded.Pause, "Pause", "Pause", filled = true, size = 54.dp) { controller.pressRemote("pause") }
                            }
                            if ("stop" in supportedActions && ui.snapshot?.current != null) {
                                RemoteIconButton(Icons.Rounded.Stop, "Stop", "Stop", filled = true, size = 54.dp) { controller.pressRemote("stop") }
                            }
                            if ("seekTo" in supportedActions && ui.snapshot?.current?.seekable == true) {
                                RemoteIconButton(Icons.Rounded.FastForward, "Forward 10 seconds", "+10s") { controller.pressRemote("forward") }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        if (ui.snapshot?.current != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if ("goLive" in supportedActions && ui.snapshot?.current?.content?.get("kind")?.toString() == "\"live\"") {
                                    OutlinedButton(onClick = { controller.pressRemote("live") }, enabled = !ui.busy) { Text("Go live") }
                                }
                                if ("cancelNext" in supportedActions && ui.snapshot?.current?.nextOffered == true) {
                                    OutlinedButton(onClick = { controller.launch { cancelNext() } }, enabled = !ui.busy) { Text("Cancel next") }
                                }
                            }
                        }
                        if ("setRate" in supportedActions && ui.snapshot?.current != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { controller.launch { setRate(0.5) } }, enabled = !ui.busy) { Text("0.5x") }
                                OutlinedButton(onClick = { controller.launch { setRate(1.0) } }, enabled = !ui.busy) { Text("1x") }
                                OutlinedButton(onClick = { controller.launch { setRate(1.5) } }, enabled = !ui.busy) { Text("1.5x") }
                                OutlinedButton(onClick = { controller.launch { setRate(2.0) } }, enabled = !ui.busy) { Text("2x") }
                            }
                        }
                        if ("setQuality" in supportedActions && ui.snapshot?.current != null) {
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
                            current.tracks?.audio?.takeIf { "setAudioTrack" in supportedActions && it.isNotEmpty() }?.let { tracks ->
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
                            current.tracks?.subtitles?.takeIf { "setSubtitleTrack" in supportedActions && it.isNotEmpty() }?.let { tracks ->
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
                    AccountLiveHistorySection(ui)
                    GuestHistorySection()
                }
            }
        }
    }
}

@Composable
private fun AccountLiveHistorySection(ui: ConnectUiState) {
    if (ui.mode != ConnectMode.Account || !ui.signedIn) return
    val active by com.nuvio.app.features.profiles.ProfileRepository.state.collectAsState()
    val profile = active.activeProfile ?: return
    if (ui.accountLiveHistoryProfileId != profile.profileIndex ||
        ui.accountLiveHistoryProfileKey != profile.id) return
    val items = ui.accountLiveHistory.sortedByDescending { it.lastWatchedMs }.take(8)
    if (items.isEmpty()) return
    val channelNames = com.nuvio.app.features.livetv.data.LiveTvRepository.displayChannels.value
        .associate { it.key to it.name }
    Spacer(Modifier.height(12.dp))
    Text("TV watch history", style = MaterialTheme.typography.titleSmall)
    items.forEach { item ->
        val content = item.content
        val channel = content.stationId?.let { channelNames[it] ?: it } ?: "Live TV"
        val program = content.programRef?.takeIf { it.isNotBlank() }?.take(80)
        Text(
            if (item.kind == "catchup") "Catch-up · $channel${program?.let { " · $it" } ?: ""}"
            else "Live · $channel",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun GuestHistorySection() {
    val auth by com.nuvio.app.core.auth.AuthRepository.state.collectAsState()
    val currentAuth = auth
    if (currentAuth !is com.nuvio.app.core.auth.AuthState.Unauthenticated &&
        !(currentAuth is com.nuvio.app.core.auth.AuthState.Authenticated && currentAuth.isAnonymous)) return
    val revision by ConnectAnonymousLocalHistory.revision.collectAsState()
    val profileState by com.nuvio.app.features.profiles.ProfileRepository.state.collectAsState()
    val profileId = profileState.activeProfile?.profileIndex ?: return
    val profileKey = profileState.activeProfile?.id.orEmpty()
    val items = remember(profileId, profileKey, revision) {
        ConnectAnonymousLocalHistory.items(profileId).take(5)
    }
    if (items.isEmpty()) return
    Spacer(Modifier.height(12.dp))
    Text("Guest watch history", style = MaterialTheme.typography.titleSmall)
    items.forEach { item ->
        val content = item.receipt.content
        val identity = item.receipt.preview?.title?.takeIf { it.isNotBlank() } ?: when (content.kind) {
            "episode" -> "${content.catalogId ?: "Show"} · S${content.season ?: 0} E${content.episode ?: 0}"
            "movie" -> content.catalogId ?: "Movie"
            "catchup" -> content.programRef ?: content.stationId ?: "Catch-up"
            else -> content.stationId ?: "Live TV"
        }
        Text(
            "${content.kind.replaceFirstChar { it.uppercase() }} · $identity",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A round D-pad: arrow keys around a center OK key, as on a physical TV remote. */
@Composable
private fun RemoteDpad(onKey: (String) -> Unit) {
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragSteps by remember { mutableStateOf(0) }
    val gestureKey by rememberUpdatedState(onKey)
    Box(modifier = Modifier.size(204.dp).pointerInput(Unit) {
        detectDragGestures(
            onDragStart = { dragOffset = Offset.Zero; dragSteps = 0 },
            onDragEnd = {
                if (dragSteps == 0 && dragOffset.getDistance() > 24.dp.toPx()) {
                    gestureKey(if (kotlin.math.abs(dragOffset.x) > kotlin.math.abs(dragOffset.y)) {
                        if (dragOffset.x > 0) "right" else "left"
                    } else {
                        if (dragOffset.y > 0) "down" else "up"
                    })
                }
                dragOffset = Offset.Zero
                dragSteps = 0
            },
            onDrag = { change, amount ->
                dragOffset += amount
                val step = 44.dp.toPx()
                while (dragSteps < 8 && (kotlin.math.abs(dragOffset.x) >= step || kotlin.math.abs(dragOffset.y) >= step)) {
                    if (kotlin.math.abs(dragOffset.x) >= kotlin.math.abs(dragOffset.y)) {
                        val positive = dragOffset.x > 0f
                        gestureKey(if (positive) "right" else "left")
                        dragOffset = Offset(dragOffset.x - (if (positive) step else -step), dragOffset.y)
                    } else {
                        val positive = dragOffset.y > 0f
                        gestureKey(if (positive) "down" else "up")
                        dragOffset = Offset(dragOffset.x, dragOffset.y - (if (positive) step else -step))
                    }
                    dragSteps++
                }
                change.consume()
            },
        )
    }) {
        Box(
            modifier = Modifier
                .size(204.dp)
                .clip(CircleShape)
                .background(Color(0xFF4B4E59)),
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
                .background(Color(0xFFFF7A18))
                .clickable { onKey("select") },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "OK",
                color = Color.White,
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
                    if (filled) Color(0xFFFF7A18) else Color(0xFF4B4E59)
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = Color.White,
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
