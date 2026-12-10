package com.nuvio.app.features.livetv.sports

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Exercise the real two-slot owner while another team's refresh/trim is queued. */
class SportsRosterDiskConcurrencyTest {
    private class Disk(private val clock: AtomicLong) : SportsRosterDisk {
        val values = ConcurrentHashMap<String, String>()
        private val times = ConcurrentHashMap<String, Long>()
        val interrupt = AtomicBoolean(false)
        val partialWrite = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        val otherDiskOperation = CountDownLatch(1)
        override fun read(name: String): String? {
            if (name.startsWith("players_999.json")) otherDiskOperation.countDown()
            return values[name]
        }
        override fun write(name: String, text: String) {
            if (name.startsWith("players_100.json") && interrupt.compareAndSet(true, false)) {
                values[name] = text.take(16)
                partialWrite.countDown()
                check(finishWrite.await(3, TimeUnit.SECONDS)) { "Test did not release interrupted write" }
                // Like an open filesystem write, the replacement can remain at its old mtime
                // until it closes. A concurrent trim must not inspect/retire its slot pair.
                times[name] = clock.incrementAndGet()
                return
            }
            values[name] = text
            times[name] = clock.incrementAndGet()
        }
        override fun size(name: String) = values[name]?.encodeToByteArray()?.size?.toLong() ?: 0L
        override fun names() = values.keys.toList()
        override fun modified(name: String) = times[name] ?: 0L
        override fun delete(name: String) { values.remove(name); times.remove(name) }
    }

    @Test fun aConcurrentNearBudgetTrimCannotDeleteTheOtherTeamsLastValidInterruptedSlot() {
        val clock = AtomicLong(1000)
        val disk = Disk(clock)
        val files = SportsRosterDiskFiles(disk, clock::incrementAndGet)
        fun roster(name: String) = """{"players":[{"id":"1","n":"$name"}]}""" + " ".repeat(170_000)
        val old = roster("Old player")
        repeat(24) { index -> repeat(2) { files.write("${100 + index}.json", old) } }
        val beforeBytes = disk.values.keys.sumOf(disk::size)
        assertTrue(beforeBytes in 7_500_000L until 8L * 1024 * 1024)
        disk.values["sb_nba.json"] = "Unrelated score data"
        disk.interrupt.set(true)
        val executor = Executors.newFixedThreadPool(2)
        val otherAttempted = CountDownLatch(1)
        try {
            val failed = executor.submit<Throwable?> { runCatching { files.write("100.json", roster("Interrupted player")) }.exceptionOrNull() }
            assertTrue(disk.partialWrite.await(3, TimeUnit.SECONDS))
            val next = executor.submit {
                otherAttempted.countDown()
                files.write("999.json", roster("Other team"))
            }
            assertTrue(otherAttempted.await(3, TimeUnit.SECONDS))
            // This includes slot reads, not just writes: the entire trim/verification boundary
            // waits for the current replacement to finish.
            assertFalse(disk.otherDiskOperation.await(250, TimeUnit.MILLISECONDS))
            disk.finishWrite.countDown()
            assertTrue(failed.get(3, TimeUnit.SECONDS) is IllegalStateException)
            next.get(3, TimeUnit.SECONDS)
            assertEquals(old, files.read("100.json", SportsPlayers.ROSTER_BYTES)?.text)
            assertTrue(files.read("999.json", SportsPlayers.ROSTER_BYTES)?.text?.contains("Other team") == true)
            assertEquals("Unrelated score data", disk.values["sb_nba.json"])
            val groups = disk.names().filter { Regex("""players_\d+\.json\.[ab]""").matches(it) }.groupBy { it.dropLast(2) }
            assertTrue(groups.size <= 24)
            assertTrue(groups.values.flatten().sumOf(disk::size) <= 8L * 1024 * 1024)
        } finally {
            disk.finishWrite.countDown()
            executor.shutdownNow()
        }
    }
}
