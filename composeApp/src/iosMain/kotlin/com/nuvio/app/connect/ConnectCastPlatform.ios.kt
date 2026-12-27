package com.nuvio.app.connect

actual object ConnectCastPlatform {
    actual fun isAvailable(): Boolean = false
    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean = false
    actual fun disconnect() {}
}

interface ConnectAirPlayPresenter {
    fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean
}

actual object ConnectAirPlayPlatform {
    private var presenter: ConnectAirPlayPresenter? = null

    fun install(presenter: ConnectAirPlayPresenter) {
        this.presenter = presenter
    }

    actual fun isAvailable(): Boolean = presenter != null

    actual fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean =
        presenter?.present(request, session) == true
}
