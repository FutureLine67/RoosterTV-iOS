package com.nuvio.app.connect

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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

interface ConnectLanPreviewPresenter {
    fun show()
    fun discover()
    fun select(id: String)
    fun pairGuest(code: String)
    fun dismissGuestCode()
    fun openGuestCode()
    fun scanGuestCode()
    fun findByAddress()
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

    fun signedInAccountId(): String? =
        (AuthRepository.state.value as? AuthState.Authenticated)?.takeUnless { it.isAnonymous }?.userId

    // Only the account host receives the login token. Swift and the TV receive
    // the short-lived device credential, which cannot be used to sign in.
    suspend fun requestDeviceCredential(x: String, y: String): String? {
        val payload = buildJsonObject {
            putJsonObject("publicKey") {
                put("kty", "EC")
                put("crv", "P-256")
                put("x", x)
                put("y", y)
            }
        }
        val response = requestAccountProof(payload.toString()) ?: return null
        return Json.parseToJsonElement(response).jsonObject["credential"]?.jsonPrimitive?.contentOrNull
    }

    suspend fun requestRokuAccountProof(): String? =
        requestAccountProof(buildJsonObject { put("mode", "roku-lan-account-v1") }.toString())

    private suspend fun requestAccountProof(payload: String): String? {
        val account = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (account.isAnonymous) return null
        val session = SupabaseProvider.client.auth.currentSessionOrNull() ?: return null
        if (session.user?.id != account.userId) return null
        val response = accountClient.post("https://api.roostertv.app/api/account/device-credential") {
            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
            setBody(TextContent(payload, ContentType.Application.Json))
        }
        if (response.status.value != 200 || AuthRepository.state.value != account) return null
        val text = response.bodyAsText()
        return text.takeIf { it.length <= 4096 }
    }

    fun install(presenter: ConnectLanPreviewPresenter) {
        this.presenter = presenter
    }

    internal fun show() = presenter?.show()
    internal fun discover() = presenter?.discover()
    internal fun select(id: String) = presenter?.select(id)
    internal fun pairGuest(code: String) = presenter?.pairGuest(code)
    internal fun dismissGuestCode() = presenter?.dismissGuestCode()
    internal fun openGuestCode() = presenter?.openGuestCode()
    internal fun scanGuestCode() = presenter?.scanGuestCode()
    internal fun findByAddress() = presenter?.findByAddress()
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
    LaunchedEffect(Unit) { platform.discover() }

    NearbyConnectDevices(
        devices = devices,
        searching = searching,
        connectedName = connectedName,
        guestName = guestName,
        onDiscover = { platform.discover() },
        onShow = { platform.show() },
        onSelect = { platform.select(it) },
        onPairGuest = { platform.pairGuest(it) },
        onDismissGuestCode = { platform.dismissGuestCode() },
        onOpenGuestCode = { platform.openGuestCode() },
        onFindByAddress = { platform.findByAddress() },
        guestCodeActions = {
            TextButton(onClick = { platform.scanGuestCode() }) { Text("Use TV QR photo") }
        },
    )
}
