package com.nuvio.app.features.livetv.sports

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SportsRosterCacheTest {
    private val index = """{"teams":[{"id":"42","n":"Example Team","l":"NBA"}]}"""
    private val roster = """{"players":[{"id":"1","n":"Alex Example"}]}"""
    private val team = TeamInfo("nba", "espn", "Example Team", "Example Team", "EX", null, null, null, null)
    private class Files(private val now: () -> Long) : SportsRosterFiles {
        val values = HashMap<String, SportsRosterFiles.Saved>()
        var writes = 0
        var failWrites = false
        override fun read(name: String, maxBytes: Int) = values[name]?.takeIf { it.text.length <= maxBytes }
        override fun write(name: String, text: String) { writes++; if (failWrites) error("storage full"); values[name] = SportsRosterFiles.Saved(now(), text) }
    }

    @Test fun freshDiskAndMemoryAvoidNetworkAndUnrelatedTeamLoads() = runTest {
        val files = Files { testScheduler.currentTime }
        files.values["index.json"] = SportsRosterFiles.Saved(0, index)
        files.values["42.json"] = SportsRosterFiles.Saved(0, roster)
        val requests = ArrayList<String>()
        val cache = SportsRosterCache(this, files, { name, _ -> requests += name; error("must use cache") }, { testScheduler.currentTime })
        repeat(2) { assertEquals("Alex Example", cache.roster(team)?.players?.single()?.name) }
        assertEquals(emptyList(), requests)
        assertEquals(0, files.writes)
        assertNull(cache.roster(team.copy(name = "Unknown", fullName = "Unknown")))
        assertEquals(emptyList(), requests)
    }

    @Test fun concurrentWaitersShareIndexAndTeamWork() = runTest {
        val files = Files { testScheduler.currentTime }
        val release = CompletableDeferred<Unit>()
        val requests = ArrayList<String>()
        val cache = SportsRosterCache(this, files, { name, _ -> requests += name; release.await(); if (name == "index.json") index else roster }, { testScheduler.currentTime })
        val first = async { cache.roster(team) }
        val second = async { cache.roster(team) }
        runCurrent()
        assertEquals(listOf("index.json"), requests)
        release.complete(Unit)
        assertEquals(first.await(), second.await())
        assertEquals(listOf("index.json", "42.json"), requests)
    }

    @Test fun cancellingOneWaiterKeepsSharedWorkAndLeavingTheLastCancelsIt() = runTest {
        val files = Files { testScheduler.currentTime }
        files.values["index.json"] = SportsRosterFiles.Saved(0, index)
        var cancelled = 0
        val cache = SportsRosterCache(this, files, { _, _ -> try { awaitCancellation() } finally { cancelled++ } }, { testScheduler.currentTime })
        val first = async { cache.roster(team) }
        val second = async { cache.roster(team) }
        runCurrent()
        first.cancelAndJoin(); runCurrent()
        assertEquals(0, cancelled)
        second.cancelAndJoin(); runCurrent()
        assertEquals(1, cancelled)
        assertFalse("42.json" in files.values)
    }

    @Test fun staleDataSurvivesOfflineAndMalformedRefreshWithoutBeingOverwritten() = runTest {
        val files = Files { testScheduler.currentTime }
        files.values["index.json"] = SportsRosterFiles.Saved(0, index)
        files.values["42.json"] = SportsRosterFiles.Saved(0, roster)
        advanceTimeBy(SportsRosterCache.WEEK + 1)
        val requests = ArrayList<String>()
        val cache = SportsRosterCache(this, files, { name, _ -> requests += name; if (name == "index.json") error("offline") else "<html>unavailable</html>" }, { testScheduler.currentTime })
        assertEquals("Alex Example", cache.roster(team)?.players?.single()?.name)
        assertEquals(listOf("index.json", "42.json"), requests)
        assertEquals(0, files.writes)
        assertEquals(roster, files.values["42.json"]?.text)
    }

    @Test fun revokedAdmissionReturnsNoDataAndAnInitiallyRejectedPageStartsNoWork() = runTest {
        val files = Files { testScheduler.currentTime }
        val release = CompletableDeferred<Unit>()
        var allowed = false
        var calls = 0
        val cache = SportsRosterCache(this, files, { name, _ -> calls++; if (name == "index.json") index else { release.await(); roster } }, { testScheduler.currentTime })
        assertNull(cache.roster(team) { allowed }); assertEquals(0, calls)
        allowed = true
        val request = async { cache.roster(team) { allowed } }
        runCurrent()
        allowed = false; release.complete(Unit)
        assertNull(request.await())
    }

    @Test fun failedDiskWritesStillReturnValidDataAndNeverStartABackgroundSweep() = runTest {
        val files = Files { testScheduler.currentTime }.apply { failWrites = true }
        val names = ArrayList<String>()
        val cache = SportsRosterCache(this, files, { name, _ -> names += name; if (name == "index.json") index else roster }, { testScheduler.currentTime })
        assertTrue(names.isEmpty())
        assertEquals("Alex Example", cache.roster(team)?.players?.single()?.name)
        assertEquals("Alex Example", cache.roster(team)?.players?.single()?.name)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf("index.json", "42.json"), names)
    }

    @Test fun simultaneousTeamRequestsNeverExceedTwoNetworkReaders() = runTest {
        val files = Files { testScheduler.currentTime }
        val teams = (1..6).map { team.copy(id = "$it", name = "Team $it", fullName = "Team $it") }
        val raw = teams.mapIndexed { i, t -> """{"id":"${100 + i}","n":"${t.name}"}""" }.joinToString(",")
        files.values["index.json"] = SportsRosterFiles.Saved(0, """{"teams":[$raw]}""")
        var readers = 0; var maximum = 0
        val cache = SportsRosterCache(this, files, { _, _ ->
            readers++; maximum = maxOf(maximum, readers)
            try { delay(1_000); roster } finally { readers-- }
        }, { testScheduler.currentTime })
        assertTrue(teams.map { async { cache.roster(it) } }.awaitAll().all { it != null })
        assertEquals(2, maximum)
        assertEquals(0, readers)
    }

    @Test fun aPageDeadlineEndsLoadingAndCancelsItsOwnedReader() = runTest {
        val files = Files { testScheduler.currentTime }
        files.values["index.json"] = SportsRosterFiles.Saved(0, index)
        var cancelled = false
        val cache = SportsRosterCache(this, files, { _, _ -> try { awaitCancellation() } finally { cancelled = true } }, { testScheduler.currentTime })
        assertNull(cache.roster(team))
        runCurrent()
        assertTrue(cancelled)
        assertEquals(12_000L, testScheduler.currentTime)
        assertFalse("42.json" in files.values)
    }
}
