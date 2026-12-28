package com.nuvio.app.connect

interface ConnectCastSender {
    fun openChooser(): Boolean
    fun isConnected(): Boolean
    fun loadConnected(request: ConnectCastRequest): Boolean
    fun castOrOpenChooser(request: ConnectCastRequest): Boolean
    fun disconnect()
}

actual object ConnectCastPlatform {
    private var sender: ConnectCastSender? = null

    fun install(sender: ConnectCastSender) {
        this.sender = sender
    }

    actual fun isAvailable(): Boolean = sender != null
    actual fun openChooser(): Boolean = sender?.openChooser() == true
    actual fun isConnected(): Boolean = sender?.isConnected() == true
    actual fun loadConnected(request: ConnectCastRequest): Boolean = sender?.loadConnected(request) == true
    actual fun castOrOpenChooser(request: ConnectCastRequest): Boolean = sender?.castOrOpenChooser(request) == true
    actual fun disconnect() { sender?.disconnect() }
}

interface ConnectAirPlayPresenter {
    fun openChooser(): Boolean
    fun hasSelectedRoute(): Boolean
    fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean
}

actual object ConnectAirPlayPlatform {
    private var presenter: ConnectAirPlayPresenter? = null

    fun install(presenter: ConnectAirPlayPresenter) {
        this.presenter = presenter
    }

    actual fun isAvailable(): Boolean = presenter != null
    actual fun openChooser(): Boolean = presenter?.openChooser() == true
    actual fun hasSelectedRoute(): Boolean = presenter?.hasSelectedRoute() == true

    actual fun present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession): Boolean =
        presenter?.present(request, session) == true
}
