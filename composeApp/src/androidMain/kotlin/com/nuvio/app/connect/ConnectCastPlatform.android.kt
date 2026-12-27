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

    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean {
        val active = sender ?: return false
        return active.castOrLoad(
            CastLoadRequest(
                url = request.url,
                mimeType = request.mimeType,
                title = request.title,
                isLive = request.isLive,
                startPositionMs = request.startPositionMs,
            ),
        )
    }

    actual fun disconnect() {
        sender?.disconnect()
    }
}

actual object ConnectAirPlayPlatform {
    actual fun isAvailable(): Boolean = false
    actual fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean = false
}
