package com.nuvio.app.features.livetv.record

import kotlin.test.*

class RecordingCommercialAuthorizationTest {
    private fun recording(status: RecordingStatus = RecordingStatus.RECORDING) = LiveTvRecording("rec1", "channel", "Channel", null,
        "Show", startedAtMs = 1, stopAtMs = 100_001, dir = "/owned/rec1", durationSec = 100.0, status = status)
    @Test fun importedPendingDoneMetadataCannotGrantAJobEvenIfDetectionIsNowEnabled() {
        val grants = RecordingCommercialNewCaptures()
        val imported = recording(RecordingStatus.DONE).copy(commercialScanPending = true)
        grants.started(imported, 1, enabled = true)
        assertNull(grants.finished(imported, 1, enabled = true))
    }
    @Test fun enabledNewCaptureGrantsExactlyOneMatchingFinishedTransition() {
        val grants = RecordingCommercialNewCaptures(); val rec = recording()
        grants.started(rec, 1, true)
        assertEquals(1, grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true))
        assertNull(grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true))
    }
    @Test fun sourceIdentityProfileChangesAndFailedFinishesCannotConsumeAsAValidNewJob() {
        for (finished in listOf(recording(RecordingStatus.FAILED), recording(RecordingStatus.DONE).copy(startedAtMs = 2),
            recording(RecordingStatus.DONE).copy(dir = "/other/rec1"))) {
            val grants = RecordingCommercialNewCaptures(); grants.started(recording(), 1, true)
            assertNull(grants.finished(finished, 1, true))
        }
        val grants = RecordingCommercialNewCaptures(); grants.started(recording(), 1, true)
        assertNull(grants.finished(recording(RecordingStatus.DONE), 2, true))
    }
    @Test fun enablingLaterOrRestoringPreferencesCannotAdoptAnOlderCapture() {
        val grants = RecordingCommercialNewCaptures(); val rec = recording()
        grants.started(rec, 1, false)
        assertNull(grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true))
        grants.started(rec, 1, true); grants.clear()
        assertNull(grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true))
    }
    @Test fun pendingRequestBoundsAndProfileRevocationDoNotWeakenExplicitManualOwnership() {
        val queue = RecordingCommercialRequests()
        repeat(64) { index -> assertTrue(queue.add(recording(RecordingStatus.DONE).copy(id = "r$index"), 1, manual = index == 0)) }
        assertFalse(queue.add(recording(RecordingStatus.DONE).copy(id = "overflow"), 1, true))
        queue.invalidate(1, false)
        assertTrue(queue.first()!!.manual); assertEquals("r0", queue.first()!!.recording.id)
        queue.invalidate(2, true)
        assertNull(queue.first())
    }
    @Test fun longCaptureRetainsItsUserProfileIdentityAcrossMetadataRefreshButNotAnotherAccount() {
        val rec = recording()
        val grants = RecordingCommercialNewCaptures()
        grants.started(rec, 1, true, "account-a/profile-a", Any())
        assertEquals(1, grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true, "account-a/profile-a", Any()))
        grants.started(rec, 1, true, "account-a/profile-a", Any())
        assertNull(grants.finished(rec.copy(status = RecordingStatus.DONE), 1, true, "account-b/profile-b", Any()))
    }
    @Test fun aShortManualRequestCannotAdoptAReplacementOwnerSnapshotAtTheSameProfileIndex() {
        val queue = RecordingCommercialRequests()
        val owner = Any()
        assertTrue(queue.add(recording(RecordingStatus.DONE), 1, true, owner))
        queue.invalidate(1, true, Any())
        assertNull(queue.first())
    }
    @Test fun cancelledWorkCannotAdoptOrRemoveAnEqualReplacementForTheSameRecording() {
        val queue = RecordingCommercialRequests()
        val rec = recording(RecordingStatus.DONE)
        val owner = Any()
        assertTrue(queue.add(rec, 1, true, owner))
        val cancelled = assertNotNull(queue.first())
        queue.remove(rec.id) // Explicit Cancel, while the old worker is still retiring.
        assertFalse(queue.contains(cancelled))
        assertTrue(queue.add(rec, 1, true, owner))
        val replacement = assertNotNull(queue.first())
        assertEquals(cancelled, replacement) // Value equality cannot authorize this lifetime.
        assertNotSame(cancelled, replacement)
        assertFalse(queue.contains(cancelled))
        assertFalse(queue.remove(cancelled)) // Old completed cleanup cannot consume new Find.
        assertSame(replacement, queue.first())
        assertTrue(queue.contains(replacement))
        assertTrue(queue.remove(replacement))
        assertNull(queue.first())
    }

}
