package com.nuvio.app.features.livetv.record

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/** Ordinary alarms retain their existing behavior; only a new phone plan needs this acknowledgment. */
internal object CalendarRecordingAlarm {
    fun schedule(context: Context, id: String, atMs: Long, current: () -> Boolean): Boolean = runCatching {
        if (id.isBlank() || id.length > 160 || atMs <= System.currentTimeMillis() || !current()) return@runCatching false
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return@runCatching false
        if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) return@runCatching false
        val intent = Intent(context, RecordingAlarmReceiver::class.java).setAction(RecordingAlarmReceiver.ACTION_FIRE)
            .putExtra(RecordingAlarmReceiver.EXTRA_ID, id)
        val pending = PendingIntent.getBroadcast(context, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (!current() || atMs <= System.currentTimeMillis()) return@runCatching false
        alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
        true
    }.getOrDefault(false)
}
