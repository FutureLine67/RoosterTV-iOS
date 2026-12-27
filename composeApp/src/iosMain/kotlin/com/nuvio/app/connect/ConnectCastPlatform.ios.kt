package com.nuvio.app.connect

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Swift owns the SDKs and their process lifetime; Kotlin owns playback identity and cutover. */
interface IosExternalRouteProvider {
    fun available(): Boolean
    fun present(request: ConnectCastRequest, requestId: Long, airPlay: Boolean): Boolean
    fun disconnect()
}

interface IosExternalReleaseCallback {
    fun ready(requestId: Long, positionMs: Long)
    fun failed(requestId: Long, message: String)
}

object IosExternalRouteBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var provider: IosExternalRouteProvider? = null
    private var serial = 0L
    private var current: ConnectCastRequest? = null
    private var content: ConnectContent? = null
    private var profile = 0
    private var account: String? = null
    private fun currentAccount(): String? = SupabaseProvider.client.auth.currentSessionOrNull()?.user?.id
    private var observer: ((Long, Long, Boolean, Boolean) -> Unit)? = null
    private var released = false
    fun install(provider: IosExternalRouteProvider) { this.provider = provider }
    fun available(): Boolean = provider?.available() == true
    fun present(request: ConnectCastRequest, airPlay: Boolean): Boolean {
        if (released) return provider?.present(current ?: request, serial, airPlay) == true
        current = request
        content = ConnectPlaybackBridge.snapshot().content
        profile = ProfileRepository.activeProfileId
        account = currentAccount()
        observer = ConnectLocalPlaybackGate.externalSnapshot
        serial += 1
        return provider?.present(request, serial, airPlay) == true
    }
    fun release(requestId: Long, callback: IosExternalReleaseCallback) {
        scope.launch {
            val local = ConnectPlaybackBridge.snapshot()
            if (requestId != serial || ProfileRepository.activeProfileId != profile || currentAccount() != account ||
                local.content != content || ConnectPlaybackBridge.mediaSource()?.url != current?.url || local.staged) {
                callback.failed(requestId, "The phone item changed. Choose the route again.")
                return@launch
            }
            val restore = ConnectLocalPlaybackGate.restoreAfterFailedCutover
            try {
                val release = ConnectLocalPlaybackGate.releaseForCutover
                    ?: throw IllegalStateException("Open the item on the phone first.")
                val finalPosition = release() ?: local.positionMs
                if (requestId != serial || ProfileRepository.activeProfileId != profile || currentAccount() != account) {
                    callback.failed(requestId, "The phone session changed during release.")
                    return@launch
                }
                released = true
                callback.ready(requestId, finalPosition)
            } catch (_: Throwable) {
                if (requestId == serial && ProfileRepository.activeProfileId == profile && currentAccount() == account) restore?.invoke()
                callback.failed(requestId, "The phone could not release this stream.")
            }
        }
    }
    fun sample(requestId: Long, positionMs: Long, durationMs: Long, playing: Boolean, ended: Boolean) {
        if (requestId != serial || !released || ProfileRepository.activeProfileId != profile || currentAccount() != account) return
        observer?.invoke(positionMs, durationMs, playing, ended)
        if (ended) { observer = null; released = false; current = null }
    }
    fun failed(requestId: Long, message: String) {
        if (requestId != serial) return
        ConnectRuntime.controller.reportError(message)
        observer = null
        released = false
        current = null
    }
    fun restoreAfterConfirmedStop(requestId: Long) {
        scope.launch {
            if (requestId != serial || ProfileRepository.activeProfileId != profile || currentAccount() != account ||
                ConnectPlaybackBridge.snapshot().content != content) return@launch
            ConnectLocalPlaybackGate.restoreAfterFailedCutover?.invoke()
            observer = null
            released = false
            current = null
        }
    }
    fun disconnect() { provider?.disconnect(); observer = null; released = false; current = null; serial += 1 }
}

actual object ConnectCastPlatform {
    actual fun isAvailable(): Boolean = IosExternalRouteBridge.available()
    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean = IosExternalRouteBridge.present(request, false)
    actual fun disconnect() { IosExternalRouteBridge.disconnect() }
}

actual object ConnectAirPlayPlatform {
    actual fun isAvailable(): Boolean = IosExternalRouteBridge.available()
    actual fun present(title: String): Boolean {
        val local = ConnectPlaybackBridge.snapshot()
        val request = try {
            ConnectMediaRules.castRequest(ConnectPlaybackBridge.mediaSource(), title, local.content?.kind == "live", local.positionMs)
        } catch (_: ConnectApiException) { return false }
        return IosExternalRouteBridge.present(request, true)
    }
}
