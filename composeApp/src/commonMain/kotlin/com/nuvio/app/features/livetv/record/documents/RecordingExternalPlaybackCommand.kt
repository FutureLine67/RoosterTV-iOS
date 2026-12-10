package com.nuvio.app.features.livetv.record.documents

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** UI-scope handoff: acknowledge storage access before opening another application. */
internal class RecordingExternalPlaybackCommand(
    private val handle: (String) -> RecordingDocumentPlaybackHandle? = { RecordingDocumentPlayback.handle(it) },
) {
    private var generation = 0L
    private var active: RecordingDocumentPlaybackHandle? = null
    private var waitingForResult = false
    private val launching = Mutex()

    suspend fun launch(url: String, open: () -> Boolean): Boolean {
        // A duplicate tap must never acquire or retire another attempt's same handle.
        if (!launching.tryLock()) return false
        try {
            currentCoroutineContext().ensureActive()
            // Results have no launch token, including ordinary online playback.
            // Wait for the previous result before admitting another external launch.
            if (waitingForResult) return false
            val ticket = ++generation
            val next = handle(url)
            var launched = false
            try {
                if (next != null) {
                    if (!next.startExternal()) return false
                    currentCoroutineContext().ensureActive()
                    if (!next.isCurrent()) return false
                }
                currentCoroutineContext().ensureActive()
                if (ticket != generation) return false
                // Register before the platform call, so even an immediate result has an owner.
                active = next
                waitingForResult = true
                try { launched = open() }
                finally { if (!launched && ticket == generation) { active = null; waitingForResult = false } }
                return launched
            } finally { if (!launched) next?.stopExternal() }
        } finally { launching.unlock() }
    }

    fun finish() {
        generation++
        val previous = active
        active = null
        waitingForResult = false
        previous?.stopExternal()
    }
}
