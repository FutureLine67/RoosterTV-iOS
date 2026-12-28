package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.record.LiveTvRecordingScheduler
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import com.nuvio.app.features.livetv.sports.SportsReminders
import com.nuvio.app.features.livetv.sports.SportsRepository
import com.nuvio.app.features.livetv.sync.LiveTvCloudSync
import com.nuvio.app.features.livetv.sync.LiveTvDriveSync
import com.nuvio.app.features.livetv.sync.ProfileFavoriteSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Starts Live TV's background work once the preferences are installed: updates and Drive sync. */
internal object LiveTvStartup {
    private var started = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        if (started) return
        started = true
        AppSettled.noteStarted()
        val playlists = LiveTvPreferences.currentPlaylists()
        com.nuvio.app.features.livetv.model.LiveTvLoadReport.add(
            "Live TV started: ${playlists.count { it.liveEnabled }} of ${playlists.size} playlists on, ${LiveTvPreferences.currentEpgSources().size} guides"
        )
        // Nothing to do until a playlist exists; the first one added starts the repository.
        if (LiveTvPreferences.currentPlaylists().isNotEmpty() || LiveTvPreferences.currentEpgSources().isNotEmpty()) {
            // A visible Live TV, Sports, Multiview, Home channel row, or channel deep link asks
            // for data immediately. Otherwise leave the first screen time to render first.
            scope.launch {
                AppSettled.awaitDrawn(maxWaitMs = 30_000L)
                delay(10_000L)
                LiveTvRepository.ensureLoaded(updateCheckDelayMs = 8_000L)
            }
        }
        LiveTvDriveSync.start()
        LiveTvCloudSync.start()
        ProfileFavoriteSync.start()
        OnDemandRepository.start()
        // Home rows (Live TV, Sports, On Demand) in Home's row list and Settings › Homescreen.
        com.nuvio.app.features.livetv.home.HomeLiveRows.start()
        LiveTvRecordingScheduler.start()
        LiveTvReminders.start()
        // Sports: scores for followed teams, game reminders and alerts (its own loop stops when Sports is off).
        SportsRepository.start()
        SportsReminders.start()
    }
}
