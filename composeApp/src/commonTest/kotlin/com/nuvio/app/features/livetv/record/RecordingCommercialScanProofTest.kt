package com.nuvio.app.features.livetv.record

import kotlin.test.*

class RecordingCommercialScanProofTest {
    @Test fun completedScanRetainsOnlySubstantialRelativeIntervals() {
        assertEquals("10.0\t20.0\t0", RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 1500 FRAMES AT 2500", "1 2 0\n10 20 3", 60_000))
    }
    @Test fun successfulExitWithoutACompleteReadReportCannotPublishMarkers() {
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified("Incomplete", "10 20 0", 60_000) }
    }
    @Test fun aShortRecordingCannotAcceptTheTvThirtySecondCompletenessFloor() {
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 25 FRAMES AT 2500", "0 5 0", 20_000) }
    }
    @Test fun mismatchedClockAndMajoritySkipCoverageAreRejected() {
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 2000 FRAMES AT 2500", "10 20 0", 60_000) }
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 1500 FRAMES AT 2500", "0 59 0", 60_000) }
    }
    @Test fun zeroDetectedBreaksIsACompletedScanRatherThanARetryTrigger() {
        assertEquals("", RecordingCommercialScanProof.verified("FILE PROCESSING COMPLETE 1500 FRAMES AT 2500", "", 60_000))
    }
    @Test fun hostileReportsAndUtf8EdlAreBounded() {
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 999999999999999999999999999 FRAMES AT 1", "", 60_000) }
        assertFailsWith<IllegalArgumentException> { RecordingCommercialScanProof.verified(
            "FILE PROCESSING COMPLETE 1500 FRAMES AT 2500", "é".repeat(RecordingCommercials.MAX_EDL_BYTES), 60_000) }
    }
    @Test fun phoneRunBudgetIsBoundedEvenForMalformedOrVeryLongDurations() {
        assertEquals(60_000L, RecordingCommercialScanProof.budgetMs(0))
        assertEquals(180_000L, RecordingCommercialScanProof.budgetMs(60_000))
        assertEquals(7_200_000L, RecordingCommercialScanProof.budgetMs(Long.MAX_VALUE))
    }
}
