package com.nuvio.app.connect

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import io.github.jan.supabase.auth.auth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class ConnectLanDevice(val id: String, val name: String)

interface ConnectLanPreviewPresenter {
    fun show()
    fun discover()
    fun select(id: String)
    fun pairGuest(code: String)
    fun scanGuestCode()
}

object ConnectLanPreviewPlatform {
    private var presenter: ConnectLanPreviewPresenter? = null

    internal val devices = MutableStateFlow<List<ConnectLanDevice>>(emptyList())
    internal val searching = MutableStateFlow(false)
    internal val connectedName = MutableStateFlow<String?>(null)
    internal val guestName = MutableStateFlow<String?>(null)

    fun updateDiscovery(devices: List<ConnectLanDevice>, searching: Boolean) {
        this.devices.value = devices
        this.searching.value = searching
    }

    fun updateSelection(connectedName: String?, guestName: String?) {
        this.connectedName.value = connectedName
        this.guestName.value = guestName
    }

    private val accountClient by lazy { createApiHttpClient() }

    // Only the account host receives the login token. Swift and the TV receive
    // the short-lived device credential, which cannot be used to sign in.
    suspend fun requestDeviceCredential(x: String, y: String): String? {
        val account = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (account.isAnonymous) return null
        val session = SupabaseProvider.client.auth.currentSessionOrNull() ?: return null
        if (session.user?.id != account.userId) return null
        val payload = buildJsonObject {
            putJsonObject("publicKey") {
                put("kty", "EC")
                put("crv", "P-256")
                put("x", x)
                put("y", y)
            }
        }
        val response = accountClient.post("https://api.roostertv.app/api/account/device-credential") {
            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
            setBody(TextContent(payload.toString(), ContentType.Application.Json))
        }
        if (response.status.value != 200 || AuthRepository.state.value != account) return null
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject["credential"]?.jsonPrimitive?.contentOrNull
    }

    fun install(presenter: ConnectLanPreviewPresenter) {
        this.presenter = presenter
    }

    internal fun show() = presenter?.show()
    internal fun discover() = presenter?.discover()
    internal fun select(id: String) = presenter?.select(id)
    internal fun pairGuest(code: String) = presenter?.pairGuest(code)
    internal fun scanGuestCode() = presenter?.scanGuestCode()
}

@Composable
internal actual fun ConnectLanPreviewButton() {
    val platform = ConnectLanPreviewPlatform
    if (!ConnectConfig.LAN_ONLY) {
        TextButton(onClick = { platform.show() }) { Text("Local pairing preview") }
        return
    }
    val devices by platform.devices.collectAsState()
    val searching by platform.searching.collectAsState()
    val connectedName by platform.connectedName.collectAsState()
    val guestName by platform.guestName.collectAsState()
    var code by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { platform.discover() }

    ConnectSection(title = "TVs on your local network") {
        if (searching) Text("Looking for RoosterTV devices…")
        else if (devices.isEmpty()) Text("No RoosterTV devices found on this network.")
        devices.forEach { device ->
            TextButton(onClick = { platform.select(device.id) }) { Text(device.name) }
        }
        TextButton(onClick = { platform.discover() }, enabled = !searching) { Text("Refresh") }
        connectedName?.let {
            Text("Connected to $it")
            TextButton(onClick = { platform.show() }) { Text("Open remote") }
        }
    }
    ConnectSection(title = guestName?.let { "Pair with $it" } ?: "Connect with code") {
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text("Guest TV code") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            onClick = {
                platform.pairGuest(code)
                code = ""
            },
            enabled = code.isNotBlank(),
        ) { Text("Connect") }
        TextButton(onClick = { platform.scanGuestCode() }) { Text("Choose QR photo") }
    }
}
