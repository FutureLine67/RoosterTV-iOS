package com.nuvio.app.connect

/**
 * Platform bridge to the standard Google Cast route chooser and Default Media Receiver.
 * Cast never uses Connect grants, host profiles or account state.
 */
expect object ConnectCastPlatform {
    fun isAvailable(): Boolean
    fun castOrOpenChooser(request: ConnectCastRequest): Boolean
    fun disconnect()
}

/**
 * Platform bridge to the native AirPlay route picker. Android has no AirPlay sender, so the
 * option tells the user that AirPlay needs an iPhone or iPad.
 */
expect object ConnectAirPlayPlatform {
    fun isAvailable(): Boolean
    fun present(title: String): Boolean
}
