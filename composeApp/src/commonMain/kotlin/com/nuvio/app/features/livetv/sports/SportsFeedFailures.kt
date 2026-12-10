package com.nuvio.app.features.livetv.sports

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Device-session history of feeds that actually switched to a backup. */
internal class SportsFeedFailures(private val timeSource: TimeSource = TimeSource.Monotonic) {
    private val failures = MutableStateFlow<Map<Pair<Int, String>, TimeMark>>(emptyMap())
    val changes = failures.asStateFlow()

    fun switchedToBackup(profileId: Int, channelKey: String) {
        val key = profileId to channelKey
        val failedAt = timeSource.markNow()
        failures.update { previous ->
            val recent = (previous - key).filterValues { it.elapsedNow() < 1.hours }
            val bounded = if (recent.size >= 128) recent - recent.keys.first() else recent
            bounded + (key to failedAt)
        }
    }

    fun recentFailure(profileId: Int, channelKey: String): TimeMark? =
        failures.value[profileId to channelKey]?.takeIf { it.elapsedNow() < 1.hours }

    fun recovered(profileId: Int, channelKey: String, failure: TimeMark) {
        val key = profileId to channelKey
        failures.update { if (it[key] == failure) it - key else it }
    }

    fun recentKeys(profileId: Int, snapshot: Map<Pair<Int, String>, TimeMark>): Set<String> =
        snapshot.asSequence()
            .filter { (key, failedAt) -> key.first == profileId && failedAt.elapsedNow() < 1.hours }
            .map { (key, _) -> key.second }
            .toSet()
}

internal val sportsFeedFailures = SportsFeedFailures()
