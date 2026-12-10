package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingStatus
import com.nuvio.app.features.livetv.record.documents.RecordingDocumentPlaybackHandle
import com.nuvio.app.features.livetv.record.documents.RecordingPlaybackCommand
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class RecordingPlaybackCommandTest {
    private val recording = LiveTvRecording("saved", "ch", "Channel", null, "Saved program", startedAtMs = 1,
        stopAtMs = 2000, status = RecordingStatus.DONE, dir = "owned-test-location")
    private fun request(url: String) = PlayerLaunch(1, "Saved", url, streamTitle = "Saved", providerName = "Channel",
        parentMetaId = "recording:saved", parentMetaType = "livetv")
    private class Handle(override val url: String = "http://127.0.0.1/owned-test") : RecordingDocumentPlaybackHandle {
        override val sessionId = "owned-test-session"
        override val title = "Saved"
        var closed = 0; var adopted = 0; var permit = true
        override fun isCurrent() = closed == 0
        override fun adoptPlayer(): Boolean { adopted++; return permit }
        override suspend fun startExternal() = false
        override fun stopExternal() = Unit
        override fun close() { closed++ }
    }

    @Test fun ownedReadIsAdoptedBeforeNavigationAndSurvivesCommandCompletion() = runTest {
        val handle = Handle(); var native = 0; var published = 0
        val command = RecordingPlaybackCommand(backgroundScope, { _, current -> assertTrue(current()); handle }, { native++; "file:test" })
        command.start(recording, { true }, ::request, {
            assertEquals(handle.url, it.sourceUrl); assertEquals(1, handle.adopted); assertEquals(0, handle.closed); published++
        }, { fail(it.message) })
        runCurrent()
        assertEquals(1, published); assertEquals(0, native); assertEquals(0, handle.closed)
        command.cancel(); assertEquals(0, handle.closed, "Player disposal owns an accepted read")
        handle.close()
    }

    @Test fun changedRouteOrProfileDuringPreparationClosesWithoutOpeningThePlayer() = runTest {
        val handle = Handle(); val release = CompletableDeferred<Unit>(); var current = true; var published = 0
        val command = RecordingPlaybackCommand(backgroundScope, { _, _ -> release.await(); handle }, { error("No native fallback") })
        command.start(recording, { current }, ::request, { published++ }, { fail(it.message) })
        runCurrent(); current = false; release.complete(Unit); runCurrent()
        assertEquals(0, published); assertEquals(1, handle.closed); assertEquals(0, handle.adopted)
    }

    @Test fun cancellationDuringPosterPreparationClosesThePreparedRead() = runTest {
        val handle = Handle(); val entered = CompletableDeferred<Unit>(); var published = 0
        val command = RecordingPlaybackCommand(backgroundScope, { _, _ -> handle }, { error("No native fallback") })
        command.start(recording, { true }, { entered.complete(Unit); awaitCancellation() }, { published++ }, { fail(it.message) })
        runCurrent(); assertTrue(entered.isCompleted)
        command.cancel(); runCurrent()
        assertEquals(1, handle.closed); assertEquals(0, handle.adopted); assertEquals(0, published)
    }

    @Test fun canceledLateResultCannotEraseOrPublishTheReplacementCommand() = runTest {
        val first = Handle("first"); val second = Handle("second")
        val release = CompletableDeferred<Unit>(); var count = 0; var published = 0
        val command = RecordingPlaybackCommand(backgroundScope, { _, _ ->
            if (++count == 1) withContext(NonCancellable) { release.await(); first } else second
        }, { error("No native fallback") })
        command.start(recording, { true }, ::request, { published++ }, { fail(it.message) })
        runCurrent()
        command.start(recording, { true }, { awaitCancellation() }, { published++ }, { fail(it.message) })
        runCurrent(); release.complete(Unit); runCurrent()
        assertEquals(1, first.closed); assertEquals(0, second.closed)
        command.cancel(); runCurrent()
        assertEquals(1, second.closed); assertEquals(0, published)
    }

    @Test fun nativeOrNetworkRecordingUsesItsExistingUrlWithoutADocumentHandle() = runTest {
        var originals = 0; var source = ""
        val command = RecordingPlaybackCommand(backgroundScope, { _, _ -> null }, { originals++; "existing:recording" })
        command.start(recording, { true }, ::request, { source = it.sourceUrl }, { fail(it.message) })
        runCurrent()
        assertEquals(1, originals); assertEquals("existing:recording", source)
    }

    @Test fun rejectedAdoptionAndNavigationFailureRetireTheirExactReads() = runTest {
        val refused = Handle().apply { permit = false }; var published = 0
        RecordingPlaybackCommand(backgroundScope, { _, _ -> refused }).start(recording, { true }, ::request,
            { published++ }, { fail(it.message) })
        runCurrent(); assertEquals(1, refused.closed); assertEquals(0, published)
        val accepted = Handle(); var failures = 0
        RecordingPlaybackCommand(backgroundScope, { _, _ -> accepted }).start(recording, { true }, ::request,
            { error("Synthetic navigation failure") }, { failures++ })
        runCurrent(); assertEquals(1, accepted.adopted); assertEquals(1, accepted.closed); assertEquals(1, failures)
    }

    @Test fun malformedDocumentPreparationNeverFallsBackToAnOrdinaryFile() = runTest {
        var originalCalls = 0; var failures = 0
        val command = RecordingPlaybackCommand(backgroundScope, { _, _ -> error("Invalid document handle") }, { originalCalls++; "file:test" })
        command.start(recording, { true }, ::request, { fail("No player should open") }, { failures++ })
        runCurrent(); assertEquals(0, originalCalls); assertEquals(1, failures)
    }
}
