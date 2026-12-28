package com.nuvio.app.connect

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

actual object ConnectInstallationStorage {
    private const val PREFS_NAME = "nuvio_connect"
    private const val KEY_INSTALLATION_ID = "installation_id"
    private const val KEY_INSTALLATION_SECRET = "installation_secret"
    private const val KEY_CONTROLLER_ID = "controller_id"
    private const val KEY_DISPLAY_NAME = "display_name"

    private val random = SecureRandom()
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun hex(bytes: Int): String {
        val data = ByteArray(bytes)
        random.nextBytes(data)
        return data.joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    private fun stringForKey(key: String, create: () -> String): String {
        val store = preferences ?: return create()
        store.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val created = create()
        store.edit().putString(key, created).apply()
        return created
    }

    actual fun loadOrCreateInstallationId(): String =
        stringForKey(KEY_INSTALLATION_ID) { "install-${hex(12)}" }

    actual fun loadOrCreateInstallationSecret(): String =
        stringForKey(KEY_INSTALLATION_SECRET) { "sec-${hex(24)}" }

    actual fun loadOrCreateControllerId(): String =
        stringForKey(KEY_CONTROLLER_ID) { "phone-${hex(8)}" }

    actual fun saveDisplayName(name: String) {
        preferences?.edit()?.putString(KEY_DISPLAY_NAME, name)?.apply()
    }

    actual fun loadDisplayName(): String? = preferences?.getString(KEY_DISPLAY_NAME, null)

    actual fun loadReceiverName(receiverId: String): String? =
        preferences?.getString("receiver_name_$receiverId", null)

    actual fun saveReceiverName(receiverId: String, name: String?) {
        preferences?.edit()?.putString("receiver_name_$receiverId", name)?.apply()
    }
}
