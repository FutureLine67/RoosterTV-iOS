package com.nuvio.app.features.watchstats

import kotlinx.serialization.Serializable

internal enum class WatchActivityKind { MOVIE, EPISODE, LIVE }

internal data class WatchActivity(
    val profileId: Int,
    val kind: WatchActivityKind,
    val key: String,
    val label: String,
    val genres: List<String> = emptyList(),
)

internal enum class WatchStatsRange { TODAY, THIS_WEEK, ALL_TIME }

@Serializable
internal data class WatchStatsBreakdown(val name: String, val count: Long, val durationMillis: Long)

internal data class WatchStatsSummary(
    val liveMillis: Long = 0,
    val onDemandMillis: Long = 0,
    val moviePlays: Long = 0,
    val episodePlays: Long = 0,
    val channels: List<WatchStatsBreakdown> = emptyList(),
    val genres: List<WatchStatsBreakdown> = emptyList(),
)

internal data class WatchStatsDay(val key: String, val weekday: Int, val startMs: Long, val nextStartMs: Long)

internal expect fun watchStatsLocalDay(epochMs: Long): WatchStatsDay

internal data class WatchStatsDaySlice(val key: String, val durationMs: Long, val plays: Int)

internal fun watchStatsDaySlices(
    startedAtMs: Long,
    durationMs: Long,
    plays: Int,
    dayAt: (Long) -> WatchStatsDay,
): List<WatchStatsDaySlice> {
    if (durationMs == 0L) return listOf(WatchStatsDaySlice(dayAt(startedAtMs).key, 0, plays))
    val endMs = startedAtMs + durationMs
    return buildList {
        var from = startedAtMs
        while (from < endMs) {
            val day = dayAt(from)
            val until = if (day.nextStartMs > from) minOf(endMs, day.nextStartMs) else endMs
            add(WatchStatsDaySlice(day.key, until - from, if (from == startedAtMs) plays else 0))
            from = until
        }
    }
}

/** Only totals and channel/genre aggregates are persisted. Title identifiers stay in the player. */
@Serializable
internal data class WatchStatsBucket(
    private var liveMillis: Long = 0,
    private var onDemandMillis: Long = 0,
    private var moviePlays: Long = 0,
    private var episodePlays: Long = 0,
    private val channels: MutableMap<String, WatchStatsBreakdown> = mutableMapOf(),
    private val genres: MutableMap<String, WatchStatsBreakdown> = mutableMapOf(),
) {
    fun record(activity: WatchActivity, durationMs: Long, plays: Int) {
        when (activity.kind) {
            WatchActivityKind.LIVE -> {
                liveMillis += durationMs
                channels.add(activity.key, WatchStatsBreakdown(activity.label, plays.toLong(), durationMs))
            }
            WatchActivityKind.MOVIE -> {
                onDemandMillis += durationMs
                moviePlays += plays
            }
            WatchActivityKind.EPISODE -> {
                onDemandMillis += durationMs
                episodePlays += plays
            }
        }
        for (genre in activity.genres) genres.add(genre.lowercase(), WatchStatsBreakdown(genre, plays.toLong(), durationMs))
        channels.pruneMemory()
        genres.pruneMemory()
    }

    fun merge(other: WatchStatsBucket) {
        liveMillis += other.liveMillis
        onDemandMillis += other.onDemandMillis
        moviePlays += other.moviePlays
        episodePlays += other.episodePlays
        other.channels.forEach { (key, value) -> channels.add(key, value) }
        other.genres.forEach { (key, value) -> genres.add(key, value) }
    }

    fun summary() = WatchStatsSummary(
        liveMillis, onDemandMillis, moviePlays, episodePlays,
        channels.values.sortedWith(rankOrder), genres.values.sortedWith(rankOrder),
    )

    fun forStorage() = copy(channels = channels.top(MAX_SAVED), genres = genres.top(MAX_SAVED))

    private fun MutableMap<String, WatchStatsBreakdown>.add(key: String, value: WatchStatsBreakdown) {
        val previous = this[key]
        this[key] = if (previous == null) value else value.copy(
            count = previous.count + value.count,
            durationMillis = previous.durationMillis + value.durationMillis,
        )
    }

    private fun MutableMap<String, WatchStatsBreakdown>.pruneMemory() {
        if (size <= MAX_IN_MEMORY) return
        val retained = top(MAX_IN_MEMORY / 2)
        clear()
        putAll(retained)
    }

    private fun Map<String, WatchStatsBreakdown>.top(count: Int): MutableMap<String, WatchStatsBreakdown> =
        if (size <= count) toMutableMap() else entries.sortedWith(compareBy(rankOrder) { it.value }).take(count)
            .associateTo(mutableMapOf()) { it.key to it.value }

    companion object {
        private const val MAX_SAVED = 100
        private const val MAX_IN_MEMORY = 400
        private val rankOrder = compareByDescending(WatchStatsBreakdown::durationMillis)
            .thenByDescending(WatchStatsBreakdown::count)
            .thenBy { it.name.lowercase() }
    }
}
