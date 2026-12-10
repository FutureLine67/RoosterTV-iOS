package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.ui.sports.gameExtrasTabs
import kotlin.test.*

class SportsTopPlayersTest {
    private fun team(id: String) = TeamInfo("nba", id, "Team $id", "Team $id", id, null, null, null, null)
    private val sides = listOf(Side(team("A"), "10", null, false, false), Side(team("B"), "8", null, false, true))
    private val event = SportsEvent("game", "nba", 1L, true, GameState.LIVE, "A at B", null, null, sides[0], sides[1])

    @Test fun actualSummaryParserRetainsAthleteIdentityPhotosAndOtherBoxScorePlayers() {
        val extras = SportsExtras.parse(JSONObject("""{
          "leaders":[{"team":{"id":"A"},"leaders":[
            {"displayName":"Points","leaders":[{"displayValue":"24","value":24,"athlete":{"id":"1","displayName":"Alex Example","jersey":"12","position":{"abbreviation":"F"},"headshot":{"href":"https://images.example/one.png"}}}]},
            {"displayName":"Rebounds","leaders":[{"displayValue":"8","athlete":{"id":"1","displayName":"Alex Example"}}]}]}],
          "boxscore":{"players":[{"team":{"id":"A"},"statistics":[{"labels":["PTS","REB","AST"],"athletes":[
            {"athlete":{"id":"1","displayName":"Alex Example"},"stats":["24","8","3"]},
            {"athlete":{"id":"2","displayName":"Case Example","position":{"displayName":"Guard"}},"stats":["18","4","5"]},
            {"athlete":{"id":"3","displayName":"Did Not Play"},"didNotPlay":true,"stats":["99","9","9"]}]}]}]}
        }"""), event, Sport.BASKETBALL)
        assertEquals(2, extras.performers.size)
        assertEquals("1", extras.performers.first().athleteId)
        assertEquals("https://images.example/one.png", extras.performers.first().photo)
        assertEquals("12", extras.performers.first().jersey)
        assertEquals(24.0, extras.performers.first().value)
        assertEquals(listOf("Alex Example", "Case Example"), extras.standouts.map { it.name })
        val cards = sportsTopPlayerCards(extras, sides)
        assertEquals(listOf("Alex Example", "Case Example"), cards.map { it.player.name })
        assertTrue(cards.first().top)
        assertTrue(cards.first().line.contains("REBOUNDS: 8"))
        assertTrue(cards.last().other)
        assertEquals("A", cards.last().team?.id)
    }

    @Test fun missingIdsPhotosAndTeamsKeepUsefulFallbackWithoutMixingSameNamedOpponents() {
        val extras = GameExtras(performers = listOf(
            Performer("POINTS", "Same Name", "20", "A", value = 20.0),
            Performer("ASSISTS", "Same Name", "5", "A"),
            Performer("POINTS", "Same Name", "18", "B", value = 18.0),
            Performer("SAVES", "Unknown Team", "7", null),
        ))
        val cards = sportsTopPlayerCards(extras, sides)
        assertEquals(3, cards.size)
        assertEquals(listOf("A", "B", null), cards.map { it.team?.id })
        assertEquals("", cards.first().player.id)
        assertNull(cards.first().player.photo)
        assertEquals("SN", cards.first().player.initials())
        assertEquals("SAVES: 7", cards.last().line)
    }

    @Test fun otherPlayersAreBoundedAndNeverDuplicateTheExistingLeaders() {
        val extras = GameExtras(performers = listOf(Performer("POINTS", "Leader", "20", "A", athleteId = "1")),
            standouts = (1..20).map { Standout(if (it == 1) "Leader" else "Player $it", "$it PTS", "A", "$it") })
        val cards = sportsTopPlayerCards(extras, sides)
        assertEquals(4, cards.size)
        assertEquals(1, cards.count { it.player.name == "Leader" })
        assertEquals(3, cards.count { it.other })
    }

    @Test fun existingHideScoresAndPreGameGatesAlsoCoverStandoutsOnlySummaries() {
        val extras = GameExtras(standouts = listOf(Standout("Alex Example", "24 PTS", "A")))
        assertTrue(gameExtrasTabs(event, extras, sides, hideScores = false).any { it.title == "Stats" })
        assertFalse(gameExtrasTabs(event, extras, sides, hideScores = true).any { it.title == "Stats" })
        assertFalse(gameExtrasTabs(event.copy(state = GameState.PRE), extras, sides, hideScores = false).any { it.title == "Stats" })
    }
}
