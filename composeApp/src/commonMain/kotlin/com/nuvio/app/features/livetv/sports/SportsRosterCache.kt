package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal interface SportsRosterFiles {
    data class Saved(val at: Long, val text: String)
    fun read(name: String, maxBytes: Int): Saved?
    fun write(name: String, text: String)
}

/** Small lazy cache: shared work ends when its last screen leaves. No polling or startup load. */
internal class SportsRosterCache(
    private val scope: CoroutineScope,
    private val files: SportsRosterFiles,
    private val fetch: suspend (name: String, maxBytes: Int) -> String,
    private val now: () -> Long = LiveTvClock::nowMs,
) {
    private data class Value(val at: Long, val index: List<SportsPlayers.Entry>? = null, val roster: SportsRoster? = null)
    private class Flight(val work: Deferred<Value?>, var waiters: Int)
    private val lock = Mutex()
    private val network = Semaphore(2)
    private val memory = LinkedHashMap<String, Value>()
    private val flights = HashMap<String, Flight>()

    suspend fun roster(team: TeamInfo, allowed: () -> Boolean = { true }): SportsRoster? = withTimeoutOrNull(12_000) {
        currentCoroutineContext().ensureActive()
        if (!allowed()) return@withTimeoutOrNull null
        val index = load(INDEX)?.index ?: return@withTimeoutOrNull null
        if (!allowed()) return@withTimeoutOrNull null
        val entry = SportsPlayers.find(team, index) ?: return@withTimeoutOrNull null
        val result = load("${entry.id}.json")?.roster
        currentCoroutineContext().ensureActive()
        result?.takeIf { allowed() }
    }

    private fun fresh(value: Value) = now() - value.at in 0 until WEEK
    private fun parse(name: String, raw: String, at: Long): Value = if (name == INDEX)
        Value(at, index = SportsPlayers.parseIndex(raw)) else Value(at, roster = SportsPlayers.parseRoster(raw))

    private suspend fun load(name: String): Value? {
        val flight = lock.withLock {
            memory[name]?.takeIf(::fresh)?.let { return it }
            flights[name]?.also { it.waiters++ } ?: run {
                if (flights.size >= 8) return null
                Flight(scope.async(start = CoroutineStart.LAZY) { read(name) }, 1).also { flights[name] = it }
            }
        }
        try {
            return flight.work.await()
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    flight.waiters--
                    if (flight.waiters == 0 && flights[name] === flight) {
                        flights.remove(name)
                        if (!flight.work.isCompleted) flight.work.cancel()
                    }
                }
            }
        }
    }

    private suspend fun read(name: String): Value? {
        val max = if (name == INDEX) SportsPlayers.INDEX_BYTES else SportsPlayers.ROSTER_BYTES
        val saved = runCatching { files.read(name, max)?.let { parse(name, it.text, it.at) } }.getOrNull()
        val value = if (saved != null && fresh(saved)) saved else {
            try {
                val raw = network.withPermit { fetch(name, max) }
                currentCoroutineContext().ensureActive()
                val parsed = parse(name, raw, now())
                // Publish only valid complete data; failed writes do not discard a useful answer.
                runCatching { files.write(name, raw) }
                parsed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { saved }
        }
        currentCoroutineContext().ensureActive()
        if (value != null) lock.withLock {
            memory.remove(name)
            memory[name] = value
            while (memory.size > 5) memory.remove(memory.keys.first())
        }
        return value
    }

    companion object {
        const val INDEX = "index.json"
        const val WEEK = 7L * 24 * 60 * 60 * 1000
    }
}

internal object SportsPlayerRepository {
    private val files = SportsRosterDiskFiles(object : SportsRosterDisk {
        override fun read(name: String) = LiveTvFiles.readSmall(LiveTvDirs.SPORTS, name)
        override fun write(name: String, text: String) = LiveTvFiles.writeSmall(LiveTvDirs.SPORTS, name, text)
        override fun size(name: String) = LiveTvFiles.size(LiveTvDirs.SPORTS, name)
        override fun names() = LiveTvFiles.list(LiveTvDirs.SPORTS)
        override fun modified(name: String) = LiveTvFiles.lastModified(LiveTvDirs.SPORTS, name)
        override fun delete(name: String) = LiveTvFiles.delete(LiveTvDirs.SPORTS, name)
    }, LiveTvClock::nowMs)
    private val cache by lazy { SportsRosterCache(CoroutineScope(SupervisorJob() + Dispatchers.IO), files, SportsRosterTransport.shared::get) }

    suspend fun roster(team: TeamInfo, profileId: Int): SportsRoster? = cache.roster(team) {
        profileId == LiveTvPreferences.activeProfile.value && profileId == ProfileRepository.activeProfileId &&
            SportsRepository.settings.value.showInSidebar
    }
}
