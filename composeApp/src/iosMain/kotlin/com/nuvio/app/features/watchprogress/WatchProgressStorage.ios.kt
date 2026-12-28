package com.nuvio.app.features.watchprogress

import platform.Foundation.NSUserDefaults

actual object WatchProgressStorage {
    private const val payloadKey = "watch_progress_payload"

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("${payloadKey}_$profileId")

    actual fun savePayload(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = "${payloadKey}_$profileId")
    }

    actual fun savePayloadDurable(profileId: Int, payload: String): Boolean {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.setObject(payload, forKey = "${payloadKey}_$profileId")
        return defaults.synchronize()
    }
}
