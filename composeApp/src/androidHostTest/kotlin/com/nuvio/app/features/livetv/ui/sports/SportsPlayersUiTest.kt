package com.nuvio.app.features.livetv.ui.sports

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.sports.GameExtras
import com.nuvio.app.features.livetv.sports.Performer
import com.nuvio.app.features.livetv.sports.Side
import com.nuvio.app.features.livetv.sports.SportsAthleteCard
import com.nuvio.app.features.livetv.sports.SportsPlayer
import com.nuvio.app.features.livetv.sports.SportsRoster
import com.nuvio.app.features.livetv.sports.TeamInfo
import com.nuvio.app.features.livetv.sports.sportsTopPlayerCards
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual production touch components, with supplied roster data and no provider/account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SportsPlayersUiTest {
    @get:Rule val compose = createComposeRule()
    private val team = TeamInfo("nba", "A", "Example Team", "Example Team", "EX", null, null, null, null)

    @Test fun rosterOpensProfileAndBackReturnsToTheSameRosterBeforeLeavingTeamPage() {
        val player = SportsPlayer("1", "Alex Example", "12", "Forward", country = "Canada", bio = "A short player biography.")
        val roster = SportsRoster(listOf(player, SportsPlayer("2", "Case Example", position = "Guard")))
        val selected = mutableStateOf<SportsPlayer?>(null)
        var leftRoster = false
        compose.setContent {
            NuvioTheme {
                SportsRosterContent(team, SportsRosterState(false, roster), selected.value, onPick = { selected.value = it },
                    onBack = { if (selected.value != null) selected.value = null else leftRoster = true })
            }
        }
        compose.onNodeWithText("Alex Example").performClick()
        compose.onNodeWithText("A short player biography.").assertExists()
        compose.onNodeWithText("Canada").assertExists()
        compose.onNodeWithText("Case Example").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Case Example").assertExists()
        compose.runOnIdle { assertNull(selected.value); assertFalse(leftRoster) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertTrue(leftRoster) }
    }

    @Test fun emptyRosterHasAReadableFallbackAndBackRemainsAvailable() {
        var backed = false
        compose.setContent {
            NuvioTheme { SportsRosterContent(team, SportsRosterState(false), null, onPick = { error("No player available") }, onBack = { backed = true }) }
        }
        compose.onNodeWithText("No player roster is available for this team right now.").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertTrue(backed) }
    }

    @Test fun gameLeaderWithoutPhotoOrRosterOpensItsUsefulProfileAndKeepsPublishedGameStats() {
        val cards = sportsTopPlayerCards(GameExtras(performers = listOf(Performer("POINTS", "Alex Example", "24", "A", jersey = "12", position = "Forward", value = 24.0))),
            listOf(Side(team, "40", null, false, true)))
        val selected = mutableStateOf<SportsAthleteCard?>(null)
        compose.setContent {
            NuvioTheme {
                val pick = selected.value
                if (pick == null) SportsTopPlayersContent(cards) { selected.value = it }
                else Column {
                    SportsPlayerPageHeader("Player profile") { selected.value = null }
                    SportsPlayerDetail(pick.player, pick.team, pick.line)
                }
            }
        }
        compose.onNodeWithText("Alex Example").performClick()
        compose.onNodeWithText("This game").assertExists()
        compose.onNodeWithText("POINTS: 24").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertNull(selected.value) }
        compose.onNodeWithText("Top performer").assertExists()
    }
}
