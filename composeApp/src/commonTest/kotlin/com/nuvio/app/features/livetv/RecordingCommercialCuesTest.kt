package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.CommercialBreak
import com.nuvio.app.features.livetv.record.CommercialCueSegment
import com.nuvio.app.features.livetv.record.RecordingCommercialCueTimeline
import com.nuvio.app.features.livetv.record.RecordingCommercialCues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingCommercialCuesTest {
    @Test fun repeatedProviderSnapshotsUseOnlySavedNewSegments() {
        val first = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-MEDIA-SEQUENCE:90\n#EXTINF:6,\na.ts\n#EXT-X-CUE-OUT:DURATION=12\n#EXTINF:6,\nb.ts"))
        val next = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-MEDIA-SEQUENCE:91\n#EXT-X-CUE-OUT:12\n#EXTINF:6,\nb.ts\n#EXT-X-CUE-OUT-CONT:ElapsedTime=6,Duration=12\n#EXTINF:6,\nc.ts\n#EXT-X-CUE-IN\n#EXT-X-DISCONTINUITY\n#EXTINF:5,\nd.ts"))
        val timeline = RecordingCommercialCueTimeline()
        first.segments.forEach { timeline.append(it) }
        assertFalse(timeline.append(next.segments.first()))
        next.segments.drop(1).forEach { timeline.append(it) }
        assertEquals(listOf(CommercialBreak(6000, 18_000)), timeline.finish(23_000, timingVerified = true))
    }

    @Test fun noDiscontinuityGuessAndUnclosedCueCannotRunAway() {
        val result = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-DISCONTINUITY\n#EXTINF:6,\na.ts\n#EXT-X-CUE-OUT-CONT:18/24\n#EXTINF:6,\nb.ts\n#EXTINF:6,\nc.ts\n#EXT-X-CUE-OUT\n#EXTINF:6,\nd.ts"))
        assertEquals(listOf(false, true, false, false), result.segments.map { it.commercial })
    }

    @Test fun unboundedCueRequiresClosingCueAndDroppedSegmentsHaveNoSavedTime() {
        val snapshot = assertNotNull(RecordingCommercialCues.snapshot("#EXTINF:10,\ndropped.ts\n#EXT-X-CUE-OUT\n#EXTINF:8.125,\na.ts\n#EXT-X-CUE-IN\n#EXTINF:5,\nb.ts"))
        val timeline = RecordingCommercialCueTimeline()
        assertFalse(timeline.append(snapshot.segments.first(), fullySaved = false))
        snapshot.segments.drop(1).forEach { timeline.append(it) }
        assertEquals(listOf(CommercialBreak(0, 8125)), timeline.finish(13_125, timingVerified = true))
    }

    @Test fun partiallyAppendedSegmentMakesAllLaterProviderOffsetsUnknown() {
        val timeline = RecordingCommercialCueTimeline()
        assertTrue(timeline.append(CommercialCueSegment(1, 6_000_000, true)))
        assertFalse(timeline.append(CommercialCueSegment(2, 6_000_000, false), fullySaved = false, partialBytes = true))
        assertFalse(timeline.append(CommercialCueSegment(3, 6_000_000, true)))
        assertTrue(timeline.finish(12_000, timingVerified = true).isEmpty())
    }

    @Test fun savedTagsNeedCompletedMediaAndNeverTreatRawCuesAsSavedMarkers() {
        val body = "#EXTM3U\n#EXTINF:6,\na.ts\n#NUVIO-COMMERCIAL\n#EXTINF:6,\nb.ts\n#EXTINF:6,\nc.ts"
        assertTrue(RecordingCommercialCues.savedPlaylist(body, 18_000).isEmpty())
        assertEquals(listOf(CommercialBreak(6000, 12_000)), RecordingCommercialCues.savedPlaylist("$body\n#EXT-X-ENDLIST", 18_000))
        assertTrue(RecordingCommercialCues.savedPlaylist("#EXT-X-CUE-OUT:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST", 6000).isEmpty())
        assertNull(RecordingCommercialCues.snapshot("#EXT-X-STREAM-INF:BANDWIDTH=1000\nvideo.m3u8"))
    }

    @Test fun fractionalSegmentTimingRoundsTheAccumulatedClockInsteadOfEveryPiece() {
        val timeline = RecordingCommercialCueTimeline()
        repeat(30) { timeline.append(CommercialCueSegment(it.toLong(), 333_333, it >= 3 && it < 9)) }
        assertEquals(listOf(CommercialBreak(1000, 3000)), timeline.finish(10_000, timingVerified = true))
    }

    @Test fun flatMediaRequiresVerifiedClockAndExactLengthEvenIfCueListLooksPlausible() {
        val timeline = RecordingCommercialCueTimeline()
        timeline.append(CommercialCueSegment(1, 6_000_000, true))
        timeline.append(CommercialCueSegment(2, 6_000_000, false))
        assertTrue(timeline.finish(12_000).isEmpty())
        assertTrue(timeline.finish(12_001, timingVerified = true).isEmpty())
        assertEquals(listOf(CommercialBreak(0, 6000)), timeline.finish(12_000, timingVerified = true))
        timeline.invalidate()
        assertTrue(timeline.finish(12_000, timingVerified = true).isEmpty())
    }

    @Test fun malformedOrOversizedSnapshotsNeverReturnPartialMarkers() {
        for (duration in listOf("NaN", "Infinity", "-1", "0", "86401", "bad"))
            assertNull(RecordingCommercialCues.snapshot("#EXTINF:$duration,\na.ts"))
        assertNull(RecordingCommercialCues.snapshot("#EXTINF:6,\na.ts\nb.ts"))
        assertNull(RecordingCommercialCues.snapshot("#EXT-X-MEDIA-SEQUENCE:${Long.MAX_VALUE}\n#EXTINF:6,\na.ts"))
        assertNull(RecordingCommercialCues.snapshot("x".repeat(RecordingCommercialCues.MAX_PLAYLIST_BYTES + 1)))
        assertNull(RecordingCommercialCues.snapshot("#EXTINF:1,\na.ts\n".repeat(RecordingCommercialCues.MAX_SEGMENTS + 1)))
        assertNull(RecordingCommercialCues.snapshot("#EXT-X-ENDLIST\n#EXTINF:6,\na.ts"))
    }

    @Test fun malformedContinuationStopsTheDurationClaim() {
        val snapshot = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-CUE-OUT:30\n#EXTINF:6,\na.ts\n#EXT-X-CUE-OUT-CONT:ElapsedTime=NaN,Duration=30\n#EXTINF:6,\nb.ts"))
        assertEquals(listOf(true, false), snapshot.segments.map { it.commercial })
    }

    @Test fun malformedExplicitOutCannotBecomeAnUnboundedCueAtTheNextIn() {
        for (duration in listOf("", "0", "-1", "NaN", "Infinity", "bad", "DURATION=oops", "DURATION=0", "86401")) {
            val snapshot = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-CUE-OUT:30\n#EXTINF:6,\na.ts\n#EXT-X-CUE-OUT:$duration\n#EXTINF:6,\nb.ts\n#EXT-X-CUE-IN"))
            assertEquals(listOf(true, false), snapshot.segments.map { it.commercial }, duration)
        }
        val bare = assertNotNull(RecordingCommercialCues.snapshot("#EXT-X-CUE-OUT\n#EXTINF:6,\na.ts\n#EXT-X-CUE-IN"))
        assertEquals(listOf(true), bare.segments.map { it.commercial })
    }
}
