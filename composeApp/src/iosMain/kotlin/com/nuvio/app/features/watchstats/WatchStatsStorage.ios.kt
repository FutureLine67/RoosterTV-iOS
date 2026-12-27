package com.nuvio.app.features.watchstats

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitWeekday
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

internal actual object WatchStatsStorage : WatchStatsStore {
    private const val prefix = "nuvio_watch_stats_"
    private val defaults get() = NSUserDefaults.standardUserDefaults

    actual override fun keys(): Set<String> = defaults.dictionaryRepresentation().keys.asSequence()
        .filterIsInstance<String>().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    actual override fun load(key: String): String? = defaults.stringForKey(prefix + key)
    actual override fun save(key: String, value: String) = defaults.setObject(value, forKey = prefix + key)
    actual override fun remove(key: String) = defaults.removeObjectForKey(prefix + key)
}

internal actual fun watchStatsLocalDay(epochMs: Long): WatchStatsDay {
    val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian) ?: NSCalendar.currentCalendar
    val date = NSDate.dateWithTimeIntervalSince1970(epochMs / 1_000.0)
    val start = calendar.startOfDayForDate(date)
    val startMs = (start.timeIntervalSince1970 * 1_000.0).toLong()
    val next = calendar.dateByAddingUnit(NSCalendarUnitDay, value = 1, toDate = start, options = 0uL)
    val parts = calendar.components(
        NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitWeekday,
        fromDate = date,
    )
    val key = "${parts.year}-${parts.month.toString().padStart(2, '0')}-${parts.day.toString().padStart(2, '0')}"
    val mondayBased = (parts.weekday.toInt() + 5) % 7 + 1
    return WatchStatsDay(key, mondayBased, startMs, next?.let { (it.timeIntervalSince1970 * 1_000.0).toLong() }
        ?: (startMs + 86_400_000L))
}
