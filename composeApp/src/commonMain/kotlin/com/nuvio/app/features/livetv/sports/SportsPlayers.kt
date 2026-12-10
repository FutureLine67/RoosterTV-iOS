package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.data.CivilTime
import com.nuvio.app.features.livetv.data.LiveTvTimeZones
import com.nuvio.app.features.livetv.model.LiveTvClock

/** Public roster metadata from Brian's SportsDB files, separate from movie/cast profiles. */
internal data class SportsPlayer(
    val id: String,
    val name: String,
    val number: String? = null,
    val position: String? = null,
    val country: String? = null,
    val born: String? = null,
    val height: String? = null,
    val weight: String? = null,
    val side: String? = null,
    val photo: String? = null,
    val bio: String? = null,
) {
    fun age(nowMs: Long = LiveTvClock.nowMs()): Int? {
        val date = born?.takeIf { Regex("""\d{4}-\d{2}-\d{2}""").matches(it) } ?: return null
        val birth = SportsDates.parseIso(date)?.let { CivilTime.atUtc(it) } ?: return null
        if ("${birth.year.toString().padStart(4, '0')}-${birth.month.toString().padStart(2, '0')}-${birth.day.toString().padStart(2, '0')}" != date) return null
        val today = CivilTime.at(nowMs, LiveTvTimeZones.SYSTEM)
        return (today.year - birth.year - if (today.month < birth.month || (today.month == birth.month && today.day < birth.day)) 1 else 0)
            .takeIf { it in 10..100 }
    }

    fun initials(): String = name.split(Regex("\\s+")).filter { it.isNotBlank() }.let {
        (it.firstOrNull()?.take(1).orEmpty() + if (it.size > 1) it.last().take(1) else "").uppercase()
    }

    fun smallPhoto(): String? = photo?.let {
        if (it.contains("thesportsdb.com/", ignoreCase = true) && '?' !in it &&
            listOf("/small", "/medium", "/tiny").none(it::endsWith)) "$it/small" else it
    }
}

internal data class SportsRoster(val players: List<SportsPlayer>)

internal fun sportsPlayerPhoto(raw: String?): String? = raw?.trim()?.takeIf {
    it.length <= 2048 && (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
        it.none { c -> c.isWhitespace() || c.code < 32 }
}

internal object SportsPlayers {
    const val INDEX_BYTES = 2 * 1024 * 1024
    const val ROSTER_BYTES = 512 * 1024
    private const val MAX_TEAMS = 16_000
    private const val MAX_PLAYERS = 256
    private val safeId = Regex("""\d{1,12}""")
    data class Entry(val id: String, val name: String, val others: List<String>, val league: String)

    private fun JSONObject.text(key: String, max: Int = 160) = optString(key).trim()
        .takeIf { it.isNotEmpty() && !it.equals("null", true) }?.take(max)

    fun parseIndex(raw: String): List<Entry> {
        require(raw.length <= INDEX_BYTES)
        val array = JSONObject(raw).optJSONArray("teams") ?: error("Invalid roster index")
        require(array.length() <= MAX_TEAMS)
        return (0 until array.length()).mapNotNull { i ->
            val entry = array.optJSONObject(i) ?: return@mapNotNull null
            val id = entry.text("id")?.takeIf(safeId::matches) ?: return@mapNotNull null
            val name = entry.text("n") ?: return@mapNotNull null
            val aliases = entry.optJSONArray("a")?.let { a -> (0 until minOf(a.length(), 12)).mapNotNull {
                a.optString(it).trim().takeIf { n -> n.isNotBlank() && n != "null" }?.take(160)
            } }.orEmpty()
            Entry(id, name, aliases, entry.text("l").orEmpty())
        }.distinctBy { it.id }
    }

    fun parseRoster(raw: String): SportsRoster {
        require(raw.length <= ROSTER_BYTES)
        val array = JSONObject(raw).optJSONArray("players") ?: error("Invalid roster")
        require(array.length() <= MAX_PLAYERS)
        return SportsRoster((0 until array.length()).mapNotNull { i ->
            val entry = array.optJSONObject(i) ?: return@mapNotNull null
            val name = entry.text("n") ?: return@mapNotNull null
            SportsPlayer(entry.text("id").orEmpty(), name, entry.text("num", 12), entry.text("pos", 80),
                entry.text("nat", 80), entry.text("born", 160), entry.text("h", 40), entry.text("w", 40), entry.text("side", 40),
                sportsPlayerPhoto(entry.text("img", 2049)), entry.text("bio", 2500))
        }.distinctBy { it.id.takeIf(String::isNotBlank) ?: SportsCatalog.norm(it.name) })
    }

    /** Prefer the matching league; ambiguity must never attach another club's roster. */
    fun find(team: TeamInfo, entries: List<Entry>): Entry? {
        val wanted = listOf(team.fullName, team.name, team.location?.let { "$it ${team.name}" }.orEmpty())
            .filter(String::isNotBlank).map(SportsCatalog::norm).toSet()
        val requestedLeague = SportsCatalog.league(team.leagueId)
        val league = SportsCatalog.norm(requestedLeague?.name.orEmpty())
        fun compatible(entry: Entry): Boolean {
            val found = SportsCatalog.norm(entry.league)
            if (requestedLeague == null || found.isBlank()) return true
            // NBA is a substring of WNBA, as is men's college basketball of women's.
            // Resolve known names/abbreviations before the loose SportsDB-name fallback.
            val known = (SportsCatalog.leagues + SportsCatalog.extra).filter { candidate ->
                listOf(candidate.name, candidate.short, candidate.id).any { SportsCatalog.norm(it) == found }
            }
            if (known.isNotEmpty()) return known.any { it.id == requestedLeague.id }
            return found.contains(league) || league.contains(found)
        }
        val hits = entries.filter { e -> (listOf(e.name) + e.others).any { SportsCatalog.norm(it) in wanted } }
            .filter(::compatible)
        if (hits.size <= 1) return hits.firstOrNull()
        val sameLeague = hits.filter { SportsCatalog.norm(it.league).let { l -> l.isNotBlank() && league.isNotBlank() && (l.contains(league) || league.contains(l)) } }
        if (sameLeague.size == 1) return sameLeague.single()
        return hits.filter { it.name.equals(team.fullName, true) }.singleOrNull()
    }

    fun grouped(players: List<SportsPlayer>): List<Pair<String?, List<SportsPlayer>>> {
        val order = listOf("goalkeeper", "defender", "midfielder", "forward", "striker")
        fun rank(value: String?) = order.indexOfFirst { value.orEmpty().contains(it, true) }.takeIf { it >= 0 } ?: 99
        return players.groupBy { it.position }.toList().sortedWith(compareBy({ rank(it.first) }, { it.first.orEmpty() }))
            .map { (position, group) -> position to group.sortedWith(compareBy({ it.number?.toIntOrNull() ?: Int.MAX_VALUE }, { it.name })) }
    }

    fun rosterPlayer(roster: SportsRoster?, name: String): SportsPlayer? = roster?.players
        ?.filter { SportsCatalog.norm(it.name) == SportsCatalog.norm(name) }?.singleOrNull()
}
