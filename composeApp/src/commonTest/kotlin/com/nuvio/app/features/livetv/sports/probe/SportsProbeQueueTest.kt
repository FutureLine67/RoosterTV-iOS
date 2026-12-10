package com.nuvio.app.features.livetv.sports.probe

import com.nuvio.app.features.livetv.model.LiveChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SportsProbeQueueTest {
    private fun channel(key: String) = LiveChannel(
        key, "source", "Source", key, null, null, null, "group", "Sports", 1, "http://localhost/$key.ts",
    )

    @Test
    fun visibleFeedsLeadAndRecentResultsSurviveGameChanges() = runTest {
        var now = 1_000L
        val checked = mutableListOf<String>()
        val queue = SportsProbeQueue(backgroundScope, SportsProbeHistory(), { now }, { _, _ -> true }, { false }, { null }) { _, channel ->
            checked.add(channel.key)
            SportsProbeResult(SportsProbeStatus.WORKING, 1920, 1080, frameRate = 59.94f)
        }
        val channels = listOf(channel("one"), channel("two"))
        queue.open(SportsProbePage("game-a", 1), channels)
        queue.prioritize("game-a", listOf("two"))
        runCurrent()
        assertEquals(listOf("two", "one"), checked)

        queue.close("game-a")
        queue.open(SportsProbePage("game-b", 1), channels)
        runCurrent()
        assertEquals(listOf("two", "one"), checked)
        assertEquals(59.94f, queue.results.value.getValue("one").frameRate)

        queue.open(SportsProbePage("game-b", 2), channels)
        runCurrent()
        assertEquals(listOf("two", "one", "one", "two"), checked)
        queue.open(SportsProbePage("game-b", 2), listOf(channels.first().copy(url = "http://localhost/new.ts")))
        runCurrent()
        assertEquals(5, checked.size)

        queue.close("game-b")
        now += SportsProbeHistory.RETENTION_MS
        queue.open(SportsProbePage("game-c", 1), channels)
        runCurrent()
        assertEquals(7, checked.size)
    }

    @Test
    fun foregroundPlaybackWaitsForCleanupAndDoesNotRetryWhileReserved() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val finishClose = CompletableDeferred<Unit>()
        val checked = mutableListOf<String>()
        val queue = SportsProbeQueue(backgroundScope, SportsProbeHistory(), { 1L }, { _, _ -> true }, { false }, { null }) { _, channel ->
            checked.add(channel.key)
            if (checked.size == 1) {
                firstStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { finishClose.await() }
                }
            }
            SportsProbeResult(SportsProbeStatus.WORKING, 1280, 720)
        }
        queue.open(SportsProbePage("game", 1), listOf(channel("first"), channel("second")))
        firstStarted.await()
        val handoff = launch { queue.stopAndJoin("game") }
        runCurrent()
        assertFalse(handoff.isCompleted)
        assertEquals(listOf("first"), checked)
        finishClose.complete(Unit)
        handoff.join()
        runCurrent()
        assertEquals(listOf("first"), checked)
        assertEquals(SportsProbeStatus.DEFERRED, queue.results.value.getValue("second").status)

        queue.resume("game")
        runCurrent()
        assertEquals(listOf("first", "first", "second"), checked)
    }

    @Test
    fun previewOnlyPermitsTheOtherFeedAndRevokedChannelsStayOut() = runTest {
        var previewReady = false
        var granted = true
        val checked = mutableListOf<String>()
        val queue = SportsProbeQueue(backgroundScope, SportsProbeHistory(), { 1L }, { _, _ -> granted },
            { !previewReady }, { "preview" }) { _, channel ->
            checked.add(channel.key)
            SportsProbeResult(SportsProbeStatus.WORKING, 1920, 1080, frameRate = 50f)
        }
        queue.open(SportsProbePage("game", 1), listOf(channel("preview"), channel("other")))
        runCurrent()
        assertTrue(checked.isEmpty())

        previewReady = true
        queue.refresh()
        runCurrent()
        assertEquals(listOf("other"), checked)
        assertEquals(SportsProbeStatus.DEFERRED, queue.results.value.getValue("preview").status)
        granted = false
        queue.refresh()
        runCurrent()
        assertTrue(queue.results.value.isEmpty())
    }

    @Test
    fun manualRecheckWithAutomaticOffChecksOnlyEligibleUnresolvedSources() = runTest {
        val page = SportsProbePage("game", 1, automatic = false)
        val sources = listOf("working", "protected", "failed", "unverified", "unchecked", "hidden").map(::channel)
        val history = SportsProbeHistory()
        fun remember(key: String, result: SportsProbeResult) = history.remember(SportsProbeHistory.key(1, channel(key)), result, 1L)
        val working = remember("working", SportsProbeResult(
            SportsProbeStatus.WORKING, 1920, 1080, playbackVerified = true, frameRate = 59.94f,
        ))
        val protected = remember("protected", SportsProbeResult(SportsProbeStatus.PROTECTED))
        remember("failed", SportsProbeResult(SportsProbeStatus.UNAVAILABLE))
        remember("unverified", SportsProbeResult(SportsProbeStatus.UNVERIFIED))
        val unrelated = remember("other-game", SportsProbeResult(SportsProbeStatus.UNAVAILABLE))
        var blocked = true
        val checked = mutableListOf<String>()
        val queue = SportsProbeQueue(backgroundScope, history, { 10L }, { _, ch -> ch.key != "hidden" }, { blocked }, { null }) { _, ch ->
            checked.add(ch.key)
            SportsProbeResult(SportsProbeStatus.WORKING, 1280, 720, frameRate = 50f)
        }
        queue.open(page, sources)
        runCurrent()
        assertTrue(checked.isEmpty())
        assertTrue(queue.canRecheck.value)
        assertFalse(queue.recheck(page.copy(eventId = "other-game")))
        assertTrue(queue.recheck(page))
        assertFalse(queue.recheck(page))
        assertFalse(queue.canRecheck.value)
        runCurrent()
        assertTrue(checked.isEmpty())
        assertEquals(SportsProbeStatus.DEFERRED, queue.results.value.getValue("unchecked").status)

        blocked = false
        queue.refresh()
        runCurrent()
        assertEquals(listOf("failed", "unverified", "unchecked"), checked)
        assertEquals(working, queue.results.value["working"])
        assertEquals(protected, queue.results.value["protected"])
        assertEquals(SportsProbeStatus.WORKING, queue.results.value.getValue("failed").status)
        assertEquals(50f, queue.results.value.getValue("failed").frameRate)
        assertEquals(unrelated, history.find(SportsProbeHistory.key(1, channel("other-game")), 10L))
        assertFalse(queue.canRecheck.value)

        queue.open(page, sources + channel("new"))
        runCurrent()
        assertEquals(3, checked.size)
        assertTrue(queue.canRecheck.value)
        queue.transportChanged()
        runCurrent()
        assertEquals(3, checked.size)
    }

    @Test
    fun manualRecheckDoesNotRestartAnActiveAutomaticCheck() = runTest {
        val page = SportsProbePage("game", 1)
        val channels = listOf("in-flight", "failed", "queued").map(::channel)
        val history = SportsProbeHistory()
        history.remember(SportsProbeHistory.key(1, channels[1]), SportsProbeResult(SportsProbeStatus.UNAVAILABLE), 1L)
        val release = CompletableDeferred<Unit>()
        val checked = mutableListOf<String>()
        val queue = SportsProbeQueue(backgroundScope, history, { 10L }, { _, _ -> true }, { false }, { null }) { _, ch ->
            checked.add(ch.key)
            if (ch.key == "in-flight") release.await()
            SportsProbeResult(SportsProbeStatus.WORKING)
        }
        queue.open(page, channels)
        runCurrent()
        assertEquals(listOf("in-flight"), checked)
        assertTrue(queue.recheck(page))
        assertFalse(queue.recheck(page))
        runCurrent()
        assertEquals(listOf("in-flight"), checked)

        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("in-flight", "failed", "queued"), checked)
        assertFalse(queue.recheck(page))
    }

    @Test
    fun partialPlaybackPreservesRateOnlyForTheSameResolution() {
        val history = SportsProbeHistory()
        val key = SportsProbeHistory.key(1, channel("one"))
        val verified = SportsProbeResult(SportsProbeStatus.WORKING, 1920, 1080, frameRate = 59.94f)
        history.remember(key, verified, 1L)
        assertEquals(59.94f, history.remember(key, verified.copy(frameRate = 0f, playbackVerified = true), 2L).frameRate)
        assertEquals(0f, history.remember(key, verified.copy(width = 1280, height = 720, frameRate = 0f,
            playbackVerified = true), 3L).frameRate)
    }
}
