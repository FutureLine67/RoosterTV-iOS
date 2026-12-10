package com.nuvio.app.features.livetv.calendar

import com.nuvio.app.features.livetv.sports.SportsDates

/** Saved movie airings are portable display choices. This projection has no scheduling side effect. */
internal object CalendarAirings {
    fun entries(follows: List<CalendarFollow>, now: Long): List<CalendarEntry> = follows.asSequence()
        .filter { it.isAiring && it.channelKey != null && it.stopMs > it.startMs && it.startMs > 0 &&
            it.id == CalendarFollow.airingId(it.channelKey, it.startMs) && it.stopMs > now - 14 * 86_400_000L }
        .take(200)
        .map { f -> CalendarEntry(
            key = f.id, kind = CalendarKind.MOVIE, contentId = f.imdbId ?: f.id, type = "movie", title = f.name,
            poster = f.poster, background = f.background, airMs = f.startMs, dayMs = SportsDates.dayOf(f.startMs),
            network = f.channelName, tags = listOf(CalendarTag.ON_TV), reasons = setOf(CalendarReason.BELL),
            runtimeMin = ((f.stopMs - f.startMs) / 60_000).toInt().takeIf { it > 0 },
            airingFollowId = f.id, airingChannelKey = f.channelKey,
            airingStopMs = f.stopMs,
        ) }.toList()
}
