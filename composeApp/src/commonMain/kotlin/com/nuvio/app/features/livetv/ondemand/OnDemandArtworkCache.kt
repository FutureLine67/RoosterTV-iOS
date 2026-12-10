package com.nuvio.app.features.livetv.ondemand

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class OnDemandArtworkLookup(val match: VodMatch?, val complete: Boolean)
internal data class OnDemandArtworkSaved(val at: Long, val match: VodMatch?)

internal interface OnDemandArtworkFiles {
    suspend fun read(key: String): OnDemandArtworkSaved?
    suspend fun write(key: String, value: OnDemandArtworkSaved, current: () -> Boolean)
}

/** Lazy title-sized cache. The last visible waiter owns cancellation, including transport.
 * Keys are opaque profile/source/addon/catalog fingerprints; no raw URL is a filename. */
internal class OnDemandArtworkCache(
    private val scope: CoroutineScope,
    private val files: OnDemandArtworkFiles,
    private val now: () -> Long,
) {
    private class Flight(val work: Deferred<OnDemandArtworkSaved?>, var waiters: Int)
    private val lock = Mutex()
    private val flights = HashMap<String, Flight>()
    private val memory = LinkedHashMap<String, OnDemandArtworkSaved>()

    suspend fun get(key: String, current: () -> Boolean, load: suspend () -> OnDemandArtworkLookup): VodMatch? {
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        val flight = lock.withLock {
            memory[key]?.takeIf(::fresh)?.let { return it.match.takeIf { current() } }
            flights[key]?.also { it.waiters++ } ?: run {
                if (flights.size >= MAX_FLIGHTS) return null
                Flight(scope.async(start = CoroutineStart.LAZY) { read(key, current, load) }, 1)
                    .also { flights[key] = it }
            }
        }
        try {
            val value = flight.work.await()
            currentCoroutineContext().ensureActive()
            return value?.match.takeIf { current() }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    flight.waiters--
                    if (flight.waiters == 0 && flights[key] === flight) {
                        flights.remove(key)
                        if (!flight.work.isCompleted) flight.work.cancel()
                    }
                }
            }
        }
    }

    private fun fresh(saved: OnDemandArtworkSaved) = now() - saved.at in 0 until
        if (saved.match == null) MISS_MS else FOUND_MS

    private suspend fun read(key: String, current: () -> Boolean, load: suspend () -> OnDemandArtworkLookup): OnDemandArtworkSaved? {
        val saved = try { files.read(key) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        val result = if (saved != null && fresh(saved)) saved else {
            val answer = try { load() } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { OnDemandArtworkLookup(null, false) }
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            if (answer.match != null || answer.complete) {
                OnDemandArtworkSaved(now(), answer.match).also { value ->
                    try { files.write(key, value, current) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* A cache write never discards a useful answer. */ }
                }
            } else saved?.takeIf { it.match != null && now() - it.at in 0 until STALE_MS }
        }
        currentCoroutineContext().ensureActive()
        if (result != null && current()) lock.withLock {
            memory.remove(key)
            memory[key] = result
            while (memory.size > MAX_MEMORY) memory.remove(memory.keys.first())
        }
        return result.takeIf { current() }
    }

    companion object {
        const val MAX_FLIGHTS = 8
        const val MAX_MEMORY = 128
        const val FOUND_MS = 7L * 24 * 60 * 60_000
        const val MISS_MS = 24L * 60 * 60_000
        const val STALE_MS = 30L * 24 * 60 * 60_000
    }
}
