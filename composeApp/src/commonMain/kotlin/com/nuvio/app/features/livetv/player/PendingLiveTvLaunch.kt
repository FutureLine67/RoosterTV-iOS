package com.nuvio.app.features.livetv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Owns the channel or archive lookup that is waiting to open a player in the UI scope. */
internal class PendingLiveTvLaunch(private val scope: CoroutineScope) {
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun start(prepare: suspend () -> Long?, onPrepared: (Result<Long?>) -> Unit) {
        cancel()
        // Store ownership before preparation can complete synchronously for an ordinary channel.
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = try {
                    Result.success(prepare())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
                ensureActive()
                // Opening this player now is the handoff, so another cancellation at navigation
                // must not cancel the job that is delivering its own result.
                job = null
                onPrepared(result)
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
        job = next
        next.start()
    }
}
