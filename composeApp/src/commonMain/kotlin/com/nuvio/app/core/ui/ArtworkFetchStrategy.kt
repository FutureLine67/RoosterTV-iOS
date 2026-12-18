package com.nuvio.app.core.ui

import coil3.annotation.ExperimentalCoilApi
import coil3.fetch.FetchResult
import coil3.network.ConcurrentRequestStrategy
import coil3.network.DeDupeConcurrentRequestStrategy
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Limits Coil cache misses before they fetch data. Memory hits bypass this queue. */
@OptIn(ExperimentalCoilApi::class)
internal class ArtworkFetchStrategy : ConcurrentRequestStrategy {
    private val requests = DeDupeConcurrentRequestStrategy()
    private val slots = Semaphore(4)
    private val compactSlot = Semaphore(1)

    override suspend fun apply(key: String, block: suspend () -> FetchResult): FetchResult =
        requests.apply(key) {
            slots.withPermit {
                if (com.nuvio.app.core.concurrent.PlaybackMemory.compact) compactSlot.withPermit { block() }
                else block()
            }
        }
}
