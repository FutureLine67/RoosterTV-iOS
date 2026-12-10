package com.nuvio.app.features.livetv.sports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SportsFeedFailuresTest {
    @Test
    fun failuresExpireAndStayWithinTheProfile() {
        val time = TestTimeSource()
        val history = SportsFeedFailures(time)
        history.switchedToBackup(1, "channel")
        history.switchedToBackup(2, "other")
        assertEquals(setOf("channel"), history.recentKeys(1, history.changes.value))
        assertNull(history.recentFailure(2, "channel"))

        time += 1.hours
        assertEquals(emptySet(), history.recentKeys(1, history.changes.value))
        assertNull(history.recentFailure(2, "other"))
    }

    @Test
    fun newestFailureSurvivesAnEarlierRetryAndTheHistoryStaysBounded() {
        val time = TestTimeSource()
        val history = SportsFeedFailures(time)
        repeat(130) { history.switchedToBackup(1, "channel$it") }
        assertEquals(128, history.changes.value.size)
        assertNull(history.recentFailure(1, "channel1"))

        val firstFailure = assertNotNull(history.recentFailure(1, "channel2"))
        time += 1.seconds
        history.switchedToBackup(1, "channel2")
        history.recovered(1, "channel2", firstFailure)
        val newestFailure = assertNotNull(history.recentFailure(1, "channel2"))
        history.recovered(1, "channel2", newestFailure)
        assertNull(history.recentFailure(1, "channel2"))
    }
}
