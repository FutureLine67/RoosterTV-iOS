package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.model.LiveTvClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class MatchCenterStandings(val table: Standings, val projected: Boolean)

/** Caches the provider's official tables and the finished fixtures needed for projections. */
internal class SportsMatchCenterTables(private val feeds: SportsFeeds) {
    private data class Official(val checkedAt: Long, val snapshots: List<Standings>)
    private data class MonthlyResults(val checkedAt: Long, val games: List<SportsEvent>?)

    private val lock = Mutex()
    private val official = LinkedHashMap<String, Official>()
    private val results = LinkedHashMap<Pair<String, Int>, MonthlyResults>()

    suspend fun load(
        league: League,
        event: SportsEvent,
        saved: Standings?,
        delayMs: Long,
        displayedGames: () -> List<SportsEvent>,
    ): MatchCenterStandings? = withContext(Dispatchers.Default) {
        lock.withLock {
            val snapshots = officialTables(league)
            val now = LiveTvClock.nowMs()
            // A fresh table can already contain finals that Score Delay still hides.
            val table = (snapshots + listOfNotNull(saved)).filter { it.fetchedAt <= now - delayMs }
                .maxByOrNull { it.fetchedAt } ?: return@withLock null
            val canProject = SportsLiveStandings.supports(league.id) && displayedGames().any {
                it.leagueId == league.id && it.state == GameState.LIVE && it.hasScore
            }
            val history = if (canProject) pastResults(league, table, event, now, delayMs) else null
            val projected = history?.let { (firstMonth, past) ->
                val recent = displayedGames().filter { it.leagueId == league.id && monthIndex(it.startMs) >= firstMonth }
                SportsLiveStandings.project(table, (recent + past).distinctBy { it.espnId ?: it.id }, now)
            }
            // Every other football league: the simpler live table (live scores counted in as they stand).
            val simple = if (projected == null && SportsLiveTable.supports(league.sport, table.kind))
                SportsLiveTable.project(table, displayedGames().filter { it.leagueId == league.id }, event) else null
            MatchCenterStandings(projected ?: simple ?: table, projected != null || simple != null)
        }
    }

    private suspend fun officialTables(league: League): List<Standings> {
        val old = official.remove(league.id)
        if (old != null) {
            official[league.id] = old
            if (LiveTvClock.nowMs() - old.checkedAt < REFRESH_MS) return old.snapshots
        }
        val table = providerResult {
            if (league.id.startsWith("tsdb/")) {
                Standings.parseTsdb(league, feeds.footballLeagueRaw(league.id.removePrefix("tsdb/")))
            } else {
                val url = Standings.espnUrl(league) ?: return@providerResult null
                Standings.parseEspn(league, feeds.standingsRaw(url))
            }
        }?.takeIf { it.groups.any { group -> group.rows.isNotEmpty() } }
        val snapshots = (old?.snapshots.orEmpty() + listOfNotNull(table)).takeLast(8)
        official[league.id] = Official(LiveTvClock.nowMs(), snapshots)
        if (official.size > 6) official.remove(official.keys.first())
        return snapshots
    }

    private suspend fun pastResults(
        league: League,
        table: Standings,
        event: SportsEvent,
        now: Long,
        delayMs: Long,
    ): Pair<Int, List<SportsEvent>>? {
        val year = table.season?.take(4)?.toIntOrNull() ?: return null
        val first = year * 12 + 6 // July begins the European season.
        val current = monthIndex(now)
        if (current !in first..(first + 11) || monthIndex(event.startMs) !in first..current) return null
        val safeBefore = now - maxOf(delayMs, DAY_MS)
        val last = monthIndex(safeBefore)
        return first to buildList {
            for (month in first..last) {
                currentCoroutineContext().ensureActive()
                val games = monthResults(league, month, year, current, now) ?: return null
                addAll(games.filter { it.startMs < safeBefore })
            }
        }
    }

    private suspend fun monthResults(league: League, month: Int, year: Int, current: Int, now: Long): List<SportsEvent>? {
        val key = league.id to month
        val old = results.remove(key)
        if (old != null) results[key] = old
        val maxAge = when {
            old?.games == null -> REFRESH_MS
            month >= current - 1 -> 5 * REFRESH_MS
            else -> DAY_MS
        }
        if (old != null && now - old.checkedAt < maxAge) return old.games
        val monthKey = (month / 12).toString() + (month % 12 + 1).toString().padStart(2, '0')
        val games = providerResult {
            SportsFeeds.parseScoreboard(league, feeds.scoreboardDayRaw(league, monthKey), regularSeasonYear = year)
                .filter { it.state == GameState.POST && it.hasScore && monthIndex(it.startMs) == month }
        } ?: old?.games
        results[key] = MonthlyResults(LiveTvClock.nowMs(), games)
        if (results.size > 24) results.remove(results.keys.first())
        return games
    }

    private suspend fun <T> providerResult(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val REFRESH_MS = 120_000L
        const val DAY_MS = 86_400_000L

        fun monthIndex(ms: Long): Int {
            val key = SportsDates.monthKey(ms)
            return key.substring(0, 4).toInt() * 12 + key.substring(4).toInt() - 1
        }
    }
}
