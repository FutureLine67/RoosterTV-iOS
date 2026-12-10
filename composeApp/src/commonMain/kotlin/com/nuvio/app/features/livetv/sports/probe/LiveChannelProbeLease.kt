package com.nuvio.app.features.livetv.sports.probe

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.app.features.livetv.record.RecordingCommercialDetection

/** Guide ownership is a station/session identity, never a fabricated Sports event. */
internal sealed interface LiveChannelProbeOwner {
    val profileId: Int
    data class Sports(val eventId: String, override val profileId: Int) : LiveChannelProbeOwner
    data class Guide(val stationId: String, val session: Long, override val profileId: Int) : LiveChannelProbeOwner
}

/** Covers resolution and media probing, including cancellation cleanup. Active playback,
 * recording and buffer readers reserve admission before waiting for the old probe to close. */
internal open class ChannelProbeLease {
    private data class Claim(val owner: LiveChannelProbeOwner, val job: Job)
    private val serial = Mutex()
    private val lock = SynchronizedObject()
    private var active: Claim? = null
    private val readers = MutableStateFlow(0)
    val mediaReaders = readers.asStateFlow()
    val mediaBusy: Boolean get() = readers.value > 0

    suspend fun <T> check(owner: LiveChannelProbeOwner, permitted: () -> Boolean, work: suspend () -> T): T? = serial.withLock {
        RecordingCommercialDetection.beginMediaOpen()
        try {
        RecordingCommercialDetection.awaitClosure()
        currentCoroutineContext().ensureActive()
        if (mediaBusy || !permitted()) return@withLock null
        val claim = Claim(owner, checkNotNull(currentCoroutineContext()[Job]))
        synchronized(lock) { active = claim }
        try {
            currentCoroutineContext().ensureActive()
            if (mediaBusy || !permitted()) null else work()
        } finally {
            synchronized(lock) { if (active === claim) active = null }
        }
        } finally { RecordingCommercialDetection.endMediaOpen() }
    }

    fun cancel(owner: LiveChannelProbeOwner? = null) {
        synchronized(lock) { active?.takeIf { owner == null || it.owner == owner }?.job }?.cancel()
    }

    fun beginMediaOpen() {
        RecordingCommercialDetection.beginMediaOpen()
        val job = synchronized(lock) { readers.value += 1; active?.job }
        job?.cancel()
    }
    fun endMediaOpen() {
        synchronized(lock) { readers.value = (readers.value - 1).coerceAtLeast(0) }
        RecordingCommercialDetection.endMediaOpen()
    }

    /** Caller reserves media admission or revokes the owner first. No timeout may let a new
     * provider reader overlap an unresolved probe; normal probe cancellation closes transport. */
    suspend fun awaitClosure() {
        RecordingCommercialDetection.awaitClosure()
        val job = synchronized(lock) { active?.job }
        check(job == null || job !== currentCoroutineContext()[Job]) { "A probe cannot hand off to itself" }
        job?.cancelAndJoin()
        serial.withLock { currentCoroutineContext().ensureActive() }
    }

    suspend fun <T> withMediaReader(work: suspend () -> T): T {
        beginMediaOpen()
        return try { awaitClosure(); work() } finally { endMediaOpen() }
    }
}

internal object LiveChannelProbeLease : ChannelProbeLease()

/** Main-dispatcher passive measurements shared by Sports and explicit Guide checks. */
internal object LiveChannelProbeEvidence { val history = SportsProbeHistory() }
