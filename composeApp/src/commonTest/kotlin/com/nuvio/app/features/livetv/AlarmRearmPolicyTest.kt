package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.shouldSuppressAlreadyDueAlarmRearm
import com.nuvio.app.features.livetv.record.acceptedAlarmScheduleTimeAfterAttempt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlarmRearmPolicyTest {
    @Test
    fun suppressesImmediateCatchUpAfterThePriorTriggerPassed() {
        val now = 1_800_000_000_000L

        assertTrue(shouldSuppressAlreadyDueAlarmRearm(now - 60_000L, now + 1_000L, now))
    }

    @Test
    fun permitsFirstSchedulesAndFutureReschedules() {
        val now = 1_800_000_000_000L

        assertFalse(shouldSuppressAlreadyDueAlarmRearm(null, now + 1_000L, now))
        assertFalse(shouldSuppressAlreadyDueAlarmRearm(now + 60_000L, now + 60_000L, now))
        assertFalse(shouldSuppressAlreadyDueAlarmRearm(now - 60_000L, now + 60_000L, now))
    }

    @Test
    fun failedOsAddsDoNotAdvanceTheDueAlarmSuppressionMarker() {
        val now = 1_800_000_000_000L
        val catchUpAt = now + 1_000L

        val marker = acceptedAlarmScheduleTimeAfterAttempt(
            previousAcceptedAtMs = null,
            requestedAtMs = catchUpAt,
            accepted = false,
        )

        assertEquals(null, marker)
        assertFalse(shouldSuppressAlreadyDueAlarmRearm(marker, catchUpAt, now))
    }

    @Test
    fun failedReplacementKeepsThePreviouslyAcceptedMarker() {
        val now = 1_800_000_000_000L
        val previousAt = now - 60_000L
        val catchUpAt = now + 1_000L

        val marker = acceptedAlarmScheduleTimeAfterAttempt(previousAt, catchUpAt, accepted = false)

        assertEquals(previousAt, marker)
        assertTrue(shouldSuppressAlreadyDueAlarmRearm(marker, catchUpAt, now))
    }
}
