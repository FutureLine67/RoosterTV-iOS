package com.nuvio.app.features.livetv.ondemand

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Emits each playable copy in completion order. Waiting on a portal never occupies a worker. */
internal class RollingOnDemandQueue(parallelism: Int) {
    private val workers = Semaphore(parallelism)
    private val portals = mutableMapOf<String, Mutex>()
    private val portalsLock = SynchronizedObject()

    fun <T, R : Any> resolve(
        candidates: List<T>,
        portalKey: (T) -> String?,
        lookup: suspend (T) -> R?,
    ): Flow<IndexedValue<R>> = channelFlow {
        candidates.forEachIndexed { index, candidate ->
            launch {
                val portal = portalKey(candidate)?.let { key ->
                    synchronized(portalsLock) { portals.getOrPut(key) { Mutex() } }
                }
                val result = if (portal == null) {
                    workers.withPermit { lookup(candidate) }
                } else {
                    portal.withLock { workers.withPermit { lookup(candidate) } }
                }
                if (result != null) send(IndexedValue(index, result))
            }
        }
    }
}
