package com.nuvio.app.features.livetv.sports

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Narrow file seam: two verified slots keep the last valid cache if a box interrupts a write. */
internal interface SportsRosterDisk {
    fun read(name: String): String?
    fun write(name: String, text: String)
    fun size(name: String): Long
    fun names(): List<String>
    fun modified(name: String): Long
    fun delete(name: String)
}

internal class SportsRosterDiskFiles(private val disk: SportsRosterDisk, private val now: () -> Long) : SportsRosterFiles {
    // One owner serves all teams: a different team's trim must not remove either slot while
    // this team is writing/verifying its replacement. Reads share the same disk boundary.
    private val lock = SynchronizedObject()
    private fun prefix(name: String): String {
        require(name == SportsRosterCache.INDEX || Regex("""\d{1,12}\.json""").matches(name))
        return "players_$name"
    }
    private fun limit(name: String) = if (name == SportsRosterCache.INDEX) SportsPlayers.INDEX_BYTES else SportsPlayers.ROSTER_BYTES
    private fun slots(name: String) = listOf("${prefix(name)}.a", "${prefix(name)}.b")

    private fun record(name: String, slot: String, maxBytes: Int): SportsRosterFiles.Saved? = runCatching {
        if (disk.size(slot) > maxBytes + 32) return null
        val stored = disk.read(slot) ?: return null
        if (stored.length > maxBytes + 32) return null
        val newline = stored.indexOf('\n').takeIf { it in 1..20 } ?: return null
        val at = stored.substring(0, newline).toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val raw = stored.substring(newline + 1)
        if (name == SportsRosterCache.INDEX) SportsPlayers.parseIndex(raw) else SportsPlayers.parseRoster(raw)
        SportsRosterFiles.Saved(at, raw)
    }.getOrNull()

    override fun read(name: String, maxBytes: Int): SportsRosterFiles.Saved? = synchronized(lock) {
        slots(name).mapNotNull { record(name, it, maxBytes) }.maxByOrNull { it.at }
    }

    override fun write(name: String, text: String) = synchronized(lock) {
        val records = slots(name).map { it to record(name, it, limit(name)) }
        val latest = records.filter { it.second != null }.maxByOrNull { it.second!!.at }
        val target = records.first { it.first != latest?.first }.first
        val at = maxOf(now(), (latest?.second?.at?.takeIf { it < Long.MAX_VALUE } ?: -1L) + 1)
        disk.write(target, "$at\n$text")
        check(record(name, target, limit(name)) == SportsRosterFiles.Saved(at, text)) { "Roster cache was not saved" }
        trim(prefix(name))
    }

    private fun trim(current: String) {
        val own = Regex("""players_\d{1,12}\.json\.[ab]""")
        val groups = disk.names().filter(own::matches).groupBy { it.dropLast(2) }
            .entries.sortedWith(compareByDescending<Map.Entry<String, List<String>>> { it.key == current }
                .thenByDescending { it.value.maxOf { name -> disk.modified(name) } })
        var bytes = 0L
        groups.forEachIndexed { index, group ->
            bytes += group.value.sumOf(disk::size)
            if (group.key != current && (index >= 24 || bytes > 8 * 1024 * 1024)) group.value.forEach(disk::delete)
        }
    }
}
