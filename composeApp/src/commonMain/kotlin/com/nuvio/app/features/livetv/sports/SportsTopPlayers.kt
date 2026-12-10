package com.nuvio.app.features.livetv.sports

internal data class SportsAthleteCard(val player: SportsPlayer, val team: TeamInfo?, val line: String, val top: Boolean = false, val other: Boolean = false)

/** Build only from the already-published GameExtras, so stats retain Score Delay. */
internal fun sportsTopPlayerCards(extras: GameExtras, sides: List<Side>): List<SportsAthleteCard> {
    fun same(teamA: String?, idA: String?, nameA: String, teamB: String?, idB: String?, nameB: String): Boolean =
        teamA == teamB && if (idA != null && idB != null) idA == idB else SportsCatalog.norm(nameA) == SportsCatalog.norm(nameB)
    val first = extras.performers.firstOrNull()?.category
    val best = extras.performers.filter { it.category == first }.maxByOrNull { it.value?.takeIf(Double::isFinite) ?: -1.0 }
    val grouped = ArrayList<MutableList<Performer>>()
    extras.performers.take(10).forEach { athlete ->
        val group = grouped.firstOrNull { it.first().let { other -> same(athlete.teamId, athlete.athleteId, athlete.name, other.teamId, other.athleteId, other.name) } }
        if (group == null) grouped += mutableListOf(athlete) else group += athlete
    }
    val leaders = grouped.map { entries ->
        val athlete = entries.first()
        val photo = entries.firstNotNullOfOrNull { sportsPlayerPhoto(it.photo) }
        SportsAthleteCard(
            SportsPlayer(athlete.athleteId.orEmpty(), athlete.name, athlete.jersey, athlete.position, photo = photo),
            sides.firstOrNull { it.team.id == athlete.teamId }?.team,
            entries.distinctBy { it.category }.joinToString(" · ") { "${it.category}: ${it.line}" },
            top = best != null && same(athlete.teamId, athlete.athleteId, athlete.name, best.teamId, best.athleteId, best.name),
        )
    }.sortedByDescending { it.top }
    val others = extras.standouts.asSequence().filter { athlete ->
        extras.performers.none { same(athlete.teamId, athlete.athleteId, athlete.name, it.teamId, it.athleteId, it.name) }
    }.distinctBy { "${it.teamId}|${it.athleteId ?: SportsCatalog.norm(it.name)}" }.take(3).map { athlete ->
        SportsAthleteCard(SportsPlayer(athlete.athleteId.orEmpty(), athlete.name, athlete.jersey, athlete.position, photo = sportsPlayerPhoto(athlete.photo)),
            sides.firstOrNull { it.team.id == athlete.teamId }?.team, athlete.line, other = true)
    }.toList()
    return leaders + others
}
