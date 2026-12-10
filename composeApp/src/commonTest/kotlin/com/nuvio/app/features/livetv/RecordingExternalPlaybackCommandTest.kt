package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.documents.RecordingDocumentPlaybackHandle
import com.nuvio.app.features.livetv.record.documents.RecordingExternalPlaybackCommand
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class RecordingExternalPlaybackCommandTest {
    private class Handle : RecordingDocumentPlaybackHandle {
        override val url = "owned"
        override val title = "Saved"
        override val sessionId = "session"
        var acknowledged = false
        var stopped = 0
        var start: suspend () -> Boolean = { acknowledged = true; true }
        override fun isCurrent() = stopped == 0
        override fun adoptPlayer() = true
        override suspend fun startExternal() = start()
        override fun stopExternal() { stopped++ }
        override fun close() = stopExternal()
    }

    @Test fun acknowledgmentPrecedesLaunchAndTheExactHandleSurvivesUntilReturn() = runTest {
        val first = Handle(); var lookup = first; var opened = 0
        val command = RecordingExternalPlaybackCommand { lookup }
        assertTrue(command.launch("owned") { assertTrue(first.acknowledged); opened++; true })
        lookup = Handle()
        command.finish(); command.finish()
        assertEquals(1, opened); assertEquals(1, first.stopped); assertEquals(0, lookup.stopped)
    }

    @Test fun acknowledgmentRefusalAndPlatformFailureRetireOnlyTheirAttempt() = runTest {
        val refused = Handle().apply { start = { false } }
        assertFalse(RecordingExternalPlaybackCommand { refused }.launch("owned") { fail("No launch before acknowledgment") })
        assertEquals(1, refused.stopped)
        val failed = Handle()
        assertFalse(RecordingExternalPlaybackCommand { failed }.launch("owned") { false })
        assertEquals(1, failed.stopped)
    }

    @Test fun cancellationAndReturnDuringAcknowledgmentCannotLaunchLater() = runTest {
        val pending = Handle(); val entered = CompletableDeferred<Unit>()
        pending.start = { entered.complete(Unit); awaitCancellation() }
        val command = RecordingExternalPlaybackCommand { pending }
        val job = launch { command.launch("owned") { fail("Canceled launch") } }
        runCurrent(); assertTrue(entered.isCompleted); job.cancelAndJoin()
        assertEquals(1, pending.stopped)

        val late = Handle(); val gate = CompletableDeferred<Unit>()
        late.start = { gate.await(); true }
        val second = RecordingExternalPlaybackCommand { late }
        val waiting = async { second.launch("owned") { fail("Returned launch") } }
        runCurrent(); second.finish(); gate.complete(Unit); runCurrent()
        assertFalse(waiting.await()); assertEquals(1, late.stopped)
    }

    @Test fun ordinaryUrlsKeepThePlatformPathAndImmediateReturnClosesPromotedRead() = runTest {
        var opened = 0
        assertTrue(RecordingExternalPlaybackCommand { null }.launch("https://example.invalid/movie") { opened++; true })
        assertEquals(1, opened)
        val handle = Handle(); val command = RecordingExternalPlaybackCommand { handle }
        assertTrue(command.launch("owned") { command.finish(); true })
        assertEquals(1, handle.stopped)
        command.finish(); assertEquals(1, handle.stopped)
    }

    @Test fun duplicateTapsCannotRetireTheSamePendingOrActiveHandle() = runTest {
        val handle = Handle(); val gate = CompletableDeferred<Unit>(); var starts = 0
        handle.start = { starts++; gate.await(); true }
        val command = RecordingExternalPlaybackCommand { handle }
        val first = async { command.launch("owned") { true } }
        runCurrent()
        assertFalse(command.launch("owned") { fail("Duplicate pending launch") })
        assertEquals(0, handle.stopped); assertEquals(1, starts)
        gate.complete(Unit); assertTrue(first.await())
        assertFalse(command.launch("owned") { fail("Duplicate active launch") })
        assertEquals(0, handle.stopped); assertEquals(1, starts)
        command.finish(); assertEquals(1, handle.stopped)
    }

    @Test fun canceledOrdinaryCallerNeverOpensAnotherApplication() = runTest {
        var lookedUp = 0; var opened = 0
        val command = RecordingExternalPlaybackCommand { lookedUp++; null }
        val canceled = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            command.launch("https://example.invalid/movie") { opened++; true }
        }
        canceled.join()
        assertEquals(0, lookedUp); assertEquals(0, opened)
    }

    @Test fun olderUnqualifiedPlatformResultCannotRetireAReplacementRecording() = runTest {
        val first = Handle(); val replacement = Handle(); var lookup = first
        val command = RecordingExternalPlaybackCommand { lookup }
        assertTrue(command.launch("first") { true })
        lookup = replacement
        assertFalse(command.launch("second") { fail("Wait for the existing player's result") })
        assertEquals(0, first.stopped); assertEquals(0, replacement.stopped)
        command.finish(); assertEquals(1, first.stopped); assertEquals(0, replacement.stopped)
        assertTrue(command.launch("second") { true })
        command.finish(); assertEquals(1, replacement.stopped)

        // An older ordinary movie's result carries no recording token either.
        var next: Handle? = null
        val fromOnline = RecordingExternalPlaybackCommand { next }
        assertTrue(fromOnline.launch("online") { true })
        val saved = Handle()
        next = saved
        assertFalse(fromOnline.launch("saved") { fail("Wait for the online player's result") })
        assertFalse(saved.acknowledged); assertEquals(0, saved.stopped)
        fromOnline.finish()
        assertTrue(fromOnline.launch("saved") { true })
        fromOnline.finish(); assertEquals(1, saved.stopped)
    }
}
