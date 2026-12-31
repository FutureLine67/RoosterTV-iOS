package com.nuvio.app.connect

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio

data class ConnectLanDevice(val id: String, val name: String, val onAccount: Boolean)

@Composable
internal fun NearbyConnectDevices(
    devices: List<ConnectLanDevice>,
    searching: Boolean,
    connectedName: String?,
    guestName: String?,
    onDiscover: () -> Unit,
    onShow: () -> Unit,
    onSelect: (String) -> Unit,
    onPairGuest: (String) -> Unit,
    onDismissGuestCode: () -> Unit,
    onOpenGuestCode: (() -> Unit)? = null,
    onFindByAddress: (() -> Unit)? = null,
    guestCodeActions: (@Composable ((String) -> Unit) -> Unit)? = null,
) {
    NearbyConnectSection(title = "TVs on your local network") {
        if (searching) Text("Looking for RoosterTV devices…")
        else if (devices.isEmpty()) Text("No RoosterTV devices found on this network.")
        NearbyConnectAction("Refresh", onClick = onDiscover, enabled = !searching)
        if (!searching && devices.isEmpty() && onFindByAddress != null) {
            NearbyConnectAction("Find by local address", onClick = onFindByAddress)
        }
        if (!searching && connectedName == null && onOpenGuestCode != null) {
            NearbyConnectAction("Enter TV code", onClick = onOpenGuestCode)
        }
        connectedName?.let {
            Text("Connected to $it")
            TextButton(onClick = { onShow() }) { Text("Open remote") }
        }
    }
    if (!searching && devices.isNotEmpty()) {
        val accountDevices = devices.filter { it.onAccount }
        val otherDevices = devices.filterNot { it.onAccount }
        NearbyConnectSection(title = "On your account") {
            if (accountDevices.isEmpty()) Text("No nearby devices on your account.")
            accountDevices.forEach { device ->
                TextButton(onClick = { onSelect(device.id) }) { Text(device.name) }
            }
        }
        NearbyConnectSection(title = "Other devices") {
            if (otherDevices.isEmpty()) Text("No other nearby devices.")
            otherDevices.forEach { device ->
                TextButton(onClick = { onSelect(device.id) }) { Text(device.name) }
            }
        }
    }
    guestName?.let { name ->
        var code by remember(name) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onDismissGuestCode() },
            title = { Text("Pair with $name") },
            text = {
                Column {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Code shown on the TV") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    guestCodeActions?.invoke { code = it }
                }
            },
            confirmButton = {
                TextButton(onClick = { onPairGuest(code) }, enabled = code.isNotBlank()) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { onDismissGuestCode() }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun NearbyConnectAction(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val colors = MaterialTheme.nuvio.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.focusBackground,
            contentColor = colors.textPrimary,
        ),
        border = BorderStroke(1.dp, if (enabled) colors.borderSelected else colors.borderStrong),
    ) {
        Text(label)
    }
}

@Composable
private fun NearbyConnectSection(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
