package com.nuvio.app.features.watchstats

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.ZoneId

internal actual object WatchStatsStorage : WatchStatsStore {
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences("nuvio_watch_stats", Context.MODE_PRIVATE)
    }

    actual override fun keys(): Set<String> = preferences?.all?.keys.orEmpty()
    actual override fun load(key: String): String? = preferences?.getString(key, null)
    actual override fun save(key: String, value: String) { preferences?.edit()?.putString(key, value)?.apply() }
    actual override fun remove(key: String) { preferences?.edit()?.remove(key)?.apply() }
}

internal actual fun watchStatsLocalDay(epochMs: Long): WatchStatsDay {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    return WatchStatsDay(
        day.toString(), day.dayOfWeek.value,
        day.atStartOfDay(zone).toInstant().toEpochMilli(),
        day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
    )
}
