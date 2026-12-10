package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.CommercialBreak
import com.nuvio.app.features.livetv.record.RecordingAutoSkip
import com.nuvio.app.features.livetv.record.RecordingCommercials
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingCommercialsTest {
    @Test fun comskipActionsAndBoundariesMatchTv() {
        val breaks = RecordingCommercials.edl("""
            05.25 10.500 0
            8 12 3
            12 13 3
            14 15 1
            15 16 2
            16 99 3
            NaN 5 0
            2 Infinity 0
            20 15 0
            -1 5 0
            malformed
        """.trimIndent(), 20_000)
        assertEquals(listOf(CommercialBreak(5250, 13_000), CommercialBreak(16_000, 20_000)), breaks)
        assertNull(RecordingCommercials.active(breaks, 5249))
        assertEquals(13_000L, RecordingCommercials.active(breaks, 5250)?.endMs)
        assertNull(RecordingCommercials.active(breaks, 13_000))
        assertNull(RecordingCommercials.active(breaks, 20_000))
    }

    @Test fun autoSkipClaimsOnceAndExplicitRewindCanWatchTheBreak() {
        val breaks = listOf(CommercialBreak(5000, 15_000), CommercialBreak(90_000, 120_000))
        val session = RecordingAutoSkip()
        fun jump(at: Long) = session.automaticTarget(breaks, at, enabled = true, positionReady = true, playing = true)
        assertNull(jump(4999))
        assertEquals(15_000L, jump(5000))
        assertNull(jump(5500))
        assertNull(jump(15_000))
        assertEquals(120_000L, jump(91_000))
        assertTrue(RecordingAutoSkip().claim(breaks.first()))
    }

    @Test fun pendingResumePauseScrubAndOffDoNotConsumeTheClaim() {
        val breaks = listOf(CommercialBreak(5000, 15_000))
        val session = RecordingAutoSkip()
        assertNull(session.automaticTarget(breaks, 6000))
        assertNull(session.automaticTarget(breaks, 6000, enabled = true, playing = true))
        assertNull(session.automaticTarget(breaks, 6000, enabled = true, positionReady = true))
        assertNull(session.automaticTarget(breaks, 6000, enabled = true, positionReady = true, playing = true, scrubbing = true))
        assertFalse(session.claimed(breaks.single()))
        assertEquals(15_000L, session.automaticTarget(breaks, 6000, enabled = true, positionReady = true, playing = true))
    }

    @Test fun manualSkipRechecksCurrentPositionAndConsumesTheAutomaticClaim() {
        val breaks = listOf(CommercialBreak(5000, 15_000), CommercialBreak(20_000, 30_000))
        val session = RecordingAutoSkip()
        assertNull(session.manualTarget(breaks, breaks.first(), 21_000))
        assertFalse(session.claimed(breaks.first()))
        assertEquals(15_000L, session.manualTarget(breaks, breaks.first(), 5000))
        assertTrue(session.claimed(breaks.first()))
        assertNull(session.automaticTarget(breaks, 5001, true, true, true))
    }

    @Test fun providerTimingWinsOverOverlappingDetectionAndAllowsDisjointBreaks() {
        val provider = CommercialBreak(654_000, 776_000)
        val detected = "205.23 266.93 0\n654.43 776.17 0\n1312.23 1454.03 0\n1572.37 1633.93 0"
        assertEquals(listOf(CommercialBreak(205_230, 266_930), provider, CommercialBreak(1_312_230, 1_454_030),
            CommercialBreak(1_572_370, 1_633_930)), RecordingCommercials.playbackBreaks(listOf(provider), detected, 1_696_000))
        assertEquals(listOf(provider), RecordingCommercials.playbackBreaks(listOf(provider), "0 650 0\n780 1200 0", 1_696_000))
    }

    @Test fun detectorWithoutProviderAlsoHasTheCoverageGuard() {
        assertTrue(RecordingCommercials.playbackBreaks(emptyList(), "0 66 0", 100_000).isEmpty())
        assertEquals(listOf(CommercialBreak(0, 65_000)), RecordingCommercials.playbackBreaks(emptyList(), "0 65 0", 100_000))
        assertTrue(RecordingCommercials.playbackBreaks(listOf(CommercialBreak(0, 66_000)), null, 100_000).isEmpty())
        assertTrue(RecordingCommercials.exceedsSkipLimit(emptyList(), 0))
    }

    @Test fun usableExternalEdlOverridesAndUnsafeOrEmptyExternalEdlFallsBack() {
        val provider = listOf(CommercialBreak(10_000, 20_000))
        assertEquals(listOf(CommercialBreak(30_000, 40_000)), RecordingCommercials.playbackBreaks(provider, "50 60 0", 100_000, "30 40 3"))
        assertEquals(provider, RecordingCommercials.playbackBreaks(provider, null, 100_000, "0 99 0"))
        assertEquals(provider, RecordingCommercials.playbackBreaks(provider, null, 100_000, "bad"))
    }

    @Test fun overlapIsMergedBeforeCoverageAndUntrustedLongsDoNotOverflow() {
        val repeated = List(20) { CommercialBreak(10_000, 20_000) }
        assertFalse(RecordingCommercials.exceedsSkipLimit(repeated, 100_000))
        assertEquals(listOf(CommercialBreak(10_000, 20_000)), RecordingCommercials.merge(repeated, 100_000))
        assertTrue(RecordingCommercials.exceedsSkipLimit(listOf(CommercialBreak(0, Long.MAX_VALUE)), Long.MAX_VALUE))
        assertEquals(listOf(CommercialBreak(1000, 2000)), RecordingCommercials.edl("1 1e300 0", 2000))
    }

    @Test fun byteLineAndEntryLimitsRejectTheWholeUntrustedPayload() {
        assertTrue(RecordingCommercials.edl("x".repeat(RecordingCommercials.MAX_EDL_BYTES + 1), 100_000).isEmpty())
        assertTrue(RecordingCommercials.edl("é".repeat(RecordingCommercials.MAX_EDL_BYTES / 2 + 1), 100_000).isEmpty())
        assertTrue(RecordingCommercials.edl("\n".repeat(16_385), 100_000).isEmpty())
        assertTrue(RecordingCommercials.edl("1 2 0\n".repeat(RecordingCommercials.MAX_BREAKS + 1), 100_000).isEmpty())
    }

    @Test fun adjacentDetectorRangeDoesNotReplaceProviderBoundary() {
        val provider = CommercialBreak(10_000, 20_000)
        assertEquals(listOf(CommercialBreak(5000, 10_000), provider),
            RecordingCommercials.playbackBreaks(listOf(provider), "5 10 0", 100_000))
    }
}
