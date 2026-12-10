package com.nuvio.app.features.livetv.sports

import kotlin.test.*

class SportsRosterDiskFilesTest {
    private class Disk : SportsRosterDisk {
        val values = LinkedHashMap<String, String>()
        var partial = false
        override fun read(name: String) = values[name]
        override fun write(name: String, text: String) { values[name] = if (partial) text.take(15) else text }
        override fun size(name: String) = values[name]?.encodeToByteArray()?.size?.toLong() ?: 0L
        override fun names() = values.keys.toList()
        override fun modified(name: String) = values[name]?.substringBefore('\n')?.toLongOrNull() ?: 0L
        override fun delete(name: String) { values.remove(name) }
    }
    private fun roster(name: String) = """{"players":[{"id":"1","n":"$name"}]}"""

    @Test fun interruptedRefreshKeepsTheLastCompleteRosterAndSuccessfulRetryReplacesIt() {
        val disk = Disk()
        var now = 100L
        val files = SportsRosterDiskFiles(disk) { now }
        files.write("42.json", roster("Old player"))
        now++; disk.partial = true
        assertFails { files.write("42.json", roster("New player")) }
        assertEquals(roster("Old player"), files.read("42.json", SportsPlayers.ROSTER_BYTES)?.text)
        disk.partial = false
        files.write("42.json", roster("New player"))
        assertEquals(roster("New player"), files.read("42.json", SportsPlayers.ROSTER_BYTES)?.text)
    }

    @Test fun corruptNewestSlotFallsBackAndCleanupNeverTouchesOtherSportsFiles() {
        val disk = Disk()
        var now = 100L
        val files = SportsRosterDiskFiles(disk) { now++ }
        disk.values["sb_nba.json"] = "Existing score data"
        disk.values["players_custom.json.a"] = "Foreign file"
        repeat(30) { files.write("${100 + it}.json", roster("Player $it")) }
        assertEquals("Existing score data", disk.values["sb_nba.json"])
        assertEquals("Foreign file", disk.values["players_custom.json.a"])
        assertTrue(disk.values.keys.count { Regex("""players_\d+\.json\.[ab]""").matches(it) } <= 24)
        files.write("42.json", roster("Old"))
        files.write("42.json", roster("Newest"))
        val newest = disk.names().filter { it.startsWith("players_42.json.") }.maxBy { disk.modified(it) }
        disk.values[newest] = "999999\n<html>not data</html>"
        assertEquals(roster("Old"), files.read("42.json", SportsPlayers.ROSTER_BYTES)?.text)
    }
}
