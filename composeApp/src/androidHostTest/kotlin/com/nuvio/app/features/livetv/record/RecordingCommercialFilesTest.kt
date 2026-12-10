package com.nuvio.app.features.livetv.record

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class RecordingCommercialFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var rec: LiveTvRecording
    private lateinit var media: File
    private lateinit var info: File
    private var owned = true
    @Before fun setup() {
        val dir = temporary.newFolder("rec1")
        rec = LiveTvRecording("rec1", "ch", "Channel", null, "Show", startedAtMs = 1, stopAtMs = 100_001,
            status = RecordingStatus.DONE, durationSec = 100.0, dir = dir.absolutePath)
        media = File(dir, rec.fileName).apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        info = File(dir, "info.json").apply { writeText(JsonObject(rec.toJson() + ("future" to JsonPrimitive("keep"))).toString()) }
        mockkObject(RecordingPlatform)
        every { RecordingPlatform.ownsRecordingDirectory(rec.dir, rec.id) } answers { owned }
    }
    @After fun cleanup() { unmockkObject(RecordingPlatform) }

    @Test fun verifiedPublicationPreservesUnknownMetadataAndTheSavedMediaBytes() = runBlocking {
        val bytes = media.readBytes()
        val input = RecordingCommercialFiles.input(rec) { true }
        val publication = RecordingCommercialFiles.publication(rec, input, "5 15 0") { true }
        assertTrue(RecordingCommercialFiles.commit(rec, publication) { true })
        assertEquals(JsonPrimitive("keep"), (Json.parseToJsonElement(info.readText()) as JsonObject)["future"])
        assertContentEquals(bytes, media.readBytes())
        assertEquals(listOf(CommercialBreak(5000, 15_000)), RecordingCommercialFiles.markers(rec) { true })
        File(rec.dir, "recording.edl").writeText("20 30 0")
        assertEquals(listOf(CommercialBreak(20_000, 30_000)), RecordingCommercialFiles.markers(rec) { true })
    }
    @Test fun sameLengthMediaCorruptionDuringNativeScanCannotPublish() = runBlocking {
        val originalInfo = info.readText()
        val input = RecordingCommercialFiles.input(rec) { true }
        val oldTime = Files.getLastModifiedTime(media.toPath())
        val changed = media.readBytes().also { it[17] = (it[17] + 1).toByte() }
        media.writeBytes(changed)
        Files.setLastModifiedTime(media.toPath(), oldTime)
        assertEquals(oldTime, Files.getLastModifiedTime(media.toPath()))
        val publication = RecordingCommercialFiles.publication(rec, input, "5 15 0") { true }
        assertFalse(RecordingCommercialFiles.commit(rec, publication) { true })
        assertEquals(originalInfo, info.readText()); assertContentEquals(changed, media.readBytes())
    }
    @Test fun changedInfoCannotBeOverwrittenByAnOldCompletedScan() = runBlocking {
        val publication = RecordingCommercialFiles.publication(rec, RecordingCommercialFiles.input(rec) { true }, "5 15 0") { true }
        val renamed = JsonObject(rec.toJson() + ("title" to JsonPrimitive("New title"))).toString()
        info.writeText(renamed)
        assertFalse(RecordingCommercialFiles.commit(rec, publication) { true })
        assertEquals(renamed, info.readText()); assertTrue(media.exists())
        assertTrue(File(rec.dir).listFiles().orEmpty().none { it.name.startsWith(".commercial-info-") })
    }
    @Test fun sameLengthCorruptionAfterPublicationProofCannotPassTheFinalCommitEvenWithRestoredTimestamp() = runBlocking {
        val originalInfo = info.readText()
        val publication = RecordingCommercialFiles.publication(rec, RecordingCommercialFiles.input(rec) { true }, "5 15 0") { true }
        val oldTime = Files.getLastModifiedTime(media.toPath())
        val changed = media.readBytes().also { it[5] = (it[5] + 1).toByte() }
        media.writeBytes(changed); Files.setLastModifiedTime(media.toPath(), oldTime)
        assertEquals(oldTime, Files.getLastModifiedTime(media.toPath()))
        assertFalse(RecordingCommercialFiles.commit(rec, publication) { true })
        assertEquals(originalInfo, info.readText()); assertContentEquals(changed, media.readBytes())
    }
    @Test fun permissionRevocationAndRemovedVolumeKeepTheOriginalInfoAndMedia() = runBlocking {
        val originalInfo = info.readText(); val bytes = media.readBytes()
        val publication = RecordingCommercialFiles.publication(rec, RecordingCommercialFiles.input(rec) { true }, "5 15 0") { true }
        assertFalse(RecordingCommercialFiles.commit(rec, publication) { false })
        owned = false
        assertFalse(RecordingCommercialFiles.commit(rec, publication) { true })
        assertEquals(originalInfo, info.readText()); assertContentEquals(bytes, media.readBytes())
    }
    @Test fun laterHevcReplacementDoesNotGuessTheOldPhoneMarkersOrOldBasenameSidecarClock() = runBlocking {
        val publication = RecordingCommercialFiles.publication(rec, RecordingCommercialFiles.input(rec) { true }, "5 15 0") { true }
        assertTrue(RecordingCommercialFiles.commit(rec, publication) { true })
        File(rec.dir, "recording.edl").writeText("20 30 0")
        val converted = rec.copy(fileName = "hevc-new.mp4")
        assertTrue(media.renameTo(File(rec.dir, converted.fileName)))
        val raw = Json.parseToJsonElement(info.readText()) as JsonObject
        info.writeText(JsonObject(raw + ("fileName" to JsonPrimitive(converted.fileName))).toString())
        assertTrue(RecordingCommercialFiles.markers(converted) { true }.isEmpty())
        val roundTrip = LiveTvRecording.fromJson(Json.parseToJsonElement(info.readText()) as JsonObject, rec.dir)!!
        assertEquals("recording.ts", roundTrip.commercialScanMedia)
        assertEquals(JsonPrimitive("recording.ts"), roundTrip.toJson()["phoneCommercialMediaName"])
    }
    @Test fun legacyTvInlineMarkersStillReadWithoutAuthorizingAJobButMalformedBindingsFailClosed() = runBlocking {
        val legacy = JsonObject(rec.toJson() + ("detectedCommercials" to JsonPrimitive("5 15 0")))
        info.writeText(legacy.toString())
        assertEquals(listOf(CommercialBreak(5000, 15_000)), RecordingCommercialFiles.markers(rec) { true })
        info.writeText(JsonObject(legacy + ("phoneCommercialMediaName" to JsonPrimitive(false))).toString())
        assertTrue(RecordingCommercialFiles.markers(rec) { true }.isEmpty())
        val roundTrip = LiveTvRecording.fromJson(Json.parseToJsonElement(info.readText()) as JsonObject, rec.dir)!!
        info.writeText(roundTrip.toJson().toString())
        assertTrue(RecordingCommercialFiles.markers(rec) { true }.isEmpty())
    }
    @Test fun foreignIdentityOversizedInfoAndLinkedMediaAreRejected() = runBlocking {
        info.writeText(rec.copy(id = "other").toJson().toString())
        assertFailsWith<IllegalStateException> { RecordingCommercialFiles.input(rec) { true } }
        info.writeText(" ".repeat(RecordingCommercialMetadata.MAX_INFO_BYTES + 1))
        assertFailsWith<IllegalStateException> { RecordingCommercialFiles.input(rec) { true } }
        info.writeText(rec.toJson().toString())
        val external = temporary.newFile("unrelated.ts").apply { writeText("keep") }
        assertTrue(media.delete())
        Files.createSymbolicLink(media.toPath(), external.toPath())
        assertFailsWith<IllegalStateException> { RecordingCommercialFiles.input(rec) { true } }
        assertEquals("keep", external.readText())
    }
    @Test fun revocationDuringBoundedReadNeverPublishesOrChangesTheSavedBundle() = runBlocking {
        val originalInfo = info.readText(); val bytes = media.readBytes()
        val checks = AtomicInteger()
        assertFailsWith<IllegalStateException> { RecordingCommercialFiles.input(rec) { checks.incrementAndGet() < 4 } }
        assertEquals(originalInfo, info.readText()); assertContentEquals(bytes, media.readBytes())
    }
}
