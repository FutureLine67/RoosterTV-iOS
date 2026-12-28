@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.ExperimentalUnsignedTypes::class)

package com.nuvio.app.features.livetv.sync

import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import kotlinx.cinterop.refTo
import platform.Foundation.NSUserDefaults

// Preserve existing local setup-sync preferences and backup metadata.
private const val STORE_PREFIX = "livetv_drive_sync."

internal actual object LiveTvDriveHttp {
    private val defaults get() = NSUserDefaults.standardUserDefaults

    actual suspend fun postForm(url: String, fields: Map<String, String>): DriveHttpResponse =
        error("Google Drive backup is unavailable on iOS.")

    actual suspend fun request(
        method: String,
        url: String,
        token: String,
        contentType: String?,
        body: String?,
    ): DriveHttpResponse = error("Google Drive backup is unavailable on iOS.")

    actual fun getString(key: String): String? =
        if (key.endsWith("_token")) null else defaults.stringForKey(storageKey(key))

    actual fun putString(key: String, value: String?) {
        require(!key.endsWith("_token")) { "Google Drive sign-in is unavailable on iOS." }
        if (value == null) defaults.removeObjectForKey(storageKey(key))
        else defaults.setObject(value, forKey = storageKey(key))
    }

    actual fun getLong(key: String): Long = defaults.integerForKey(storageKey(key))

    actual fun putLong(key: String, value: Long) {
        defaults.setInteger(value, forKey = storageKey(key))
    }

    actual fun getBoolean(key: String, default: Boolean): Boolean {
        val storedKey = storageKey(key)
        return if (defaults.objectForKey(storedKey) == null) default else defaults.boolForKey(storedKey)
    }

    actual fun putBoolean(key: String, value: Boolean) {
        defaults.setBool(value, forKey = storageKey(key))
    }

    actual fun decodeBase64Url(text: String): String? = null

    actual fun sha256(text: String): String {
        val input = text.encodeToByteArray()
        val safeInput = if (input.isEmpty()) byteArrayOf(0) else input
        val digest = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
        CC_SHA256(safeInput.refTo(0), input.size.toUInt(), digest.refTo(0))
        return digest.joinToString("") { it.toString(16).padStart(2, '0') }
    }

    private fun storageKey(key: String): String = STORE_PREFIX + key
}
