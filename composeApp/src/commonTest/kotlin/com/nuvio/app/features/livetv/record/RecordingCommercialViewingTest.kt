package com.nuvio.app.features.livetv.record

import kotlin.test.*

class RecordingCommercialViewingTest {
    private fun view() = RecordingCommercialViewing(RecordingCommercialViewIdentity(1, "id", 1, "/owned/id", "recording.ts", "file:///owned/id/recording.ts"))
        .apply { publish(listOf(CommercialBreak(5_000, 15_000), CommercialBreak(25_000, 35_000))) }
    @Test fun initialResumeMustActuallyReachTheEngineBeforeAnAutomaticClaim() {
        val view = view(); val controller = Any()
        view.observe(controller, 28_000, 6_000, true)
        assertNull(view.automatic(6_000, true, true, false))
        view.observe(controller, 28_000, 28_000, true)
        assertEquals(35_000L, view.automatic(28_000, true, true, false))
    }
    @Test fun explicitRewindCanPlayAnAutomaticallySkippedIntervalNormally() {
        val view = view(); val controller = Any()
        view.observe(controller, null, 6_000, true)
        assertEquals(15_000L, view.automatic(6_000, true, true, false))
        view.observe(controller, null, 6_000, true)
        assertNull(view.automatic(6_000, true, true, false))
        assertEquals(CommercialBreak(5_000, 15_000), view.shown(6_000, true))
    }
    @Test fun oldManualButtonCannotSkipADifferentFreshInterval() {
        val view = view(); view.observe(Any(), null, 6_000, true)
        val shown = view.shown(6_000, true)!!
        assertNull(view.manual(shown, 26_000, true))
        assertEquals(15_000L, view.manual(shown, 6_100, true))
    }
    @Test fun engineRecoveryWaitsForItsResumeButRetainsPreviouslyClaimedBreaks() {
        val view = view(); view.observe(Any(), null, 6_000, true)
        assertEquals(15_000L, view.automatic(6_000, true, true, false))
        val replacement = Any()
        view.observe(replacement, 28_000, 0, true)
        assertNull(view.automatic(6_000, true, true, false))
        view.observe(replacement, 28_000, 28_000, true)
        assertEquals(35_000L, view.automatic(28_000, true, true, false))
        assertNull(view.automatic(6_000, true, true, false))
    }
    @Test fun disabledPausedScrubbingAndClosedOwnersNeverClaimAnAutomaticSkip() {
        val view = view(); view.observe(Any(), null, 6_000, true)
        assertNull(view.automatic(6_000, false, true, false))
        assertNull(view.automatic(6_000, true, false, false))
        assertNull(view.automatic(6_000, true, true, true))
        view.close(); view.publish(listOf(CommercialBreak(5_000, 15_000)))
        assertNull(view.shown(6_000, true)); assertNull(view.automatic(6_000, true, true, false))
    }
    @Test fun aNewPendingResumeOnTheSameControllerRevokesReadinessUntilActuallyApplied() {
        val view = view(); val controller = Any()
        view.observe(controller, null, 6_000, true)
        assertNotNull(view.shown(6_000, true))
        view.observe(controller, 28_000, 6_000, true)
        assertNull(view.shown(6_000, true))
        view.observe(controller, 28_000, 28_000, true)
        assertEquals(CommercialBreak(25_000, 35_000), view.shown(28_000, true))
    }
}
