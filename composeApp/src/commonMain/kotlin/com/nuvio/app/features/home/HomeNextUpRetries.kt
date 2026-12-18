package com.nuvio.app.features.home

import kotlinx.coroutines.delay

/** Keep the retry budget across tab changes without restarting the entire Home effect. */
internal class HomeNextUpRetries {
    private var attempts = 0

    suspend fun retryUnresolved(
        candidates: List<CompletedSeriesCandidate>,
        processedIds: Set<String>,
        resolve: suspend (List<CompletedSeriesCandidate>) -> Unit,
    ) {
        var pending = candidates
        while (attempts < MaxAttempts) {
            // The streaming resolver adds both successes and confirmed empty results.
            pending = pending.filterNot { it.content.id in processedIds }
            if (pending.isEmpty()) return
            delay(BaseDelayMs shl attempts)
            attempts++
            resolve(pending)
        }
    }

    private companion object {
        const val MaxAttempts = 3
        const val BaseDelayMs = 1_500L
    }
}
