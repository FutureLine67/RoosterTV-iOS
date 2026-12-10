package com.nuvio.app.features.watchstats

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchStatsRecorderTest {
    @Test
    fun tracksOnlyWhenEnabledAndKeepsLocalTotalsWhenTurnedOff() = runTest {
        val store = MemoryStore()
        val data = WatchStatsRecorder(store, backgroundScope, { BASE }, ::dayAt)
        val movie = WatchActivity(1, WatchActivityKind.MOVIE, "private-id", "private-name", listOf(" Drama ", "drama"))
        assertFalse(data.trackingEnabled.value)
        data.record(movie, BASE, 100, 1, data.generation(1))
        assertEquals(WatchStatsSummary(), data.summary(1, WatchStatsRange.ALL_TIME))

        data.setTrackingEnabled(true)
        data.record(movie, BASE, 100, 1, data.generation(1))
        data.setTrackingEnabled(false)
        data.record(movie, BASE, 500, 1, data.generation(1))
        val totals = data.summary(1, WatchStatsRange.ALL_TIME)
        assertEquals(100, totals.onDemandMillis)
        assertEquals(1, totals.moviePlays)
        assertEquals(listOf(WatchStatsBreakdown("Drama", 1, 100)), totals.genres)
        assertTrue(store.values.values.none { "private" in it })

        val reloaded = WatchStatsRecorder(store, backgroundScope, { BASE }, ::dayAt)
        assertFalse(reloaded.trackingEnabled.value)
        assertEquals(totals, reloaded.summary(1, WatchStatsRange.ALL_TIME))
    }

    @Test
    fun midnightSegmentSplitsTimeAndKeepsItsPlayOnTheStartDay() = runTest {
        val data = WatchStatsRecorder(MemoryStore(), backgroundScope, { BASE + DAY + 500 }, ::dayAt)
        data.setTrackingEnabled(true)
        val episode = WatchActivity(1, WatchActivityKind.EPISODE, "ep", "Example")
        data.record(episode, BASE + DAY - 500, 1_000, 1, data.generation(1))

        assertEquals(500, data.summary(1, WatchStatsRange.TODAY).onDemandMillis)
        assertEquals(0, data.summary(1, WatchStatsRange.TODAY).episodePlays)
        assertEquals(1_000, data.summary(1, WatchStatsRange.THIS_WEEK).onDemandMillis)
        assertEquals(1, data.summary(1, WatchStatsRange.THIS_WEEK).episodePlays)
    }

    @Test
    fun clearingProfileRejectsItsStaleIntervalsAndRetainsOtherProfiles() = runTest {
        val data = WatchStatsRecorder(MemoryStore(), backgroundScope, { BASE }, ::dayAt)
        data.setTrackingEnabled(true)
        val channel = WatchActivity(1, WatchActivityKind.LIVE, "guide-1", "Local TV")
        val oldGeneration = data.generation(1)
        data.record(channel, BASE, 5_000, 1, oldGeneration)
        data.record(channel.copy(profileId = 2), BASE, 15_000, 1, data.generation(2))
        data.clear(1)
        data.record(channel, BASE, 400, 0, oldGeneration)

        assertEquals(WatchStatsSummary(), data.summary(1, WatchStatsRange.ALL_TIME))
        assertEquals(listOf(WatchStatsBreakdown("Local TV", 1, 15_000)), data.summary(2, WatchStatsRange.TODAY).channels)
        assertTrue(data.trackingEnabled.value)
        data.clearAll()
        assertFalse(data.trackingEnabled.value)
        assertEquals(WatchStatsSummary(), data.summary(2, WatchStatsRange.ALL_TIME))
    }

    @Test
    fun pauseAndBufferingStopTheTimerWithoutCountingAnotherPlay() = runTest {
        val data = WatchStatsRecorder(MemoryStore(), backgroundScope, { BASE }, ::dayAt)
        data.setTrackingEnabled(true)
        val start = { BASE + testScheduler.currentTime }
        val elapsed = { testScheduler.currentTime }
        val session = WatchStatsSession(backgroundScope, data, start, elapsed)
        val movie = WatchActivity(1, WatchActivityKind.MOVIE, "movie", "Example")
        session.update(movie, playing = true)
        advanceTimeBy(2_000)
        session.update(movie, playing = false)
        advanceTimeBy(5_000)
        session.update(movie, playing = true)
        advanceTimeBy(3_000)
        session.close()

        val result = data.summary(1, WatchStatsRange.ALL_TIME)
        assertEquals(5_000, result.onDemandMillis)
        assertEquals(1, result.moviePlays)
    }

    @Test
    fun longLivePlaybackCheckpointsAndDropsUncommittedTimeWhenDisabled() = runTest {
        val data = WatchStatsRecorder(MemoryStore(), backgroundScope, { BASE }, ::dayAt)
        data.setTrackingEnabled(true)
        val session = WatchStatsSession(backgroundScope, data, { BASE + testScheduler.currentTime }, { testScheduler.currentTime })
        session.update(WatchActivity(1, WatchActivityKind.LIVE, "channel", "Channel"), playing = true)
        advanceTimeBy(65_000)
        runCurrent()
        data.setTrackingEnabled(false)
        advanceTimeBy(120_000)

        val result = data.summary(1, WatchStatsRange.ALL_TIME)
        assertEquals(60_000, result.liveMillis)
        assertEquals(listOf(WatchStatsBreakdown("Channel", 1, 60_000)), result.channels)
    }

    private class MemoryStore : WatchStatsStore {
        val values = mutableMapOf<String, String>()
        override fun keys(): Set<String> = values.keys.toSet()
        override fun load(key: String): String? = values[key]
        override fun save(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    private companion object {
        const val DAY = 86_400_000L
        const val BASE = 7 * DAY
        fun dayAt(epochMs: Long): WatchStatsDay {
            val day = epochMs / DAY
            return WatchStatsDay(day.toString(), (day % 7).toInt() + 1, day * DAY, (day + 1) * DAY)
        }
    }
}
