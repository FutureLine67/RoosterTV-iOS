@file:OptIn(ExperimentalUuidApi::class)

package com.nuvio.app.connect

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSUserDefaults

actual object ConnectInstallationStorage {
    private const val KEY_INSTALLATION_ID = "nuvio_connect_installation_id"
    private const val KEY_INSTALLATION_SECRET = "nuvio_connect_installation_secret"
    private const val KEY_CONTROLLER_ID = "nuvio_connect_controller_id"
    private const val KEY_DISPLAY_NAME = "nuvio_connect_display_name"
    private const val KEY_RECEIPTS = "nuvio_connect_anonymous_receipts"
    private const val KEY_RECEIPT_HISTORY = "nuvio_connect_anonymous_receipt_history"

    private fun stringForKey(key: String, create: () -> String): String {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.stringForKey(key)?.takeIf { it.isNotBlank() }?.let { return it }
        val created = create()
        defaults.setObject(created, forKey = key)
        return created
    }

    private fun randomHex(count: Int): String = buildString {
        repeat(count) {
            append(Uuid.random().toString().replace("-", "").take(2))
        }
    }

    actual fun loadOrCreateInstallationId(): String =
        stringForKey(KEY_INSTALLATION_ID) { "install-" + randomHex(12) }

    actual fun loadOrCreateInstallationSecret(): String =
        stringForKey(KEY_INSTALLATION_SECRET) { "sec-" + randomHex(24) }

    actual fun loadOrCreateControllerId(): String =
        stringForKey(KEY_CONTROLLER_ID) { "phone-" + randomHex(8) }

    actual fun saveDisplayName(name: String) {
        NSUserDefaults.standardUserDefaults.setObject(name, forKey = KEY_DISPLAY_NAME)
    }

    actual fun loadDisplayName(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY_DISPLAY_NAME)

    actual fun loadReceiptPayload(): String? {
        ConnectSecureReceiptStorage.read()?.let { return it }
        val defaults = NSUserDefaults.standardUserDefaults
        val legacy = defaults.stringForKey(KEY_RECEIPTS) ?: return null
        check(ConnectSecureReceiptStorage.write(legacy)) { "Unable to migrate Connect receipts" }
        defaults.removeObjectForKey(KEY_RECEIPTS)
        return legacy
    }

    actual fun saveReceiptPayload(payload: String): Boolean =
        ConnectSecureReceiptStorage.write(payload)

    actual fun loadReceiptHistoryPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY_RECEIPT_HISTORY)

    actual fun saveReceiptHistoryPayload(payload: String): Boolean {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.setObject(payload, forKey = KEY_RECEIPT_HISTORY)
        return defaults.synchronize()
    }
}
