package com.nuvio.app.connect

/**
 * Platform bridge to the standard Google Cast route chooser and Default Media Receiver.
 * Cast never uses Connect grants, host profiles or account state.
 */
expect object ConnectCastPlatform {
    fun isAvailable(): Boolean
    fun openChooser(): Boolean
    fun isConnected(): Boolean
    fun loadConnected(request: ConnectCastRequest): Boolean
    fun castOrOpenChooser(request: ConnectCastRequest): Boolean
    fun disconnect()
}

/** The active stream stays in process memory for the lifetime of the native player. */
class ConnectAirPlayRequest internal constructor(
    val source: ConnectMediaSource,
    val title: String,
    val positionMs: Long,
    val isLive: Boolean,
    val playing: Boolean,
    val requiresSelectedRoute: Boolean = false,
)

class ConnectAirPlaySession internal constructor(private val onFinish: (Long) -> Unit) {
    /** A negative position means local playback should return to its saved position. */
    fun finish(positionMs: Long) = onFinish(positionMs)
}

expect object ConnectAirPlayPlatform {
    fun isAvailable(): Boolean
    fun openChooser(): Boolean
    fun hasSelectedRoute(): Boolean
    fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean
}
