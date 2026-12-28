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
    /** App-private, profile-bound anonymous history receipts and capability tokens. */
    fun loadReceiptPayload(): String?
    /** Must be committed before acknowledging receipts to the service. */
    fun saveReceiptPayload(payload: String): Boolean
    fun loadReceiptHistoryPayload(): String?
    fun saveReceiptHistoryPayload(payload: String): Boolean
}
