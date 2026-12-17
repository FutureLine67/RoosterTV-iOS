package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.data.LiveTvFiles
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.record.*
import com.nuvio.app.features.profiles.ProfileRepository
import io.mockk.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarPlanSchedulerTest {
    @Test fun actualSchedulerAcknowledgesBeforeArmingRetriesItsReceiptAndCancelsOnlyOwnedFutureJobs() = runBlocking {
        mockkObject(LiveTvFiles, LiveTvPreferences, RecordingPlatform, CalendarGuideSessions,
            LiveTvClock, ProfileRepository, LiveTvRecorder)
        try {
            val now = 1_800_000_000_000L
            val channel = LiveChannel("ch", "source", "Source", "Channel", null, null, null, "group", "Group", 1, "https://example.invalid/live")
            val snapshot = ChannelSnapshot.of(channel)
            val unrelated = RecordingSchedule("unrelated", snapshot, "Unrelated", null, null, now + 8_000_000, now + 9_000_000, false)
            val started = RecordingSchedule("started", snapshot, "Started", null, null, now - 10_000, now + 500_000, false, calendarPlanOwner = "other-token")
            val saved = buildJsonObject {
                put("schedules", buildJsonArray { add(unrelated.toJson()); add(started.toJson()) })
                put("series", buildJsonArray {}); put("repeats", buildJsonArray {})
            }.toString()
            every { LiveTvFiles.readSmallAtomic(any(), any(), any()) } returns saved
            every { LiveTvPreferences.activeProfile } returns MutableStateFlow(1)
            every { LiveTvPreferences.currentSettings() } returns LiveTvSettings(recordPreMinutes = 0, recordPostMinutes = 0)
            every { ProfileRepository.activeProfileId } returns 1
            every { LiveTvClock.nowMs() } returns now
            every { RecordingPlatform.available } returns true
            every { RecordingPlatform.canScheduleExact() } returns true
            every { RecordingPlatform.notificationsAllowed() } returns true
            coEvery { RecordingPlatform.scheduleAlarm(any(), any(), any()) } returns true
            coEvery { RecordingPlatform.scheduleCalendarAlarm(any(), any(), any()) } coAnswers { arg<() -> Boolean>(2).invoke() }
            every { RecordingPlatform.cancelAlarm(any()) } just Runs
            every { CalendarGuideSessions.currentChannel("ch") } returns channel
            every { LiveTvRecorder.activeFor(any()) } returns null
            var permit = false
            var committed: String? = null
            every { LiveTvFiles.writeSmallAtomic(any(), any(), any(), any()) } answers {
                if (permit && arg<() -> Boolean>(3).invoke()) { committed = arg(2); true } else false
            }
            val program = EpgProgram(now + 3_600_000, now + 7_200_000, "A show")
            val rejected = LiveTvRecordingScheduler.ensureCalendarPlan(1, "plan-token", "plan-token|2|1", channel, program, program.startMs) { true }
            assertIs<CalendarPlanCommitResult.Rejected>(rejected)
            assertNull(committed); assertEquals(2, LiveTvRecordingScheduler.schedules.value.size)
            coVerify(exactly = 0) { RecordingPlatform.scheduleAlarm(any(), any(), any()) }
            coVerify(exactly = 1) { RecordingPlatform.scheduleCalendarAlarm(any(), any(), any()) }
            permit = true
            val created = assertIs<CalendarPlanCommitResult.Created>(LiveTvRecordingScheduler.ensureCalendarPlan(
                1, "plan-token", "plan-token|2|1", channel, program, program.startMs) { true })
            assertNotNull(committed); assertTrue(committed!!.contains("phoneCalendarReceipts"))
            coVerify(exactly = 1) { RecordingPlatform.scheduleCalendarAlarm(created.id, program.startMs, any()) }
            assertIs<CalendarPlanCommitResult.AlreadyPresent>(LiveTvRecordingScheduler.ensureCalendarPlan(
                1, "plan-token", "plan-token|2|1", channel, program, program.startMs) { true })
            assertTrue(LiveTvRecordingScheduler.cancelCalendarPlan("plan-token") { true })
            assertEquals(setOf("unrelated", "started"), LiveTvRecordingScheduler.schedules.value.map { it.id }.toSet())
            verify(exactly = 1) { RecordingPlatform.cancelAlarm(created.id) }
            verify(exactly = 0) { RecordingPlatform.cancelAlarm("unrelated") }
            verify(exactly = 0) { RecordingPlatform.cancelAlarm("started") }
            // A successful schedule followed by a failed ledger ack/cold retry cannot resurrect a canceled job.
            assertIs<CalendarPlanCommitResult.AlreadyPresent>(LiveTvRecordingScheduler.ensureCalendarPlan(
                1, "plan-token", "plan-token|2|1", channel, program, program.startMs) { true })
            every { LiveTvPreferences.currentSettings() } returns LiveTvSettings(recordPreMinutes = 2, recordPostMinutes = 0)
            val near = assertIs<CalendarPlanCommitResult.Created>(LiveTvRecordingScheduler.ensureCalendarPlan(1, "near-token", "near-token|2|2",
                channel, EpgProgram(now + 30_000, now + 3_600_000, "Soon"), now + 30_000) { true })
            val nearSchedule = LiveTvRecordingScheduler.schedules.value.single { it.id == near.id }
            assertEquals(now + 30_000, nearSchedule.startMs)
            assertEquals(now + 3_600_000, nearSchedule.stopMs)
            assertEquals(29_000L, nearSchedule.preMs)
            coVerify(exactly = 1) { RecordingPlatform.scheduleCalendarAlarm(near.id, now + 1_000, any()) }
            assertIs<CalendarPlanCommitResult.Rejected>(LiveTvRecordingScheduler.ensureCalendarPlan(1, "past-token", "past-token|2|3",
                channel, EpgProgram(now - 1, now + 3_600_000, "Already started"), now - 1) { true })
            coVerify(exactly = 4) { RecordingPlatform.scheduleCalendarAlarm(any(), any(), any()) }
            // Slow persistence may pass the clamped lead point while the programme is still
            // future. Commit the job and arm a future alarm instead of missing the episode.
            every { LiveTvFiles.writeSmallAtomic(any(), any(), any(), any()) } answers {
                every { LiveTvClock.nowMs() } returns now + 2_000
                arg<() -> Boolean>(3).invoke()
            }
            val slow = assertIs<CalendarPlanCommitResult.Created>(LiveTvRecordingScheduler.ensureCalendarPlan(1, "slow-token", "slow-token|2|4",
                channel, EpgProgram(now + 40_000, now + 3_600_000, "Upcoming"), now + 40_000) { true })
            coVerify(exactly = 1) { RecordingPlatform.scheduleCalendarAlarm(slow.id, now + 3_000, any()) }
            // A job can reach its fire boundary while cancellation is flushing its candidate.
            // The final commit guard must keep that job, not report an owned-future cancel.
            every { LiveTvClock.nowMs() } returns now
            every { LiveTvFiles.writeSmallAtomic(any(), any(), any(), any()) } answers {
                every { LiveTvClock.nowMs() } returns now + 2_000
                arg<() -> Boolean>(3).invoke()
            }
            assertFalse(LiveTvRecordingScheduler.cancelCalendarPlan("near-token") { true })
            assertTrue(LiveTvRecordingScheduler.schedules.value.any { it.id == near.id })
            verify(exactly = 0) { RecordingPlatform.cancelAlarm(near.id) }
            every { LiveTvClock.nowMs() } returns now
            every { LiveTvFiles.writeSmallAtomic(any(), any(), any(), any()) } answers {
                if (arg<() -> Boolean>(3).invoke()) { committed = arg(2); true } else false
            }
            var alarmFails = true
            val attempts = mutableListOf<String>()
            coEvery { RecordingPlatform.scheduleCalendarAlarm(any(), any(), any()) } coAnswers {
                attempts += arg<String>(0)
                if (alarmFails) throw SecurityException("Alarm denied")
                arg<() -> Boolean>(2).invoke()
            }
            val retryProgram = EpgProgram(now + 6_000_000, now + 7_000_000, "Retry this job")
            val failedAlarm = assertIs<CalendarPlanCommitResult.Rejected>(LiveTvRecordingScheduler.ensureCalendarPlan(
                1, "retry-token", "retry-token|2|5", channel, retryProgram, retryProgram.startMs) { true })
            assertEquals(CalendarPlanRejection.UNAVAILABLE, failedAlarm.reason)
            assertFalse(LiveTvRecordingScheduler.schedules.value.any { it.calendarPlanOwner == "retry-token" })
            alarmFails = false
            val retried = assertIs<CalendarPlanCommitResult.Created>(LiveTvRecordingScheduler.ensureCalendarPlan(
                1, "retry-token", "retry-token|2|5", channel, retryProgram, retryProgram.startMs) { true })
            assertEquals(2, attempts.size)
            assertNotEquals(attempts[0], attempts[1])
            assertTrue(LiveTvRecordingScheduler.schedules.value.any { it.id == retried.id && it.calendarPlanOwner == "retry-token" })
            assertEquals(1, LiveTvRecordingScheduler.schedules.value.count { it.calendarPlanOwner == "retry-token" })
            coVerify(exactly = 0) { RecordingPlatform.scheduleAlarm(any(), any(), any()) }
        } finally { unmockkObject(LiveTvRecorder, ProfileRepository, LiveTvClock, CalendarGuideSessions, RecordingPlatform, LiveTvPreferences, LiveTvFiles) }
    }
}
