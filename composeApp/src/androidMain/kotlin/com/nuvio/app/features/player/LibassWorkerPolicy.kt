package com.nuvio.app.features.player

import android.app.ActivityManager
import android.content.Context
import android.system.Os

internal object LibassWorkerPolicy {
    // Mobile's bundled libass uses this flag to select one render worker instead of CPU affinity.
    private const val SINGLE_WORKER_ENV = "LIBASS_NO_THREADS"
    private const val LOW_RAM_MAX_BYTES = 2L shl 30

    /** Set the environment before the native subtitle renderer can initialize. */
    fun apply(context: Context) {
        apply(
            physicalRamBytes = {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                info.totalMem
            },
            getenv = Os::getenv,
            setenv = Os::setenv,
        )
    }

    internal fun apply(
        physicalRamBytes: () -> Long,
        getenv: (String) -> String?,
        setenv: (key: String, value: String, overwrite: Boolean) -> Unit,
    ): Boolean = try {
        if (getenv(SINGLE_WORKER_ENV) != null || physicalRamBytes() !in 1..LOW_RAM_MAX_BYTES) {
            false
        } else {
            setenv(SINGLE_WORKER_ENV, "1", false)
            true
        }
    } catch (_: Exception) {
        // Still start the app if the platform cannot read RAM or change the environment.
        false
    }
}
