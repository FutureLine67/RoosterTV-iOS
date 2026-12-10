package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.parseObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class RecordingMoveTransactionTest {
    @get:Rule val temporary = TemporaryFolder()
    private data class Fixture(val source: File, val target: File, val recording: LiveTvRecording,
        val storage: ManagedRecordingStorage, val choices: MutableList<RecordingStorageChoice>, val bytes: ByteArray)

    @Test fun `verified media metadata and retention markers publish before source removal`() {
        val f = fixture()
        var published = false
        val mover = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }) { source ->
            assertTrue(published); assertTrue(source.exists()); source.deleteRecursively()
        }
        var copied = 0L
        val result = mover.move(f.recording, USB, { true }, { bytes, _ -> copied = bytes }) { path ->
            assertTrue(f.source.exists())
            assertArrayEquals(f.bytes, File(path, "recording.ts").readBytes())
            assertEquals("protected", File(path, "playback.json").readText())
            assertEquals(File(f.source, "info.json").readText(), File(path, "info.json").readText())
            published = true; true
        }
        assertTrue(result.sourceRemoved); assertFalse(f.source.exists())
        assertTrue(copied >= f.bytes.size)
        assertArrayEquals(f.bytes, File(result.destination, "recording.ts").readBytes())
        assertFalse(File(result.destination, ".move-owner").exists())
        assertNoPartial(f)
    }

    @Test fun `cancel mid copy keeps original byte-for-byte and discards only this hidden copy`() {
        val f = fixture(); var allowed = true
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { allowed },
            { bytes, _ -> if (bytes >= 64 * 1024) allowed = false }, { true }) }
        originalKept(f); assertFalse(File(f.target, "rec1").exists()); assertNoPartial(f)
    }

    @Test fun `removed volume between chunks cannot publish or delete source`() {
        val f = fixture()
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true },
            { _, _ -> f.choices.removeAll { it.id == USB } }, { true }) }
        originalKept(f); assertFalse(File(f.target, "rec1").exists())
        // An unavailable root has lost ownership authority, including cleanup authority.
        assertEquals(1, f.target.listFiles().orEmpty().count { it.name.startsWith(".moving-") })
        f.choices += RecordingStorageChoice(USB, "External", f.target.path, Long.MAX_VALUE)
        assertEquals(listOf(f.source.path), f.storage.directories())
        originalKept(f)
    }

    @Test fun `low destination space before or during copy preserves source`() {
        val first = fixture()
        expectFailure { ManagedRecordingMove(first.storage, { ManagedRecordingMove.MARGIN }).move(first.recording, USB, { true }, { _, _ -> }, { true }) }
        originalKept(first); assertNoPartial(first)
        val second = fixture(); var free = Long.MAX_VALUE
        expectFailure { ManagedRecordingMove(second.storage, { free }).move(second.recording, USB, { true },
            { _, _ -> free = 0 }, { true }) }
        originalKept(second); assertNoPartial(second)
    }

    @Test fun `metadata identity change during copy aborts without replacing it`() {
        val f = fixture(); var changed = false
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ ->
            if (!changed) { changed = true; File(f.source, "info.json").writeText("new identity") }
        }, { true }) }
        assertEquals("new identity", File(f.source, "info.json").readText())
        assertArrayEquals(f.bytes, File(f.source, "recording.ts").readBytes()); assertNoPartial(f)
    }

    @Test fun `recorder rejecting publication rolls back destination and keeps original`() {
        val f = fixture()
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { false }) }
        originalKept(f); assertFalse(File(f.target, "rec1").exists()); assertNoPartial(f)
    }

    @Test fun `existing destination is never overwritten`() {
        val f = fixture()
        val previous = File(f.target, "rec1").apply { mkdir(); File(this, "keep").writeText("existing") }
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { true }) }
        assertEquals("existing", File(previous, "keep").readText()); originalKept(f)
    }

    @Test fun `read-back checksum rejects a same-length corrupted copy`() {
        val f = fixture(); var corrupted = false
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ ->
            if (!corrupted) {
                val temp = f.target.listFiles()!!.single { it.name.startsWith(".moving-") }
                val media = File(temp, "recording.ts")
                if (media.isFile) { RandomAccessFile(media, "rw").use { it.seek(0); it.write(99) }; corrupted = true }
            }
        }, { true }) }
        assertTrue(corrupted); originalKept(f); assertNoPartial(f)
    }

    @Test fun `failed source removal leaves a complete verified destination without recovery deletion`() {
        val f = fixture()
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }, { false }).move(f.recording, USB, { true }, { _, _ -> }, { true })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertArrayEquals(f.bytes, File(result.destination, "recording.ts").readBytes())
        f.storage.directories() // Restart/discovery does not finish a destructive step automatically.
        originalKept(f)
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { true }) }
        originalKept(f)
    }

    @Test fun `revocation immediately after accepted publication retains the original`() {
        val f = fixture(); var allowed = true
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { allowed }, { _, _ -> }, {
            allowed = false; true
        })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertArrayEquals(f.bytes, File(result.destination, "recording.ts").readBytes())
    }

    @Test fun `destination removal immediately after publication never authorizes source deletion`() {
        val f = fixture()
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, {
            f.choices.removeAll { choice -> choice.id == USB }; true
        })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertArrayEquals(f.bytes, File(result.destination, "recording.ts").readBytes())
    }

    @Test fun `same length destination corruption after publication keeps the intact original`() {
        val f = fixture()
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { path ->
            RandomAccessFile(File(path, "recording.ts"), "rw").use { it.seek(0); it.write(99) }; true
        })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertTrue(result.restoreSource)
    }

    @Test fun `missing destination media after publication keeps the intact original`() {
        val f = fixture()
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { path ->
            assertTrue(File(path, "recording.ts").delete()); true
        })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertTrue(result.restoreSource)
    }

    @Test fun `destination metadata replacement after publication cannot authorize source removal`() {
        val f = fixture()
        val result = ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { path ->
            File(path, "info.json").writeText("changed metadata"); true
        })
        assertFalse(result.sourceRemoved); originalKept(f)
        assertTrue(result.restoreSource)
        assertEquals(f.recording, LiveTvRecording.fromJson(parseObject(File(f.source, "info.json").readText()), f.source.path))
    }

    @Test fun `deep unexpected folders and stale snapshot are rejected without data loss`() {
        val f = fixture()
        var folder = f.source
        repeat(10) { folder = File(folder, "child").apply { mkdir() } }
        File(folder, "keep").writeText("nested")
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { true }) }
        originalKept(f); assertEquals("nested", File(folder, "keep").readText())
        val stale = fixture()
        expectFailure { ManagedRecordingMove(stale.storage, { Long.MAX_VALUE }).move(stale.recording.copy(title = "different"), USB, { true }, { _, _ -> }, { true }) }
        originalKept(stale)
    }

    @Test fun `oversized metadata is rejected before loading it and leaves original files intact`() {
        val f = fixture()
        RandomAccessFile(File(f.source, "info.json"), "rw").use { it.setLength(4 * 1024 * 1024 + 1L) }
        expectFailure { ManagedRecordingMove(f.storage, { Long.MAX_VALUE }).move(f.recording, USB, { true }, { _, _ -> }, { true }) }
        originalKept(f); assertNoPartial(f)
        assertEquals(4 * 1024 * 1024 + 1L, File(f.source, "info.json").length())
    }

    @Test fun `linked media and nested directory entries cannot be copied or delete their targets`() {
        val file = fixture()
        val outside = temporary.newFile().apply { writeText("outside media") }
        val linkedMedia = File(file.source, "extra.ts").toPath()
        java.nio.file.Files.createSymbolicLink(linkedMedia, outside.toPath())
        try {
            expectFailure { ManagedRecordingMove(file.storage, { Long.MAX_VALUE }).move(file.recording, USB, { true }, { _, _ -> }, { true }) }
            originalKept(file); assertNoPartial(file); assertEquals("outside media", outside.readText())
        } finally { java.nio.file.Files.deleteIfExists(linkedMedia) }

        val directory = fixture()
        val outsideDir = temporary.newFolder().apply { File(this, "keep").writeText("outside folder") }
        val linkedDirectory = File(directory.source, "nested").toPath()
        java.nio.file.Files.createSymbolicLink(linkedDirectory, outsideDir.toPath())
        try {
            expectFailure { ManagedRecordingMove(directory.storage, { Long.MAX_VALUE }).move(directory.recording, USB, { true }, { _, _ -> }, { true }) }
            originalKept(directory); assertNoPartial(directory); assertEquals("outside folder", File(outsideDir, "keep").readText())
        } finally { java.nio.file.Files.deleteIfExists(linkedDirectory) }
    }

    private fun fixture(): Fixture {
        val base = temporary.newFolder()
        val internal = File(base, "internal").apply { mkdir() }
        val target = File(base, "usb").apply { mkdir() }
        val source = File(internal, "rec1").apply { mkdir() }
        val recording = LiveTvRecording.fromJson(parseObject("""{"id":"rec1","title":"Recording","status":"DONE","fileName":"recording.ts","startedAtMs":1,"durationSec":60}"""), source.path)!!
        File(source, "info.json").writeText(recording.toJson().toString())
        val bytes = ByteArray(256 * 1024) { (it % 251).toByte() }
        File(source, "recording.ts").writeBytes(bytes)
        File(source, "playback.json").writeText("protected")
        val choices = mutableListOf(RecordingStorageChoice("", "Device", internal.path, Long.MAX_VALUE), RecordingStorageChoice(USB, "USB", target.path, Long.MAX_VALUE))
        return Fixture(source, target, recording, ManagedRecordingStorage { choices.toList() }, choices, bytes)
    }
    private fun originalKept(f: Fixture) { assertTrue(f.source.isDirectory); assertArrayEquals(f.bytes, File(f.source, "recording.ts").readBytes()) }
    private fun assertNoPartial(f: Fixture) { assertTrue(f.target.listFiles().orEmpty().none { it.name.startsWith(".moving-") }) }
    private fun expectFailure(block: () -> Unit) { try { block(); fail("Move unexpectedly succeeded") } catch (_: IllegalStateException) { } }
    companion object { private const val USB = "app-volume:ABCD-1234" }
}
