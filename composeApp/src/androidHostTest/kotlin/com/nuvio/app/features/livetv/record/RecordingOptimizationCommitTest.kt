package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.optString
import com.nuvio.app.features.livetv.data.parseObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordingOptimizationCommitTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun replace(from: File, to: File) { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
    private data class Fixture(val rec: LiveTvRecording, val source: File, val output: File, val raw: String)
    private fun fixture(): Fixture {
        val dir = temporary.newFolder()
        val rec = LiveTvRecording("fixture", "channel", "Fixture channel", null, "No program guide available", startedAtMs = 1, stopAtMs = 2, endedAtMs = 2, status = RecordingStatus.DONE, dir = dir.path, sizeBytes = 4096, durationSec = 60.0)
        val raw = rec.toJson().toString().dropLast(1) + ",\"future\":{\"preserve\":true}}"
        File(dir, "info.json").writeText(raw)
        return Fixture(rec, File(dir, rec.fileName).also { it.writeBytes(ByteArray(4096) { 12 }) }, File(dir, "hevc-test.part.mp4").also { it.writeBytes(ByteArray(1000) { 34 }) }, raw)
    }
    private fun RecordingOptimizationCommit.prepare(f: Fixture) = prepare(f.rec, f.source, f.output, f.raw, f.source.length(), f.source.lastModified())

    @Test fun commitsOnlyMediaFieldsThenRecoversCleanupWithoutChangingIdentity() {
        val f = fixture(); val tx = RecordingOptimizationCommit(::replace); val before = f.source.readBytes()
        val p = tx.prepare(f)
        assertEquals(f.raw, File(f.rec.dir, "info.json").readText())
        tx.commit(p)
        assertContentEquals(before, f.source.readBytes())
        val after = parseObject(File(f.rec.dir, "info.json").readText())
        val original = parseObject(f.raw)
        original.forEach { (key, value) -> if (key !in setOf("fileName", "sizeBytes")) assertEquals(value, after[key], key) }
        assertEquals(p.media.name, after.optString("fileName"))
        assertTrue(RecordingOptimizationCommit(::replace).recover(f.rec))
        assertFalse(f.source.exists()); assertTrue(p.media.exists())
        assertFalse(RecordingOptimizationCommit(::replace).recover(f.rec))
    }

    @Test fun failedMetadataReplacementKeepsOriginalAndOriginalMetadata() {
        val f = fixture()
        val tx = RecordingOptimizationCommit { from, to -> if (to.name == "info.json") throw IOException("synthetic commit failure") else replace(from, to) }
        val p = tx.prepare(f)
        assertFailsWith<IOException> { tx.commit(p) }
        assertEquals(f.raw, File(f.rec.dir, "info.json").readText()); assertTrue(f.source.exists()); assertFalse(p.media.exists())
        assertFalse(RecordingOptimizationCommit(::replace).recover(f.rec))
    }

    @Test fun changedSourceOrMetadataCannotOverwriteRecording() {
        val f = fixture(); val tx = RecordingOptimizationCommit(::replace); val p = tx.prepare(f)
        f.source.appendBytes(byteArrayOf(1))
        assertFailsWith<IllegalStateException> { tx.commit(p) }
        assertEquals(f.raw, File(f.rec.dir, "info.json").readText()); assertTrue(f.source.exists())
        val g = fixture(); val q = tx.prepare(g)
        File(g.rec.dir, "info.json").writeText(g.raw.replace("No program guide available", "User edited title"))
        assertFailsWith<IllegalStateException> { tx.commit(q) }
        assertTrue(File(g.rec.dir, "info.json").readText().contains("User edited title")); assertTrue(g.source.exists())
    }

    @Test fun crashBeforeMetadataCommitRollsBackOnlyOwnedConvertedFile() {
        val f = fixture(); val tx = RecordingOptimizationCommit(::replace); val p = tx.prepare(f)
        replace(p.output, p.media)
        assertFalse(RecordingOptimizationCommit(::replace).recover(f.rec))
        assertTrue(f.source.exists()); assertFalse(p.media.exists())
        assertEquals(f.raw, File(f.rec.dir, "info.json").readText())
    }

    @Test fun recoveryLeavesEverythingWhenIdentityChanged() {
        val f = fixture(); val tx = RecordingOptimizationCommit(::replace); val p = tx.prepare(f); tx.commit(p)
        File(f.rec.dir, "info.json").writeText(File(f.rec.dir, "info.json").readText().replace("\"fixture\"", "\"other-recording\""))
        assertFailsWith<IllegalStateException> { tx.recover(f.rec) }
        assertTrue(f.source.exists()); assertTrue(p.media.exists())
    }

    @Test fun noPublicationWhenOutputIsNotSmaller() {
        val f = fixture(); f.output.writeBytes(ByteArray(4096))
        assertFailsWith<IllegalArgumentException> { RecordingOptimizationCommit(::replace).prepare(f) }
        assertTrue(f.source.exists()); assertEquals(f.raw, File(f.rec.dir, "info.json").readText())
    }

    @Test fun interruptedExportWithoutJournalReclaimsOnlyOwnedUnreferencedTemporaryFiles() {
        val f = fixture()
        val dir = File(f.rec.dir)
        val before = f.source.readBytes()
        val partial = File(dir, "hevc-11111111-1111-4111-8111-111111111111.part.mp4").apply { writeBytes(ByteArray(2048)) }
        val metadata = File(dir, "hevc-22222222-2222-4222-8222-222222222222.info.tmp").apply { writeText("interrupted metadata") }
        val committed = File(dir, "hevc-33333333-3333-4333-8333-333333333333.mp4").apply { writeText("retained media") }
        val referenced = File(dir, "hevc-44444444-4444-4444-8444-444444444444.part.mp4").apply { writeText("current metadata's target") }
        val selected = File(dir, "hevc-55555555-5555-4555-8555-555555555555.part.mp4").apply { writeText("current recording's target") }
        val raw = JsonObject(parseObject(f.raw) + ("fileName" to JsonPrimitive(referenced.name))).toString()
        File(dir, "info.json").writeText(raw)
        val expected = f.rec.copy(fileName = selected.name)
        assertFalse(RecordingOptimizationCommit(::replace).recover(expected))
        assertFalse(partial.exists()); assertFalse(metadata.exists())
        assertContentEquals(before, f.source.readBytes())
        assertEquals(raw, File(dir, "info.json").readText())
        assertEquals("retained media", committed.readText())
        assertEquals("current metadata's target", referenced.readText())
        assertEquals("current recording's target", selected.readText())
        assertTrue(f.output.isFile) // A non-UUID filename belongs to neither temporary pattern.
    }

    @Test fun interruptedPostPublicationCleanupKeepsCommittedMediaAndIgnoresForeignIdentity() {
        val f = fixture(); val tx = RecordingOptimizationCommit(::replace)
        val p = tx.prepare(f); tx.commit(p)
        val committedBytes = p.media.readBytes()
        val leftover = File(f.rec.dir, "hevc-66666666-6666-4666-8666-666666666666.part.mp4").apply { writeBytes(ByteArray(2048)) }
        val temporaryMetadata = File(f.rec.dir, "hevc-77777777-7777-4777-8777-777777777777.info.tmp").apply { writeText("stale metadata") }
        val foreign = File(f.rec.dir, "hevc-user-file.part.mp4").apply { writeText("unrelated file") }
        val metadataFile = File(f.rec.dir, "info.json")
        val raw = metadataFile.readText()
        metadataFile.writeText(JsonObject(parseObject(raw) + ("id" to JsonPrimitive("other-recording"))).toString())
        assertFailsWith<IllegalStateException> { tx.recover(f.rec) }
        assertTrue(leftover.isFile); assertTrue(temporaryMetadata.isFile); assertTrue(f.source.isFile)
        assertContentEquals(committedBytes, p.media.readBytes())
        metadataFile.writeText(raw)
        assertTrue(tx.recover(f.rec))
        assertFalse(f.source.exists()); assertFalse(leftover.exists()); assertFalse(temporaryMetadata.exists())
        assertContentEquals(committedBytes, p.media.readBytes())
        assertEquals(raw, metadataFile.readText())
        assertEquals("unrelated file", foreign.readText())
    }

    @Test fun fragmentedOutputProducesACompleteExistingPublisherIndex() {
        val file = temporary.newFile("hevc.mp4")
        fun box(type: String, payload: Int) = java.nio.ByteBuffer.allocate(8 + payload).putInt(8 + payload).put(type.toByteArray(Charsets.ISO_8859_1)).put(ByteArray(payload)).array()
        file.writeBytes(box("ftyp", 12) + box("moov", 0) + box("moof", 0) + box("mdat", 50) + box("moof", 0) + box("mdat", 70))
        val (init, pieces) = Mp4Pieces.scan(file, 10.0)
        assertEquals(0L, init.offset)
        assertEquals(init.length, pieces.first().offset)
        assertEquals(file.length(), init.length + pieces.sumOf { it.length })
        assertEquals(10.0, pieces.sumOf { it.durationSec }, 0.0001)
    }
}
