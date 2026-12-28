package com.nuvio.app.connect

import android.content.Context
import com.nuvio.app.connect.cast.AndroidCastSender
import com.nuvio.app.connect.cast.CastLoadRequest

actual object ConnectCastPlatform {
    private var sender: AndroidCastSender? = null

    fun initialize(context: Context) {
        if (sender == null) {
            sender = AndroidCastSender(context.applicationContext)
        }
    }

    actual fun isAvailable(): Boolean = sender?.isAvailable() == true

    actual fun openChooser(): Boolean = sender?.startDiscovery() == true
    actual fun isConnected(): Boolean = sender?.state?.value?.connected == true

    actual fun loadConnected(request: ConnectCastRequest): Boolean = sender?.load(request.toLoadRequest()) == true

    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean =
        sender?.castOrLoad(request.toLoadRequest()) == true

    private fun ConnectCastRequest.toLoadRequest() = CastLoadRequest(
        url = url,
        mimeType = mimeType,
        title = title,
        isLive = isLive,
        startPositionMs = startPositionMs,
    )

    actual fun disconnect() {
        sender?.disconnect()
    }
}

actual object ConnectAirPlayPlatform {
    actual fun isAvailable(): Boolean = false
    actual fun openChooser(): Boolean = false
    actual fun hasSelectedRoute(): Boolean = false
    actual fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean = false
}
