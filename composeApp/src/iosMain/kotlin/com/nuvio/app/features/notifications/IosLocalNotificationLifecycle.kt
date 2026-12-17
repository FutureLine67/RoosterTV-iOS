package com.nuvio.app.features.notifications

import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.livetv.LiveTvAlarms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSystemTimeZoneDidChangeNotification

/** Rebuilds local notification requests from current app state on launch and foreground return. */
internal object IosLocalNotificationLifecycle {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = SynchronizedObject()
    private var started = false

    fun start() {
        val shouldStart = synchronized(lock) {
            if (started) false else {
                started = true
                true
            }
        }
        if (!shouldStart) return

        scope.launch {
            AppForegroundMonitor.events().collect { visibility ->
                if (visibility == AppVisibility.Foreground) reconcile()
            }
        }
        NSNotificationCenter.defaultCenter.addObserverForName(
            name = NSSystemTimeZoneDidChangeNotification,
            `object` = null,
            queue = null,
        ) { _ -> scope.launch { refreshEpisodeReleaseRequests() } }
    }

    private fun reconcile() {
        LiveTvAlarms.reconcileNow()
        refreshEpisodeReleaseRequests()
    }

    private fun refreshEpisodeReleaseRequests() {
        EpisodeReleaseNotificationsRepository.ensureLoaded()
        EpisodeReleaseNotificationsRepository.refreshAsync()
    }
}
