package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.record.documents.*
import kotlin.test.*

class RecordingDocumentRangesTest {
    @Test fun smallInjectedPartBoundaryPreservesEveryMediaByteAndAllowsCrossPartSeeks() {
        val bytes = ByteArray(29) { it.toByte() }
        val parts = Array(6) { ByteArray(5) }
        var offset = 0
        for (span in RecordingDocumentRanges.writeSpans(0, bytes.size, partBytes = 5, maxParts = 6)) {
            bytes.copyInto(parts[span.part], span.offset.toInt(), offset, offset + span.count.toInt())
            offset += span.count.toInt()
        }
        val out = mutableListOf<Byte>()
        for (span in RecordingDocumentRanges.readSpans(listOf(5, 5, 5, 5, 5, 4), 3, 24))
            out += parts[span.part].slice(span.offset.toInt() until (span.offset + span.count).toInt())
        assertContentEquals(bytes.copyOfRange(3, 27), out.toByteArray())
    }

    @Test fun partPlannerBoundsCapacityAndRejectsOverflowNegativeAndBeyondEndPositions() {
        assertTrue(RecordingDocumentRanges.writeSpans(10, 0, 5, 2).isEmpty())
        assertFailsWith<IllegalArgumentException> { RecordingDocumentRanges.writeSpans(10, 1, 5, 2) }
        assertFailsWith<IllegalArgumentException> { RecordingDocumentRanges.writeSpans(Long.MAX_VALUE, 1) }
        assertFailsWith<IllegalArgumentException> { RecordingDocumentRanges.readSpans(listOf(5), 4, 2) }
        assertFailsWith<IllegalArgumentException> { RecordingDocumentRanges.readSpans(listOf(-1), 0, 0) }
    }

    @Test fun rangeParserSupportsWholePrefixOpenEndedAndSuffixWithoutMultiRangeOrOverflow() {
        assertEquals(RecordingDocumentRange(0, 20), RecordingDocumentRanges.http(null, 20))
        assertEquals(RecordingDocumentRange(0, 5), RecordingDocumentRanges.http("bytes=0-4", 20))
        assertEquals(RecordingDocumentRange(15, 5), RecordingDocumentRanges.http("bytes=15-", 20))
        assertEquals(RecordingDocumentRange(17, 3), RecordingDocumentRanges.http("bytes=-3", 20))
        assertEquals(RecordingDocumentRange(0, 20), RecordingDocumentRanges.http("bytes=-100", 20))
        for (range in listOf("bytes=20-", "bytes=5-4", "bytes=-0", "bytes=1-3,5-8", "bytes=0-999999999999999999999999", "../part"))
            assertNull(RecordingDocumentRanges.http(range, 20))
        assertNull(RecordingDocumentRanges.http("bytes=0-", 0))
    }
}
