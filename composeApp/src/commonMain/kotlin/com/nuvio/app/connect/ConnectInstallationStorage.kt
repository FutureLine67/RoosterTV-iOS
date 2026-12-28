package com.nuvio.app.connect

/**
 * Persistent, app-private installation proof for Connect. The installation ID and secret identify
 * one phone app install to the Connect service. The controller ID identifies this device in remote
 * leases and blocks. Guest tokens are never stored here.
 */
expect object ConnectInstallationStorage {
    fun loadOrCreateInstallationId(): String
    fun loadOrCreateInstallationSecret(): String
    fun loadOrCreateControllerId(): String
    fun saveDisplayName(name: String)
    fun loadDisplayName(): String?
    fun loadReceiverName(receiverId: String): String?
    fun saveReceiverName(receiverId: String, name: String?)
}
