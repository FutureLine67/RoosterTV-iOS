package com.nuvio.app.features.livetv.sports

import kotlin.test.*

class SportsPlayersTest {
    private fun team(league: String = "basketball/nba", name: String = "United") = TeamInfo(league, "espn-team", name, "Springfield $name", "SU", "Springfield", null, null, null)

    @Test fun indexFiltersUnsafeIdsAndDisambiguatesSameNamedTeamsByLeague() {
        val entries = SportsPlayers.parseIndex("""{"teams":[
            {"id":"42","n":"Springfield United","a":["United"],"l":"NBA"},
            {"id":"43","n":"Springfield United","a":["United"],"l":"NFL"},
            {"id":"../44","n":"Springfield United"},{"id":"42","n":"Duplicate"},null]}""")
        assertEquals(2, entries.size)
        assertEquals("42", SportsPlayers.find(team(), entries)?.id)
        assertEquals("43", SportsPlayers.find(team("football/nfl"), entries)?.id)
        assertNull(SportsPlayers.find(team("unknown"), entries))
    }

    @Test fun aUniqueNameDoesNotOverrideAKnownDifferentLeagueButMissingLeagueCanStillFallBack() {
        val wrong = SportsPlayers.parseIndex("""{"teams":[{"id":"43","n":"Springfield United","l":"NFL"}]}""")
        assertNull(SportsPlayers.find(team("basketball/nba"), wrong))
        assertEquals("43", SportsPlayers.find(team("football/nfl"), wrong)?.id)
        val missing = SportsPlayers.parseIndex("""{"teams":[{"id":"42","n":"Springfield United"}]}""")
        assertEquals("42", SportsPlayers.find(team("basketball/nba"), missing)?.id)
    }

    @Test fun knownNbaAndCollegeCohortsCannotMatchBySubstring() {
        for ((requested, wrongName) in listOf("basketball/nba" to "WNBA", "basketball/wnba" to "NBA",
            "basketball/mens-college-basketball" to "Women's College Basketball",
            "basketball/womens-college-basketball" to "Men's College Basketball")) {
            val wrong = SportsPlayers.parseIndex("""{"teams":[{"id":"43","n":"Springfield United","l":"$wrongName"}]}""")
            assertNull(SportsPlayers.find(team(requested), wrong), "$requested must not attach $wrongName")
        }
        val college = SportsPlayers.parseIndex("""{"teams":[
            {"id":"42","n":"Springfield United","l":"Men's College Basketball"},
            {"id":"43","n":"Springfield United","l":"Women's College Basketball"}]}""")
        assertEquals("42", SportsPlayers.find(team("basketball/mens-college-basketball"), college)?.id)
        assertEquals("43", SportsPlayers.find(team("basketball/womens-college-basketball"), college)?.id)
    }

    @Test fun rosterKeepsPartialPlayersDeduplicatesAndBoundsTextWithoutUnsafeImages() {
        val roster = SportsPlayers.parseRoster("""{"players":[
            {"id":"1","n":"  Alex Example  ","num":"12","pos":"Forward","img":"file:///private/image","bio":"${"a".repeat(2600)}"},
            {"id":"1","n":"Duplicate"},{"n":"Case Example"},{"n":"case example"},{"n":null},null]}""")
        assertEquals(listOf("Alex Example", "Case Example"), roster.players.map { it.name })
        assertNull(roster.players.first().photo)
        assertEquals(2500, roster.players.first().bio?.length)
        assertEquals("AE", roster.players.first().initials())
        assertEquals("", roster.players.last().id)
        assertEquals(listOf("12"), SportsPlayers.grouped(roster.players).first { it.first == "Forward" }.second.map { it.number })
    }

    @Test fun malformedOrOverlongCollectionsCannotReplaceAValidCache() {
        assertFails { SportsPlayers.parseIndex("{}") }
        assertFails { SportsPlayers.parseRoster("not JSON") }
        val players = (1..257).joinToString(",") { """{"id":"$it","n":"Player $it"}""" }
        assertFails { SportsPlayers.parseRoster("""{"players":[$players]}""") }
        assertEquals(emptyList(), SportsPlayers.parseRoster("""{"players":[]}""").players)
    }

    @Test fun missingBirthDateBadCalendarDateAndFutureBirthHaveNoFabricatedAge() {
        val today = SportsDates.parseIso("2026-07-15T12:00:00Z")!!
        val player = SportsPlayer("1", "Alex Example", born = "2000-01-01")
        assertEquals(26, player.age(today))
        for (date in listOf(null, "null", "2000-02-30", "2000-01-01junk", "2030-01-01")) assertNull(player.copy(born = date).age(today))
        assertEquals("https://www.thesportsdb.com/images/player.png/small", player.copy(photo = "https://www.thesportsdb.com/images/player.png").smallPhoto())
        assertEquals("https://espn.test/headshot.png", player.copy(photo = "https://espn.test/headshot.png").smallPhoto())
    }

    @Test fun rosterLookupUsesTheCurrentTeamsUnambiguousNameAndPreservesFallbackForMissingIdentity() {
        val roster = SportsRoster(listOf(SportsPlayer("1", "Alex Example", photo = null)))
        assertEquals("1", SportsPlayers.rosterPlayer(roster, "Álex Example")?.id)
        assertNull(SportsPlayers.rosterPlayer(roster, "Another Player"))
        assertNull(SportsPlayers.rosterPlayer(SportsRoster(roster.players + SportsPlayer("2", "Alex Example")), "Alex Example"))
        assertNull(sportsPlayerPhoto("javascript:alert(1)"))
    }
}
