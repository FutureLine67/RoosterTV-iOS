package com.nuvio.app.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.nuvio
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The rooster logo in a round button for the app chrome and player toolbar.
 */
@Composable
fun RoosterConnectButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    contentDescription: String = "Rooster TV Connect",
) {
    val colors = MaterialTheme.nuvio.colors
    val glow = colors.accent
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
                .background(colors.surfaceElevated),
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

internal val LocalOnHandoffBarHeightChanged = staticCompositionLocalOf<((Double) -> Unit)?> { null }

/**
 * Handoff bar at the top of the screen while this phone is connected to a TV in full handoff.
 * Tapping the bar opens the Connect sheet, where handoff can be ended or the TV separated.
 */
@Composable
fun ConnectHandoffBarHost(modifier: Modifier = Modifier) {
    val controller = ConnectRuntime.controller
    val ui by controller.ui.collectAsState()
    val onHeightChanged = LocalOnHandoffBarHeightChanged.current
    val density = LocalDensity.current
    var barHeight by remember(ui.showHandoffBar) { mutableStateOf(0.dp) }
    LaunchedEffect(onHeightChanged, barHeight) {
        onHeightChanged?.invoke(barHeight.value.toDouble())
    }
    if (!ui.showHandoffBar) return
    val receiverName = ui.selectedReceiver?.let(ui::receiverDisplayName) ?: "Rooster TV"
    val colors = MaterialTheme.nuvio.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
            .statusBarsPadding()
            // Native controls already start at the safe area.
            .onSizeChanged { size ->
                barHeight = with(density) { size.height.toDp() }
            }
            .background(colors.accent)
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
            text = if (ui.receiverReconnecting) "Reconnecting · $receiverName" else "Handoff on · $receiverName",
            color = colors.onAccent,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = "Manage",
            color = colors.onAccent,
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

    if (showButton) {
        // Keep the rooster below the orange handoff bar while handoff is on.
        Box(modifier = modifier.statusBarsPadding().padding(top = if (ui.showHandoffBar) 46.dp else 6.dp, end = 10.dp)) {
            RoosterConnectButton(
                onClick = { controller.launch { openSheet() } },
                size = 58.dp,
            )
        }
    }

    if (ui.sheetVisible) {
        Dialog(
            onDismissRequest = controller::closeSheet,
            properties = DialogProperties(usePlatformDefaultWidth = !ui.remoteVisible),
        ) {
            ConnectSheet(controller, ui, code, onCodeChange = { code = it })
        }
    }
}

@Composable
internal fun ConnectSheet(
    controller: ConnectController,
    ui: ConnectUiState,
    code: String,
    onCodeChange: (String) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    var editingId by remember { mutableStateOf<String?>(null) }
    val selected = ui.selectedReceiver
    val visibleReceivers = if (selected == null) {
        ui.directory
    } else {
        val connected = ui.directory.firstOrNull { it.receiverId == selected.receiverId } ?: selected
        listOf(connected) + ui.directory.filterNot { it.receiverId == selected.receiverId }
    }
    val connectScroll = rememberScrollState()
    val pageScroll = if (ui.remoteVisible) rememberScrollState() else connectScroll
    val editingReceiver = ui.directory.firstOrNull { it.receiverId == editingId }
        ?.takeIf { ui.mode == ConnectMode.Account && ui.signedIn }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = colors.background,
        contentColor = colors.textPrimary,
        border = BorderStroke(1.dp, colors.borderStrong),
        modifier = if (ui.remoteVisible) {
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.96f).fillMaxHeight(0.94f)
        } else {
            Modifier.fillMaxWidth().heightIn(max = 660.dp)
        },
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().background(colors.surfaceElevated)
                    .padding(start = 16.dp, top = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (ui.remoteVisible) {
                    FilledTonalIconButton(
                        onClick = controller::closeRemote,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = colors.surfaceCard,
                            contentColor = colors.textPrimary,
                        ),
                    ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to Connect") }
                } else {
                    Icon(
                        painter = appIconPainter(AppIconResource.RoosterConnect),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Text(
                    if (ui.remoteVisible) "Rooster TV Remote" else "Rooster TV Connect",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalIconButton(
                    onClick = controller::closeSheet,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = colors.surfaceCard,
                        contentColor = colors.textPrimary,
                    ),
                ) { Icon(Icons.Rounded.Close, contentDescription = "Close Connect") }
            }
            HorizontalDivider(color = colors.borderStrong)
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(pageScroll).padding(16.dp),
            ) content@ {
                if (!ConnectConfig.LAN_ONLY) ConnectLanPreviewButton()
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
                if (ui.remoteVisible) {
                    ConnectRemoteContent(controller, ui)
                    return@content
                }
                Spacer(Modifier.height(8.dp))

                ConnectSection(title = "Cast from this phone") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CastTile(
                            icon = Icons.Rounded.Cast,
                            title = "Chromecast",
                            enabled = !ui.busy,
                            modifier = Modifier.weight(1f),
                            onClick = { ConnectRuntime.castFromSheet() },
                        )
                        CastTile(
                            icon = Icons.Rounded.Airplay,
                            title = "AirPlay",
                            enabled = !ui.busy,
                            modifier = Modifier.weight(1f),
                            onClick = ConnectRuntime::airPlayFromSheet,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (ConnectConfig.LAN_ONLY) {
                    ConnectLanPreviewButton()
                    return@content
                }

                Text(
                    if (ui.mode == ConnectMode.Guest) "Guest TV" else "TVs on this account",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (ui.mode == ConnectMode.Account && !ui.signedIn) {
                    Text("Sign in on this phone to find your account TVs automatically.")
                }
                if (visibleReceivers.isEmpty() && ui.mode == ConnectMode.Account && ui.signedIn && !ui.busy) {
                    Text("No reachable TVs. Open Rooster TV on a TV signed in to this account.")
                }
                visibleReceivers.forEach { receiver ->
                    val isSelected = selected?.receiverId == receiver.receiverId
                    val canEdit = ui.mode == ConnectMode.Account && ui.signedIn &&
                        ui.directory.any { it.receiverId == receiver.receiverId }
                    TvCard(
                        name = ui.receiverDisplayName(receiver),
                        receiver = if (isSelected && ui.controllerBlocked) receiver.copy(blocked = true) else receiver,
                        selected = isSelected,
                        reconnecting = isSelected && ui.receiverReconnecting,
                        enabled = !ui.busy,
                        onConnect = { controller.launch { selectReceiver(receiver) } },
                        onEdit = if (canEdit) { { editingId = receiver.receiverId } } else null,
                        onOpenRemote = if (isSelected) controller::showRemote else null,
                        onDisconnect = { controller.launch { separateFromTv() } },
                    )
                }
                if (ui.mode == ConnectMode.Account && ui.signedIn) {
                    ConnectAction(onClick = { controller.launch { refreshDirectory() } }, enabled = !ui.busy) { Text("Refresh list") }
                }
                Spacer(Modifier.height(12.dp))

                selected?.let { connected ->
                    val receiverName = ui.receiverDisplayName(connected)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (ui.handoffActive) colors.focusBackground else colors.surfaceCard,
                        contentColor = colors.textPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                when {
                                    ui.controllerBlocked -> "TV access blocked · $receiverName"
                                    ui.receiverReconnecting -> "Reconnecting · $receiverName"
                                    ui.handoffActive -> "Handoff is on · $receiverName"
                                    else -> "Handoff is off · $receiverName"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                when {
                                    ui.controllerBlocked -> "Plays stay on this phone."
                                    ui.receiverReconnecting -> "The TV is temporarily unreachable. Trying again automatically."
                                    ui.handoffActive -> "Every play on this phone starts on the TV."
                                    else -> "Plays stay on this phone. The remote still works."
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (ui.handoffEnabled) {
                                    Button(onClick = { controller.endHandoff() }, enabled = !ui.busy) {
                                        Text("End handoff")
                                    }
                                } else {
                                    ConnectAction(
                                        onClick = { controller.startHandoff() },
                                        enabled = !ui.busy && !ui.controllerBlocked && !ui.receiverReconnecting,
                                    ) { Text("Start handoff") }
                                }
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
                    ConnectAction(onClick = { controller.launch { leaveGuest() } }) {
                        Text("Leave guest mode")
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (selected == null) {
                    ConnectSection(title = "Connect with code") {
                        Text(
                            "Enter the 8-digit code shown on the TV.",
                            color = colors.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = code,
                                onValueChange = { value -> onCodeChange(value.filter { it in '0'..'9' }.take(8)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                label = { Text("TV code") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { controller.launch { pairGuest(code) } },
                                enabled = !ui.busy && code.length == 8,
                            ) { Text("Connect") }
                        }
                    }
                }

                if (selected != null && !ui.receiverReconnecting && !ui.controllerBlocked) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Selected TV: ${ui.receiverDisplayName(selected)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ui.snapshot?.let { snapshot ->
                        Text("State: ${snapshot.availability.ifBlank { "unknown" }} | revision ${snapshot.revision}")
                        snapshot.occupiedBy?.let { busyBy -> Text("Occupied by: $busyBy") }
                        snapshot.pending?.let { pending ->
                            Text("Request: ${pending.status ?: "pending"}")
                        }
                    }
                    if (ui.waitingForApproval) {
                        Text("Waiting for approval on the TV. The TV keeps playing until someone approves.")
                        val pendingId = ui.snapshot?.pending?.pendingId
                        if (pendingId != null) {
                            ConnectAction(onClick = { controller.launch { cancelPending() } }) { Text("Cancel request") }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { controller.launch { sendCurrentStream() } },
                            enabled = !ui.busy,
                        ) { Text("Send this stream") }
                        ConnectAction(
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
        }
    }

    if (editingReceiver != null) {
        EditTvDialog(
            receiver = editingReceiver,
            customName = ui.receiverNames[editingReceiver.receiverId],
            onDismiss = { editingId = null },
            onSave = { name ->
                controller.setReceiverName(editingReceiver.receiverId, name)
                editingId = null
            },
        )
    }
}

@Composable
private fun ColumnScope.ConnectRemoteContent(controller: ConnectController, ui: ConnectUiState) {
    val colors = MaterialTheme.nuvio.colors
    val selected = ui.selectedReceiver
    if (selected != null) {
        Text(ui.receiverDisplayName(selected), style = MaterialTheme.typography.titleMedium)
    }
    if (selected == null) {
        Text("Select a TV or pair with a code first.")
    } else if (ui.controllerBlocked || ui.receiverReconnecting) {
        Text(if (ui.controllerBlocked) "This phone is blocked on the TV." else "Remote controls will return when the TV reconnects.")
    } else {
        RemotePlaybackPanel(
            receiverId = selected.receiverId,
            snapshot = ui.snapshot,
            loading = ui.busy,
            enabled = !selected.blocked && !ui.controllerBlocked,
            onKey = controller::pressRemote,
            onSeek = controller::scrubRemote,
        )
        Spacer(Modifier.height(12.dp))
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
                RemoteDpad(receiverId = selected.receiverId, onKey = controller::pressRemote)
            }
            Text(
                "Swipe or tap the arrows to move. Tap OK to select.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp, bottom = 12.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RemoteIconButton(Icons.Rounded.ArrowBack, "Back", "Back") { controller.pressRemote("back") }
                RemoteIconButton(Icons.Rounded.Home, "Home", "Home") { controller.pressRemote("appHome") }
                RemoteIconButton(Icons.Rounded.Info, "Info", "Info") { controller.pressRemote("info") }
                RemoteIconButton(Icons.Rounded.Close, "Close info", "Hide info") { controller.pressRemote("infoOff") }
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ConnectAction(onClick = { controller.pressRemote("live") }, enabled = !ui.busy) { Text("Go live") }
            ConnectAction(onClick = { controller.launch { cancelNext() } }, enabled = !ui.busy) { Text("Cancel next") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ConnectAction(onClick = { controller.launch { setRate(0.5) } }, enabled = !ui.busy) { Text("0.5x") }
            ConnectAction(onClick = { controller.launch { setRate(1.0) } }, enabled = !ui.busy) { Text("1x") }
            ConnectAction(onClick = { controller.launch { setRate(1.5) } }, enabled = !ui.busy) { Text("1.5x") }
            ConnectAction(onClick = { controller.launch { setRate(2.0) } }, enabled = !ui.busy) { Text("2x") }
        }
        if (ui.snapshot?.allowedActions?.contains("setQuality") == true) {
            ConnectAction(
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tracks.forEach { track ->
                        val label = track.label?.takeIf { it.isNotBlank() }
                            ?: track.language?.takeIf { it.isNotBlank() }
                            ?: track.id
                        if (track.selected) {
                            Button(onClick = {}, enabled = false) { Text(label) }
                        } else {
                            ConnectAction(
                                onClick = { controller.launch { setAudioTrack(track.id) } },
                                enabled = !ui.busy,
                            ) { Text(label) }
                        }
                    }
                }
            }
            current.tracks?.subtitles?.takeIf { it.isNotEmpty() }?.let { tracks ->
                Text("Subtitles on the TV", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConnectAction(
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
                            ConnectAction(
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ConnectAction(onClick = { controller.launch { endGuestSession() } }, enabled = !ui.busy) { Text("End guest session") }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ConnectAction(onClick = { controller.launch { refreshSnapshot() } }, enabled = !ui.busy) { Text("Refresh state") }
            if (ui.mode == ConnectMode.Account) {
                ConnectAction(onClick = { controller.launch { renewLease() } }, enabled = !ui.busy) { Text("Renew control") }
                ConnectAction(onClick = { controller.launch { blockThisPhoneOnReceiver() } }, enabled = !ui.busy) { Text("Block this phone") }
                ConnectAction(onClick = { controller.launch { removeSelectedReceiver() } }, enabled = !ui.busy) { Text("Remove TV") }
            }
        }
    }
}

@Composable
internal fun RemotePlaybackPanel(
    receiverId: String,
    snapshot: ConnectSnapshot?,
    enabled: Boolean,
    loading: Boolean = false,
    onKey: (String) -> Unit,
    onSeek: (Long, ConnectActiveSession) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val current = snapshot?.current?.takeUnless { it.state == "ended" }
    val sessionId = current?.sessionId
    val itemId = current?.itemId
    val canControl = enabled && sessionId != null && itemId != null
    val status = current?.state
    val canSeek = canControl && current.seekable
    val duration = current?.durationMs?.takeIf { it > 0L }
    var scrubPosition by remember(receiverId, sessionId, itemId, duration) { mutableStateOf<Long?>(null) }
    val position = scrubPosition ?: current?.positionMs?.coerceAtLeast(0L) ?: 0L
    val playPauseAction = current?.playPauseAction

    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceCard,
        contentColor = colors.textPrimary,
        border = BorderStroke(1.dp, colors.borderStrong),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("Now playing", color = colors.accent, style = MaterialTheme.typography.labelLarge)
            if (current == null) {
                Text(
                    when {
                        snapshot != null -> "Nothing is playing on this TV."
                        loading -> "Checking what’s playing…"
                        else -> "TV playback status unavailable."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val artworkUrl = ConnectIds.artworkUrl(current.preview?.artworkUrl)
                    var artworkLoaded by remember(artworkUrl) { mutableStateOf(false) }
                    Box(
                        modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(colors.surfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!artworkLoaded) {
                            Icon(
                                if (current.mediaKind == "movie") Icons.Rounded.Movie else Icons.Rounded.Tv,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        if (artworkUrl != null) {
                            AsyncImage(
                                model = artworkUrl,
                                contentDescription = null,
                                contentScale = if (current.mediaKind == "live") ContentScale.Fit else ContentScale.Crop,
                                modifier = Modifier.matchParentSize(),
                                onSuccess = { artworkLoaded = true },
                                onError = { artworkLoaded = false },
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(current.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        current.preview?.subtitle?.takeIf { it.isNotBlank() }?.let {
                            Text(it, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        if (!status.isNullOrBlank()) {
                            Text(
                                status.replaceFirstChar { it.uppercase() },
                                color = colors.textSecondary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                if (duration != null) {
                    val sliderState = remember(receiverId, sessionId, itemId, duration) { SliderState() }
                    sliderState.value = (position.toDouble() / duration).coerceIn(0.0, 1.0).toFloat()
                    Slider(
                        state = sliderState,
                        onValueChange = { fraction -> scrubPosition = (fraction.toDouble() * duration).roundToLong() },
                        onValueChangeFinished = {
                            val target = scrubPosition
                            scrubPosition = null
                            if (target != null && sessionId != null && itemId != null) {
                                onSeek(target, ConnectActiveSession(receiverId, sessionId, itemId))
                            }
                        },
                        enabled = canSeek,
                        modifier = Modifier.semantics { contentDescription = "TV playback position" },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatConnectTime(position.coerceAtMost(duration)), style = MaterialTheme.typography.labelSmall)
                        Text(formatConnectTime(duration), style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    Text(formatConnectTime(position), style = MaterialTheme.typography.labelSmall)
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RemoteIconButton(Icons.Rounded.FastRewind, "Back 10 seconds", "−10s", enabled = canSeek) { onKey("rewind") }
                    val pause = playPauseAction == "pause"
                    val playPauseLabel = if (pause) "Pause" else "Play"
                    RemoteIconButton(
                        if (pause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        playPauseLabel,
                        playPauseLabel,
                        highlighted = true,
                        enabled = canControl && playPauseAction != null,
                    ) { playPauseAction?.let(onKey) }
                    RemoteIconButton(Icons.Rounded.Stop, "Stop", "Stop", iconTint = colors.danger, enabled = canControl) { onKey("stop") }
                    RemoteIconButton(Icons.Rounded.FastForward, "Forward 10 seconds", "+10s", enabled = canSeek) { onKey("forward") }
                }
            }
        }
    }
}

@Composable
internal fun ConnectSection(title: String, content: @Composable () -> Unit) {
    val colors = MaterialTheme.nuvio.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceElevated,
        contentColor = colors.textPrimary,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun CastTile(
    icon: ImageVector,
    title: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.focusBackground,
            contentColor = colors.textPrimary,
        ),
        border = BorderStroke(1.dp, colors.borderSelected),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 0.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(title)
        }
    }
}

@Composable
private fun ConnectAction(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.overlayHover.compositeOver(colors.surfaceCard),
            contentColor = colors.textPrimary,
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 0.dp),
        border = BorderStroke(1.dp, colors.borderStrong),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
private fun TvCard(
    name: String,
    receiver: ReceiverSummary,
    selected: Boolean,
    reconnecting: Boolean,
    enabled: Boolean,
    onConnect: () -> Unit,
    onEdit: (() -> Unit)?,
    onOpenRemote: (() -> Unit)?,
    onDisconnect: () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val status = when {
        receiver.blocked -> "Blocked on this phone"
        reconnecting -> "Reconnecting"
        receiver.presence == "offline" || receiver.status == "offline" -> "Offline"
        receiver.status == "available" -> "Available"
        receiver.status.isNotBlank() -> receiver.status.replaceFirstChar { it.uppercase() }
        receiver.presence.isNotBlank() -> receiver.presence.replaceFirstChar { it.uppercase() }
        else -> "Status unknown"
    }
    val statusColor = when (status) {
        "Available", "Online" -> colors.success
        "Blocked on this phone" -> colors.danger
        else -> colors.textSecondary
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) colors.focusBackground else colors.surfaceCard,
        contentColor = colors.textPrimary,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.borderDefault),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(42.dp)
                        .background(colors.surfaceElevated, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Tv, contentDescription = null, tint = colors.accent)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (selected) "Connected · $status" else status,
                        color = statusColor,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (onOpenRemote != null) {
                Button(
                    onClick = onOpenRemote,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 56.dp),
                ) {
                    Text(
                        "Open Remote",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Button(
                    onClick = onDisconnect,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFB3261E),
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) { Text("Disconnect") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!selected) {
                    Button(onClick = onConnect, enabled = enabled) { Text("Connect") }
                }
                if (onEdit != null) {
                    ConnectAction(onClick = onEdit, enabled = enabled) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Edit name")
                    }
                }
            }
        }
    }
}

@Composable
private fun EditTvDialog(receiver: ReceiverSummary, customName: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var name by remember(receiver.receiverId) { mutableStateOf(customName ?: receiver.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.nuvio.colors.surfaceDialog,
        title = { Text("Edit TV name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This name is saved on this phone.")
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_RECEIVER_NAME_LENGTH) },
                    label = { Text("TV name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (customName != null) {
                    TextButton(onClick = { onSave(null) }) { Text("Restore original name") }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank() && name.length <= MAX_RECEIVER_NAME_LENGTH) {
                Text("Save")
            }
        },
        dismissButton = { ConnectAction(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun RemoteDpad(receiverId: String, onKey: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.nuvio.colors
    val sendKey by rememberUpdatedState(onKey)
    Box(
        modifier = modifier
            .size(208.dp)
            .background(colors.focusBackground, CircleShape)
            .border(2.dp, colors.borderSelected, CircleShape)
            .pointerInput(receiverId) {
                val firstStep = 24.dp.toPx()
                val repeatStep = 42.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var anchor = down.position
                    var swiping = false
                    var sentStep = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.any { it.id != down.id && it.pressed }) break
                        if (swiping) change.consume()
                        if (!change.pressed || (!swiping && change.isConsumed)) break
                        val delta = change.position - anchor
                        // Claim drags before the enclosing scroll column or a key sees the move.
                        if (!swiping && delta.getDistance() >= viewConfiguration.touchSlop) {
                            swiping = true
                            change.consume()
                        }
                        val distance = if (sentStep) repeatStep else firstStep
                        if (swiping && maxOf(abs(delta.x), abs(delta.y)) >= distance) {
                            sendKey(swipeDirection(delta))
                            anchor = change.position
                            sentStep = true
                        }
                    }
                }
            }
            .padding(5.dp),
    ) {
        DpadKey(Icons.Rounded.KeyboardArrowUp, "Up", Modifier.align(Alignment.TopCenter)) { onKey("up") }
        DpadKey(Icons.Rounded.KeyboardArrowDown, "Down", Modifier.align(Alignment.BottomCenter)) { onKey("down") }
        DpadKey(Icons.Rounded.KeyboardArrowLeft, "Left", Modifier.align(Alignment.CenterStart)) { onKey("left") }
        DpadKey(Icons.Rounded.KeyboardArrowRight, "Right", Modifier.align(Alignment.CenterEnd)) { onKey("right") }
        RemoteKey(
            modifier = Modifier.align(Alignment.Center),
            size = 68.dp,
            highlighted = true,
            onClick = { onKey("select") },
        ) {
            Text("OK", color = it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

private fun swipeDirection(delta: Offset): String = if (abs(delta.x) > abs(delta.y)) {
    if (delta.x > 0) "right" else "left"
} else {
    if (delta.y > 0) "down" else "up"
}

@Composable
private fun DpadKey(icon: ImageVector, description: String, modifier: Modifier, onClick: () -> Unit) {
    RemoteKey(modifier = modifier, size = 52.dp, onClick = onClick) { ink ->
        Icon(icon, contentDescription = description, tint = ink, modifier = Modifier.size(30.dp))
    }
}

@Composable
private fun RemoteIconButton(
    icon: ImageVector,
    description: String,
    label: String,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    iconTint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        RemoteKey(size = 46.dp, highlighted = highlighted, enabled = enabled, onClick = onClick) { ink ->
            val tint = if (enabled && iconTint != Color.Unspecified) iconTint else ink
            Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(24.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun RemoteKey(
    size: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    content: @Composable (Color) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val accented = enabled && highlighted
    val face = if (accented) colors.accent else colors.surfaceCard
    val gradient = Brush.verticalGradient(listOf(
        if (pressed) face else lerp(face, Color.White, 0.12f),
        lerp(face, Color.Black, if (pressed) 0.25f else 0.13f),
    ))
    Box(
        modifier = modifier.size(size)
            .shadow(if (pressed) 0.dp else 4.dp, CircleShape)
            .clip(CircleShape)
            .background(gradient)
            .border(1.dp, if (accented) face else colors.borderStrong, CircleShape)
            .clickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val ink = if (accented) colors.onAccent else colors.textPrimary
        content(ink.copy(alpha = if (enabled) 1f else 0.38f))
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
