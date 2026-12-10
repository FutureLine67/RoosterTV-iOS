package com.nuvio.app.features.livetv.sports.probe

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LiveChannelProbeLeaseTest {
    private val sports = LiveChannelProbeOwner.Sports("game", 1)
    private val guide = LiveChannelProbeOwner.Guide("station", 1, 1)

    @Test fun sportsAndGuideSerializeResolutionThroughCompletedCancellationCleanup() = runTest {
        val lease = ChannelProbeLease()
        val retire = CompletableDeferred<Unit>()
        var active = 0
        var guideStarted = false
        val first = launch { lease.check(sports, { true }) {
            active++
            try { awaitCancellation() } finally { withContext(NonCancellable) { retire.await(); active-- } }
        } }
        runCurrent()
        val next = async { lease.check(guide, { true }) { assertEquals(0, active); guideStarted = true; "guide" } }
        runCurrent(); assertFalse(guideStarted)
        first.cancel(); runCurrent(); assertFalse(guideStarted)
        retire.complete(Unit); first.join()
        assertEquals("guide", next.await()); assertTrue(guideStarted); assertEquals(0, active)
    }

    @Test fun recordingPlaybackOrBufferAdmissionWaitsForProbeClosureAndBlocksQueuedProbes() = runTest {
        val lease = ChannelProbeLease()
        val retire = CompletableDeferred<Unit>()
        var opened = false
        var extraProbe = false
        val first = launch { lease.check(guide, { true }) {
            try { awaitCancellation() } finally { withContext(NonCancellable) { retire.await() } }
        } }
        runCurrent()
        val media = async { lease.withMediaReader { opened = true; assertEquals(1, lease.mediaReaders.value) } }
        runCurrent(); assertFalse(opened); assertTrue(lease.mediaBusy)
        val queued = async { lease.check(sports, { true }) { extraProbe = true } }
        runCurrent(); assertFalse(extraProbe)
        retire.complete(Unit); first.join(); media.await(); queued.await()
        assertTrue(opened); assertFalse(extraProbe); assertFalse(lease.mediaBusy)
    }

    @Test fun staleQueuedOwnerIsRecheckedAfterThePreviousTransportRetires() = runTest {
        val lease = ChannelProbeLease()
        val finish = CompletableDeferred<Unit>()
        val first = launch { lease.check(sports, { true }) { finish.await() } }
        runCurrent()
        var allowed = true
        var opened = false
        val next = async { lease.check(guide, { allowed }) { opened = true } }
        runCurrent(); allowed = false; finish.complete(Unit); first.join()
        assertNull(next.await()); assertFalse(opened)
    }

    @Test fun cancellationWhileWaitingForMediaHandoffReleasesItsAdmissionExactlyOnce() = runTest {
        val lease = ChannelProbeLease()
        val retire = CompletableDeferred<Unit>()
        val first = launch { lease.check(sports, { true }) {
            try { awaitCancellation() } finally { withContext(NonCancellable) { retire.await() } }
        } }
        runCurrent()
        var opened = false
        val media = launch { lease.withMediaReader { opened = true } }
        runCurrent(); assertEquals(1, lease.mediaReaders.value)
        media.cancelAndJoin()
        assertFalse(opened); assertEquals(0, lease.mediaReaders.value)
        retire.complete(Unit); first.join()
        assertEquals("next", lease.check(guide, { true }) { "next" })
    }
}
