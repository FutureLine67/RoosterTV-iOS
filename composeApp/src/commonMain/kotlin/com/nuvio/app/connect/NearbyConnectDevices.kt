package com.nuvio.app.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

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
        TextButton(onClick = { onDiscover() }, enabled = !searching) { Text("Refresh") }
        if (!searching && devices.isEmpty() && onFindByAddress != null) {
            TextButton(onClick = onFindByAddress) { Text("Find by local address") }
        }
        if (!searching && connectedName == null && onOpenGuestCode != null) {
            TextButton(onClick = onOpenGuestCode) { Text("Enter TV code") }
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
