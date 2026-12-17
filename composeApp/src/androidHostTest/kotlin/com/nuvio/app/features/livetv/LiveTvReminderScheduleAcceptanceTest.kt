package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.Reminder
import com.nuvio.app.features.livetv.record.LocalAlarmScope
import com.nuvio.app.features.livetv.record.RecordingPlatform
import com.nuvio.app.features.livetv.reminders.LiveTvReminders
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveTvReminderScheduleAcceptanceTest {
    @Test
    fun failedRequestIsNotMarkedArmedAndRetriesOnTheNextReconcile() = runBlocking {
        mockkObject(LiveTvPreferences, RecordingPlatform)
        try {
            every { LiveTvPreferences.pruneReminders(any()) } just Runs
            every { RecordingPlatform.cancelAlarm(any()) } just Runs
            coEvery { RecordingPlatform.reconcileAlarmRequests(any(), any()) } just Runs

            val attempts = mutableListOf<Pair<String, Long>>()
            coEvery { RecordingPlatform.scheduleAlarm(any(), any(), any()) } coAnswers {
                attempts += arg<String>(0) to arg<Long>(1)
                attempts.size > 1
            }

            val now = 1_800_000_000_000L
            val reminder = Reminder("schedule-acceptance-test", "Test channel", "Test show", now + 60_000L)
            val id = LiveTvAlarms.REMINDER + LiveTvReminders.idOf(reminder)

            LiveTvReminders.rearm(listOf(reminder), leadMs = 0L, now = now, useGuideSnapshot = false)
            LiveTvReminders.rearm(listOf(reminder), leadMs = 0L, now = now, useGuideSnapshot = false)

            assertEquals(listOf(id to reminder.startMs, id to reminder.startMs), attempts)
            coVerify(exactly = 2) { RecordingPlatform.scheduleAlarm(id, reminder.startMs, any()) }
            coVerify(exactly = 2) {
                RecordingPlatform.reconcileAlarmRequests(LocalAlarmScope.PROGRAMME_REMINDER, setOf(id))
            }
        } finally {
            unmockkObject(RecordingPlatform, LiveTvPreferences)
        }
    }
}
