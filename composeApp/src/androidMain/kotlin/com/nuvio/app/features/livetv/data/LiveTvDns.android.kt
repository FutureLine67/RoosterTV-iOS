package com.nuvio.app.features.livetv.data

import com.nuvio.app.core.network.NetworkErrorInterceptor
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.profiles.ProfileStorage
import com.nuvio.vpn.android.VpnHttpClient
import com.nuvio.vpn.android.VpnPlaybackProtection
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

internal actual object LiveTvDns {
    actual val supported: Boolean = true
    actual fun current(): DnsChoice = ForkDns.choice
    actual fun set(value: DnsChoice) = ForkDns.set(value)
    actual fun noteChannels(channels: List<LiveChannel>) = ForkDns.addProviderHosts(channels.map { it.url })
}

internal actual suspend fun <T> withXtreamHttpClient(request: suspend (HttpClient) -> T): T =
    withContext(Dispatchers.IO) {
        initializeRefreshVpnProfile()
        val entry = XtreamHttpClients.acquire()
        try { request(entry.client) }
        finally { XtreamHttpClients.release(entry) }
    }

/** Scheduled Live TV work can run before the activity restores the selected profile. */
internal fun initializeRefreshVpnProfile() {
    if (VpnPlaybackProtection.activeUserProfile() > 0) return
    val context = RecordingPlatform.context() ?: return
    VpnPlaybackProtection.initializeActiveUserProfile(ProfileStorage.savedActiveProfileForBackground(context))
}

private object XtreamHttpClients {
    private val transport = VpnHttpClient.wrapForRefresh(
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .dns(ForkDns.provider)
            .addInterceptor(NetworkErrorInterceptor())
            .build(),
    )

    class Entry(val transport: OkHttpClient, val client: HttpClient) {
        var users = 0
    }

    private var current: Entry? = null

    @Synchronized fun acquire(): Entry {
        val routed = transport.routedClient()
        val previous = current
        val entry = if (previous != null && previous.transport === routed) previous else {
            // A redirect or streaming response may still be using the old Ktor client.
            // Ktor owns and shuts down this executor. VPN updates can still cancel its calls.
            val dispatcher = Dispatcher()
            VpnHttpClient.registerDerivedDispatcher(routed, dispatcher)
            Entry(routed, xtreamHttpClient(routed, dispatcher)).also {
                current = it
                if (previous != null && previous.users == 0) previous.client.close()
            }
        }
        entry.users++
        return entry
    }

    @Synchronized fun release(entry: Entry) {
        entry.users--
        if (entry !== current && entry.users == 0) entry.client.close()
    }
}

/** Ktor handles redirects, per-request timeouts and streaming with the selected route's client. */
private fun xtreamHttpClient(transport: OkHttpClient, dispatcher: Dispatcher): HttpClient = HttpClient(OkHttp) {
    followRedirects = true
    expectSuccess = false
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 30_000
    }
    install(HttpRedirect) { allowHttpsDowngrade = true }
    engine {
        preconfigured = transport
        config { dispatcher(dispatcher) }
    }
}
