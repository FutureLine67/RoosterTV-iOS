package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.parseObject
import com.nuvio.app.features.livetv.record.CommercialBreak
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.RecordingCommercialInfo
import com.nuvio.app.features.livetv.record.RecordingCommercialMetadata
import com.nuvio.app.features.livetv.record.RecordingCommercials
import com.nuvio.app.features.livetv.record.RecordingStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingCommercialMetadataTest {
    private fun recording(file: String = "recording.ts") = LiveTvRecording("rec1", "ch", "Channel", null, "Show",
        programStartMs = 1_700_000_000_000, programStopMs = 1_700_001_800_000, startedAtMs = 1_699_999_880_000,
        stopAtMs = 1_700_002_100_000, status = RecordingStatus.DONE, dir = "/owned/rec1", durationSec = 100.0, fileName = file)
    private fun info(recording: LiveTvRecording = recording(), edl: String = "5 15 0"): String =
        JsonObject(recording.toJson() + ("detectedCommercials" to JsonPrimitive(edl))).toString()

    @Test fun legacyAndPendingTvMetadataParseWithoutStartingAnyWork() {
        assertEquals(RecordingCommercialInfo(), RecordingCommercialMetadata.parseInfo("{}"))
        assertEquals(RecordingCommercialInfo(true, "5 15 0", 1, false), RecordingCommercialMetadata.parseInfo(
            """{"commercialScanPending":true,"detectedCommercials":"5 15 0","commercialBreakCount":1,"commercialScanFailed":false,"future":{"keep":true}}"""))
        assertEquals(RecordingCommercialInfo(scanFailed = true, breakCount = 0), RecordingCommercialMetadata.parseInfo(
            """{"commercialScanFailed":true,"commercialBreakCount":0}"""))
    }

    @Test fun emptySerializedMarkerSentinelAndLegacyAbsenceRestoreTheDefaultRecording() {
        val rec = recording()
        val raw = rec.toJson()
        assertEquals(JsonPrimitive(""), raw["detectedCommercials"])
        assertEquals(RecordingCommercialInfo(), RecordingCommercialMetadata.fromObject(raw))
        assertEquals(rec, LiveTvRecording.fromJson(raw, rec.dir))
        val legacy = JsonObject(raw.filterKeys { it != "detectedCommercials" })
        assertEquals(rec, LiveTvRecording.fromJson(legacy, rec.dir))
    }

    @Test fun populatedCommercialMetadataSurvivesTheActualRecordingJsonRoundTrip() {
        val rec = recording().copy(commercialScanPending = true, detectedCommercials = "5 15 0\n",
            commercialBreakCount = 1, commercialScanFailed = true, commercialScanMedia = "recording.ts")
        val raw = rec.toJson()
        assertEquals(rec, LiveTvRecording.fromJson(raw, rec.dir))
        assertEquals(RecordingCommercialInfo(true, "5 15 0\n", 1, true), RecordingCommercialMetadata.fromObject(raw))
    }

    @Test fun malformedTypesCannotBecomeMarkersFlagsOrCounts() {
        assertEquals(RecordingCommercialInfo(), RecordingCommercialMetadata.parseInfo(
            """{"commercialScanPending":"true","commercialScanFailed":1,"detectedCommercials":12,"commercialBreakCount":"2"}"""))
        assertEquals(-1, RecordingCommercialMetadata.parseInfo("""{"commercialBreakCount":999999}""")?.breakCount)
        assertNull(RecordingCommercialMetadata.parseInfo("[]"))
        assertNull(RecordingCommercialMetadata.parseInfo("broken"))
    }

    @Test fun metadataAndUtf8EdlAreBoundedBeforeUse() {
        val raw = """{"detectedCommercials":"${"é".repeat(RecordingCommercials.MAX_EDL_BYTES / 2 + 1)}"}"""
        assertNull(RecordingCommercialMetadata.parseInfo(raw)?.detectedEdl)
        assertNull(RecordingCommercialMetadata.parseInfo(" ".repeat(RecordingCommercialMetadata.MAX_INFO_BYTES + 1)))
        assertTrue(RecordingCommercialMetadata.forRecording(recording(), info(edl = "0 99 0")).isEmpty())
    }

    @Test fun flatTsAndHevcMp4UseTheSameRelativeClockWithoutGuideOrCapturePadding() {
        for (file in listOf("recording.ts", "recording.mp4", "hevc-12345678-abcd.mp4")) {
            val rec = recording(file)
            val breaks = RecordingCommercialMetadata.forRecording(rec, info(rec))
            assertEquals(listOf(CommercialBreak(5000, 15_000)), breaks)
            assertEquals(15_000L, RecordingCommercials.active(breaks, 5000)?.endMs)
            assertNull(RecordingCommercials.active(breaks, rec.programStartMs + 5000))
            assertEquals(file.substringBeforeLast('.') + ".edl", RecordingCommercialMetadata.sidecarName(file))
        }
    }

    @Test fun staleMediaIdentityActiveRecordingAndUnverifiedPathsHaveNoMarkers() {
        val rec = recording()
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(id = "rec2"), info(rec)).isEmpty())
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(startedAtMs = 2), info(rec)).isEmpty())
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(fileName = "recording.mp4"), info(rec)).isEmpty())
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(status = RecordingStatus.RECORDING), info(rec)).isEmpty())
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(fileName = "../recording.ts"), info(rec)).isEmpty())
        for (path in listOf("../recording.ts", "/recording.ts", "dir/recording.ts", "dir\\recording.ts", "content://recording.ts", "recording.ts?token=x", "recording.mkv"))
            assertNull(RecordingCommercialMetadata.sidecarName(path))
    }

    @Test fun malformedAndUnknownDurationsOrStatusCannotAuthorizeSkips() {
        val rec = recording()
        val original = parseObject(info(rec))
        for ((name, value) in listOf("durationSec" to JsonPrimitive("100"), "durationSec" to JsonPrimitive(0),
            "durationSec" to JsonPrimitive(101), "status" to JsonPrimitive("unknown"), "startedAtMs" to JsonPrimitive(rec.startedAtMs.toString()))) {
            assertTrue(RecordingCommercialMetadata.forRecording(rec, JsonObject(original + (name to value)).toString()).isEmpty())
        }
        assertTrue(RecordingCommercialMetadata.forRecording(rec.copy(durationSec = Double.NaN), info(rec)).isEmpty())
    }

    @Test fun sidecarPrecedenceAndCueClockAdmissionUseTheExactCurrentMedia() {
        val rec = recording()
        val cues = listOf(CommercialBreak(20_000, 30_000))
        assertEquals(listOf(CommercialBreak(5000, 15_000)), RecordingCommercialMetadata.forRecording(rec, info(rec), providerBreaks = cues))
        assertEquals(listOf(CommercialBreak(5000, 15_000), cues.single()),
            RecordingCommercialMetadata.forRecording(rec, info(rec), providerBreaks = cues, providerTimingVerified = true))
        assertEquals(listOf(CommercialBreak(40_000, 50_000)), RecordingCommercialMetadata.forRecording(rec, info(rec),
            externalEdl = "40 50 3", providerBreaks = cues, providerTimingVerified = true))
    }

    @Test fun readingMarkersLeavesOpaqueMetadataAndPendingChoiceUntouched() {
        val rec = recording()
        val raw = JsonObject(parseObject(info(rec)) + mapOf("future" to parseObject("""{"opaque":[1,2,3]}"""),
            "commercialScanPending" to JsonPrimitive(true)))
        val before = raw.toString()
        val parsed = RecordingCommercialMetadata.fromObject(raw)
        assertTrue(parsed.scanPending)
        assertFalse(parsed.scanFailed)
        assertEquals(listOf(CommercialBreak(5000, 15_000)), RecordingCommercialMetadata.forRecording(rec, before))
        assertEquals(before, raw.toString())
    }

    @Test fun sidecarRequiresBoundedCompleteUtf8AndPlausibleCoverage() {
        assertEquals(listOf(CommercialBreak(5000, 15_000)), RecordingCommercialMetadata.sidecar("5 15 0".encodeToByteArray(), 100_000))
        assertNull(RecordingCommercialMetadata.sidecar(byteArrayOf(0xc3.toByte(), 0x28), 100_000))
        assertNull(RecordingCommercialMetadata.sidecar(ByteArray(RecordingCommercials.MAX_EDL_BYTES + 1), 100_000))
        assertNull(RecordingCommercialMetadata.sidecar("0 99 0".encodeToByteArray(), 100_000))
        assertNull(RecordingCommercialMetadata.sidecar("malformed".encodeToByteArray(), 100_000))
    }
}
