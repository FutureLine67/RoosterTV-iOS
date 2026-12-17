package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.calendar.*
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.Reminder
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import io.mockk.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarReminderAlarmTest {
    @Test fun existingDurableDefinitionRetriesItsFailedReminderAlarmWithoutTogglingOrRecording() = runBlocking {
        mockkObject(LiveTvPreferences, RecordingPlatform, LiveTvClock)
        try {
            val now = 1_800_000_000_000L
            val reminder = Reminder("channel", "Channel", "Show", now + 60_000)
            var state = LiveUserState(reminders = listOf(reminder))
            every { LiveTvPreferences.currentUserState() } answers { state }
            every { LiveTvPreferences.reminderLeadMinutes } returns MutableStateFlow(5)
            every { LiveTvClock.nowMs() } returns now
            every { RecordingPlatform.notificationsAllowed() } returns true
            every { RecordingPlatform.canScheduleExact() } returns true
            var permit = false
            val attempts = mutableListOf<Pair<String, Long>>()
            coEvery { RecordingPlatform.scheduleCalendarAlarm(any(), any(), any()) } coAnswers {
                attempts += arg<String>(0) to arg<Long>(1)
                permit && arg<() -> Boolean>(2).invoke()
            }
            val rejected = assertIs<CalendarPlanCommitResult.Rejected>(LiveTvReminders.armCalendarPlan(reminder) { true })
            assertEquals(CalendarPlanRejection.UNAVAILABLE, rejected.reason)
            permit = true
            assertIs<CalendarPlanCommitResult.AlreadyPresent>(LiveTvReminders.armCalendarPlan(reminder) { true })
            val expected = LiveTvAlarms.REMINDER + LiveTvReminders.idOf(reminder)
            assertEquals(listOf(expected to now + 1_000, expected to now + 1_000), attempts)
            assertEquals(listOf(reminder), state.reminders)
            assertIs<CalendarPlanCommitResult.Rejected>(LiveTvReminders.armCalendarPlan(reminder) { false })
            state = LiveUserState()
            assertIs<CalendarPlanCommitResult.Rejected>(LiveTvReminders.armCalendarPlan(reminder) { true })
            assertEquals(2, attempts.size)
            verify(exactly = 0) { LiveTvPreferences.addReminder(any()) }
            verify(exactly = 0) { LiveTvPreferences.removeReminder(any(), any()) }
            coVerify(exactly = 0) { RecordingPlatform.scheduleAlarm(any(), any(), any()) }
        } finally { unmockkObject(LiveTvClock, RecordingPlatform, LiveTvPreferences) }
    }
}
