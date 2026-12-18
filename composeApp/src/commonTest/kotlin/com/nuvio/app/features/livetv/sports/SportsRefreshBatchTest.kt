package com.nuvio.app.features.livetv.sports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsRefreshBatchTest {
    private val leagues = (1..200).map { index ->
        League("league-$index", if (index % 2 == 0) Sport.HOCKEY else Sport.FOOTBALL, "League", "L")
    }

    @Test
    fun noStartupSweepWithoutRowsAndPriorityLeaguesAlwaysWin() {
        assertTrue(leagues.backgroundScoreBatch(emptySet(), emptySet(), startup = true).isEmpty())
        val selected = leagues.backgroundScoreBatch(setOf("league-99"), setOf("league:league-150"), startup = true)
        assertEquals(listOf(leagues[98], leagues[149]), selected)
    }

    @Test
    fun broadHomeRowsOnlyFetchOneBatchAndKeepMatchPriority() {
        val selected = leagues.backgroundScoreBatch(setOf("league-200"), setOf("sport:HOCKEY"), startup = true)
        assertEquals(listOf(leagues.last()) + leagues.filter { it.sport == Sport.HOCKEY }.take(8), selected)
        assertEquals(leagues.take(8), leagues.backgroundScoreBatch(emptySet(), setOf(""), startup = true))
    }

    @Test
    fun laterRoundsBackfillOtherDueLeaguesWithoutRepeatingTheSameLeague() {
        val selected = leagues.backgroundScoreBatch(setOf("league-2"), setOf("league:league-2"), startup = false)
        assertEquals(listOf(leagues[1], leagues[0]) + leagues.drop(2).take(7), selected)
        val pending = leagues - selected.toSet()
        assertEquals(leagues.drop(9).take(8), pending.backgroundScoreBatch(emptySet(), emptySet(), startup = false))
    }
}
