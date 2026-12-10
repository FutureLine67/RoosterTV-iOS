package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.sports.probe.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GuideStationChecksTest {
    private fun feed(index: Int) = LiveChannel("feed$index", "provider", "Provider", "Station HD", null, null, null,
        "group", "Group", index, "https://example.invalid/$index.ts")
    private class Host(var feeds: List<LiveChannel>) : GuideStationProbeHost {
        var profile = 1
        var busy = false
        var now = 1_000L
        var epoch = "route1"
        var calls = 0
        var check: suspend (LiveChannel, () -> Boolean) -> SportsProbeResult = { _, _ -> SportsProbeResult(SportsProbeStatus.WORKING, 1280, 720) }
        override fun channels() = feeds
        override fun currentProfile(profile: Int) = profile == this.profile
        override fun blocked() = busy
        override fun nowMs() = now
        override fun transportEpoch() = epoch
        override suspend fun probe(channel: LiveChannel, current: () -> Boolean): SportsProbeResult { calls++; return check(channel, current) }
    }
    private fun TestScope.controller(host: Host, lease: ChannelProbeLease = ChannelProbeLease()) =
        GuideStationChecks(this, 1, "station", host, lease, SportsProbeHistory()).also { it.setVisible(true) }

    @Test fun openingRefreshingAndScrollingArePassiveUntilAnExplicitCheck() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val checks = controller(host)
        repeat(5) { checks.refresh() }; runCurrent()
        assertEquals(0, host.calls); assertTrue(checks.state.value.canCheck)
        assertTrue(checks.checkAlternatives()); runCurrent()
        assertEquals(2, host.calls)
        assertTrue(checks.state.value.rows.all { it.result?.status == SportsProbeStatus.WORKING })
        assertFalse(checks.state.value.canCheck)
        checks.close()
    }

    @Test fun aSingleFeedBusyMediaOrWrongProfileNeverOpensAProvider() = runTest {
        val host = Host(listOf(feed(1)))
        val checks = controller(host)
        assertFalse(checks.checkAlternatives())
        host.feeds += feed(2); host.busy = true
        assertFalse(checks.checkAlternatives())
        host.busy = false; host.profile = 2
        assertFalse(checks.checkAlternatives()); runCurrent(); assertEquals(0, host.calls)
        checks.close()
    }

    @Test fun backgroundAndRetainedTabInactivityCancelWithoutAutomaticallyRestarting() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        var retired = false
        host.check = { _, _ -> try { awaitCancellation() } finally { retired = true } }
        val checks = controller(host)
        checks.checkAlternatives(); runCurrent(); assertEquals(1, host.calls)
        checks.setVisible(false); runCurrent(); assertTrue(retired)
        checks.setVisible(true); checks.refresh(); runCurrent()
        assertEquals(1, host.calls); assertTrue(checks.state.value.canCheck)
        checks.close()
    }

    @Test fun profileSourceAndHiddenMembershipChangesDiscardLateMeasurements() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val finish = CompletableDeferred<Unit>()
        host.check = { _, current -> withContext(NonCancellable) { finish.await(); assertFalse(current()); SportsProbeResult(SportsProbeStatus.WORKING) } }
        val checks = controller(host)
        checks.checkAlternatives(); runCurrent()
        host.profile = 2; host.feeds = emptyList(); checks.refresh(); finish.complete(Unit); runCurrent()
        assertTrue(checks.state.value.rows.isEmpty()); assertEquals(1, host.calls)
        checks.close()
    }

    @Test fun resultSelectionRechecksProfileAndSourceAfterWaitingForActualRetirement() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val lease = ChannelProbeLease()
        val checks = controller(host, lease)
        checks.checkAlternatives(); runCurrent()
        val retire = CompletableDeferred<Unit>()
        val sports = launch { lease.check(LiveChannelProbeOwner.Sports("game", 1), { true }) {
            try { awaitCancellation() } finally { withContext(NonCancellable) { retire.await() } }
        } }
        runCurrent()
        val selected = async { checks.select(feed(1).key) }
        runCurrent()
        host.feeds = listOf(feed(1).copy(url = "https://new.example.invalid/changed.ts"), feed(2))
        host.profile = 2; checks.refresh(); retire.complete(Unit); sports.join()
        assertNull(selected.await()); assertEquals(0, lease.mediaReaders.value)
        checks.close()
    }

    @Test fun expiredOrChangedTransportMeasurementsCannotSelectAFeed() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val checks = controller(host)
        checks.checkAlternatives(); runCurrent()
        host.now += SportsProbeHistory.RETENTION_MS + 1
        assertNull(checks.select(feed(1).key)); assertTrue(checks.state.value.canCheck)
        host.feeds = listOf(feed(1).copy(headers = mapOf("Authorization" to "new")), feed(2))
        checks.refresh(); assertNull(checks.select(feed(1).key))
        checks.close()
    }

    @Test fun manualBatchIsBoundedAndOnlyWorkingResultsOfferCheckedSelection() = runTest {
        val host = Host((1..20).map(::feed))
        host.check = { channel, _ -> SportsProbeResult(if (channel.number == 1) SportsProbeStatus.PROTECTED else SportsProbeStatus.UNVERIFIED) }
        val checks = controller(host)
        checks.checkAlternatives(); runCurrent()
        assertEquals(GuideStationChecks.MAX_FEEDS, host.calls)
        assertEquals(GuideStationChecks.MAX_FEEDS, checks.state.value.rows.size)
        assertNull(checks.select(feed(1).key)); assertNull(checks.select(feed(2).key))
        checks.close()
    }

    @Test fun disposedOwnerRejectsQueuedCheckAndPlayActionsWithoutAProfileChange() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val checks = controller(host)
        checks.checkAlternatives(); runCurrent()
        val retry = checks::checkAlternatives
        checks.close()
        assertFalse(retry()); assertNull(checks.select(feed(1).key)); assertEquals(2, host.calls)
    }

    @Test fun routeOrDnsGenerationChangeInvalidatesAWorkingSelectionBeforeItsObserverRuns() = runTest {
        val host = Host(listOf(feed(1), feed(2)))
        val lease = ChannelProbeLease()
        val checks = controller(host, lease)
        checks.checkAlternatives(); runCurrent()
        val retire = CompletableDeferred<Unit>()
        val sports = launch { lease.check(LiveChannelProbeOwner.Sports("game", 1), { true }) {
            try { awaitCancellation() } finally { withContext(NonCancellable) { retire.await() } }
        } }
        runCurrent()
        val selected = async { checks.select(feed(1).key) }
        runCurrent()
        host.epoch = "route2-dns2"
        retire.complete(Unit); sports.join()
        assertNull(selected.await())
        checks.refresh()
        assertTrue(checks.state.value.rows.all { it.result == null })
        assertEquals(2, host.calls)
        checks.close()
    }
}
