package com.nuvio.app.features.livetv

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.nuvio.app.features.livetv.record.CalendarRecordingAlarm
import io.mockk.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

/** Real scoped Android adapter/PendingIntent, controlled AlarmManager failures; no alarm fires. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarRecordingAlarmTest {
    private fun context(manager: AlarmManager?): Context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getSystemService(name: String): Any? = if (name == Context.ALARM_SERVICE) manager else super.getSystemService(name)
    }

    @Test fun alarmManagerFailureIsRejectedAndRetryUsesTheSamePendingJobIdentity() {
        val manager = mockk<AlarmManager>()
        val attempts = mutableListOf<PendingIntent>()
        every { manager.canScheduleExactAlarms() } returns true
        every { manager.setExactAndAllowWhileIdle(any(), any(), any()) } answers {
            attempts += arg<PendingIntent>(2)
            if (attempts.size == 1) throw SecurityException("Alarm denied")
        }
        val context = context(manager)
        val at = System.currentTimeMillis() + 60_000
        assertFalse(CalendarRecordingAlarm.schedule(context, "calendar-job", at) { true })
        assertTrue(CalendarRecordingAlarm.schedule(context, "calendar-job", at) { true })
        assertEquals(2, attempts.size)
        assertEquals(attempts.first(), attempts.last())
    }

    @Test fun missingPermissionManagerPastTimeOrRetiredOwnerNeverArmsAnAlarm() {
        val manager = mockk<AlarmManager>()
        every { manager.canScheduleExactAlarms() } returns false
        val at = System.currentTimeMillis() + 60_000
        assertFalse(CalendarRecordingAlarm.schedule(context(manager), "job", at) { true })
        every { manager.canScheduleExactAlarms() } returns true
        assertFalse(CalendarRecordingAlarm.schedule(context(null), "job", at) { true })
        assertFalse(CalendarRecordingAlarm.schedule(context(manager), "job", 1) { true })
        var checks = 0
        assertFalse(CalendarRecordingAlarm.schedule(context(manager), "job", at) { ++checks < 2 })
        assertEquals(2, checks)
        verify(exactly = 0) { manager.setExactAndAllowWhileIdle(any(), any(), any()) }
    }
}
