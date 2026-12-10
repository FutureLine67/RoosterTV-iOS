package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvPreferencesSnapshot
import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import com.nuvio.app.features.livetv.data.PrefValue
import platform.Foundation.NSUserDefaults

/** Persists Live TV's shared and per-device settings on iOS. */
internal object LiveTvPreferencesIos {
    private const val PREFERENCES_KEY = "livetv_preferences_v1"
    private const val DEVICE_PREFERENCES_KEY = "livetv_device_preferences_v1"
    private const val PREFERENCES_FILE = "live_tv_preferences_v1.json"
    private const val DEVICE_PREFERENCES_FILE = "live_tv_device_preferences_v1.json"
    private const val MAX_PREFERENCES_BYTES = 16 * 1024 * 1024

    private var installed = false

    fun initialize() {
        if (installed) return
        val defaults = NSUserDefaults.standardUserDefaults
        LiveTvPreferences.installPersistence(
            load = { loadSnapshot(defaults, PREFERENCES_KEY, PREFERENCES_FILE) },
            save = { check(saveSnapshot(PREFERENCES_FILE, it)) { "Couldn't save Live TV settings" } },
            loadDevice = { loadSnapshot(defaults, DEVICE_PREFERENCES_KEY, DEVICE_PREFERENCES_FILE) },
            saveDevice = { check(saveSnapshot(DEVICE_PREFERENCES_FILE, it)) { "Couldn't save Live TV device settings" } },
            saveAcknowledged = { data, current -> saveSnapshot(PREFERENCES_FILE, data, current) },
        )
        installed = true
    }

    private fun loadSnapshot(defaults: NSUserDefaults, key: String, file: String): Map<String, PrefValue>? {
        val stored = LiveTvFiles.readSmallAtomic(LiveTvDirs.STATE, file, MAX_PREFERENCES_BYTES)
        if (stored != null) {
            val values = LiveTvPreferencesSnapshot.decode(stored)
            if (values != null) {
                clearLegacy(defaults, key)
                return values
            }
        }

        val legacy = defaults.stringForKey(key) ?: return null
        val values = LiveTvPreferencesSnapshot.decode(legacy)
        if (values != null && saveSnapshot(file, values)) {
            val committed = LiveTvFiles.readSmallAtomic(LiveTvDirs.STATE, file, MAX_PREFERENCES_BYTES)
            if (committed != null) {
                clearLegacy(defaults, key)
                return LiveTvPreferencesSnapshot.decode(committed)
            }
        }
        return values
    }

    private fun saveSnapshot(
        file: String,
        data: Map<String, PrefValue>,
        current: () -> Boolean = { true },
    ): Boolean {
        val snapshot = LiveTvPreferencesSnapshot.encode(data)
        return LiveTvFiles.writeSmallAtomic(LiveTvDirs.STATE, file, snapshot, current)
    }

    private fun clearLegacy(defaults: NSUserDefaults, key: String) {
        defaults.removeObjectForKey(key)
        defaults.synchronize()
    }
}
