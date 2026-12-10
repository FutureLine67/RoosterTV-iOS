package com.nuvio.app.features.livetv.sports

/*
 * The live table for any football league: the table as it would be if every game on right now
 * ended at its current score (3 for a win, 1 for a draw). Built from the table and the live
 * scores we already have, so it costs no extra requests. Used where [SportsLiveStandings] (its
 * stricter projection, checked against the season's results) doesn't cover the league. Games that
 * have finished are left to the table itself (counting them here too would count them twice).
 */
internal object SportsLiveTable {

    /** Leagues whose tables work this way (points for a win and a draw). */
    fun supports(sport: Sport?, kind: StandingsKind?): Boolean = sport == Sport.FOOTBALL && kind == StandingsKind.TABLE

    private fun Map<String, String>.int(vararg keys: String): Int? {
        for (k in keys) this[k]?.trim()?.removePrefix("+")?.toDoubleOrNull()?.let { return it.toInt() }
        return null
    }

    private fun norm(s: String?): String = (s ?: "").lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    private fun rowFor(rows: List<StandingsRow>, team: TeamInfo): StandingsRow? =
        rows.firstOrNull { it.id == team.id } ?: rows.firstOrNull { r ->
            val n = norm(r.name)
            n.isNotEmpty() && (n == norm(team.name) || n == norm(team.fullName) || norm(r.shortName) == norm(team.name))
        }

    /**
     * [table] with every live game of [watching]'s league in [events] counted in, places and
     * points redone (points › goal difference › goals scored › wins › old place). Only groups
     * with a live team change. Null when no live game touches the table.
     */
    fun project(table: Standings, events: List<SportsEvent>, watching: SportsEvent): Standings? {
        val live = (listOf(watching) + events.filter { it.leagueId == watching.leagueId && it.id != watching.id })
            .distinctBy { it.id }
            .filter { it.state == GameState.LIVE && it.hasScore && it.home != null && it.away != null }
        if (live.isEmpty()) return null
        var counted = 0
        val groups = table.groups.map { group ->
            class Line(val row: StandingsRow, var p: Int, var w: Int, var d: Int, var l: Int, var gd: Int, var gf: Int?, var ga: Int?, var pts: Int, var touched: Boolean = false)
            val lines = group.rows.map { r ->
                val v = r.values
                Line(r, v.int("gamesPlayed") ?: 0, v.int("wins") ?: 0, v.int("ties") ?: 0, v.int("losses") ?: 0,
                    v.int("pointDifferential", "differential") ?: 0, v.int("pointsFor", "goalsFor"), v.int("pointsAgainst", "goalsAgainst"), v.int("points") ?: 0)
            }
            val byId = lines.associateBy { it.row.id }
            for (ev in live) {
                val home = rowFor(group.rows, ev.home!!.team)?.let { byId[it.id] }
                val away = rowFor(group.rows, ev.away!!.team)?.let { byId[it.id] }
                if (home == null && away == null) continue
                val hs = ev.home.score?.toDoubleOrNull()?.toInt() ?: continue
                val aws = ev.away.score?.toDoubleOrNull()?.toInt() ?: continue
                counted++
                fun apply(x: Line?, us: Int, them: Int) {
                    x ?: return
                    x.touched = true
                    x.p += 1; x.gd += us - them
                    x.gf = x.gf?.plus(us); x.ga = x.ga?.plus(them)
                    when {
                        us > them -> { x.w += 1; x.pts += 3 }
                        us == them -> { x.d += 1; x.pts += 1 }
                        else -> x.l += 1
                    }
                }
                apply(home, hs, aws)
                apply(away, aws, hs)
            }
            if (lines.none { it.touched }) return@map group
            val sorted = lines.sortedWith(
                compareByDescending<Line> { it.pts }.thenByDescending { it.gd }.thenByDescending { it.gf ?: 0 }
                    .thenByDescending { it.w }.thenBy { it.row.pos }
            )
            val zones = group.rows.associate { it.pos to it.zone }
            group.copy(rows = sorted.mapIndexed { i, x ->
                if (!x.touched && x.row.pos == i + 1) return@mapIndexed x.row
                val v = x.row.values.toMutableMap()
                fun put(key: String, n: Int?) { if (n != null && key in v) v[key] = n.toString() }
                put("gamesPlayed", x.p); put("wins", x.w); put("ties", x.d); put("losses", x.l)
                put("points", x.pts); put("pointsFor", x.gf); put("goalsFor", x.gf); put("pointsAgainst", x.ga); put("goalsAgainst", x.ga)
                listOf("pointDifferential", "differential").forEach { k -> if (k in v) v[k] = if (x.gd > 0) "+${x.gd}" else x.gd.toString() }
                // Zones (Champions League, relegation…) belong to places, not teams.
                x.row.copy(pos = i + 1, values = v, zone = zones[i + 1], change = x.row.pos - (i + 1))
            })
        }
        return if (counted == 0) null else table.copy(groups = groups)
    }
}
