package com.nuvio.app.features.livetv.record

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ManagedRecordingStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `only internal network and validated opaque volume ids are accepted`() {
        assertEquals("", RecordingStorageSelection.normalize(null))
        assertEquals("network", RecordingStorageSelection.normalize("network"))
        assertEquals("app-volume:ABCD-1234", RecordingStorageSelection.normalize("app-volume:abcd-1234"))
        for (value in listOf("/storage/ABCD", "content://tree/drive", "folder:ABCD:Shows", "app-volume:../outside", "app-volume:ßabc", "network_p2", " app-volume:ABCD-1234"))
            assertEquals(value, "", RecordingStorageSelection.normalize(value))
    }

    @Test fun `capture defaults internal and network retains internal staging while USB is explicit`() {
        val internal = temporary.newFolder("internal")
        val usb = temporary.newFolder("usb")
        val roots = listOf(choice("", internal), choice("app-volume:ABCD-1234", usb))
        val storage = ManagedRecordingStorage { roots }
        assertEquals(internal, storage.captureRoot(""))
        assertEquals(internal, storage.captureRoot("network"))
        assertEquals(usb, storage.captureRoot("app-volume:ABCD-1234"))
        assertEquals(internal, storage.captureRoot("app-volume:FFFF-0000"))
    }

    @Test fun `removed roots lose ownership and free-space authority instead of adopting siblings`() {
        val internal = temporary.newFolder("internal")
        val usb = temporary.newFolder("usb")
        val record = File(usb, "rec1").apply { mkdir() }
        var roots = listOf(choice("", internal), choice("app-volume:ABCD-1234", usb))
        val storage = ManagedRecordingStorage { roots }
        assertTrue(storage.owns(record.path, "rec1"))
        assertFalse(storage.owns(record.path, "different"))
        assertFalse(storage.owns(File(temporary.newFolder(), "rec1").apply { mkdir() }.path, "rec1"))
        assertTrue(storage.sameRoot(record.path, usb.path))
        roots = roots.take(1)
        assertFalse(storage.owns(record.path, "rec1"))
        assertEquals(0L, storage.free(record.path))
        assertEquals(internal, storage.captureRoot("app-volume:ABCD-1234"))
        assertTrue(record.exists())
    }

    @Test fun `discovery spans managed roots hides interrupted copies and never deletes on recovery`() {
        val internal = temporary.newFolder("internal")
        val usb = temporary.newFolder("usb")
        val source = File(internal, "rec1").apply { mkdir(); File(this, "info.json").writeText("source") }
        val completeCopy = File(usb, "rec1").apply { mkdir(); File(this, "info.json").writeText("verified copy") }
        val partial = File(usb, ".moving-rec1-unfinished").apply { mkdir(); File(this, "partial.ts").writeText("partial") }
        val storage = ManagedRecordingStorage { listOf(choice("", internal), choice("app-volume:ABCD-1234", usb)) }
        assertEquals(setOf(source.path, completeCopy.path), storage.directories().toSet())
        assertTrue(source.exists()); assertTrue(completeCopy.exists()); assertTrue(partial.exists())
    }

    @Test fun `linked roots and same-root linked recording aliases never gain ownership`() {
        val real = temporary.newFolder("real")
        val recording = File(real, "rec1").apply { mkdir(); File(this, "keep").writeText("keep") }
        val linkedRoot = File(temporary.root, "root-link")
        Files.createSymbolicLink(linkedRoot.toPath(), real.toPath())
        val badRoot = ManagedRecordingStorage { listOf(choice("", linkedRoot)) }
        assertFalse(badRoot.owns(File(linkedRoot, "rec1").path, "rec1"))
        try { badRoot.captureRoot(""); fail("Linked root accepted") } catch (_: IllegalStateException) { }
        try { badRoot.target(""); fail("Linked root accepted as move target") } catch (_: IllegalStateException) { }
        val alias = File(real, "alias")
        Files.createSymbolicLink(alias.toPath(), recording.toPath())
        val storage = ManagedRecordingStorage { listOf(choice("", real)) }
        assertFalse(storage.owns(alias.path, "alias"))
        assertEquals(listOf(recording.path), storage.directories())
        assertEquals("keep", File(recording, "keep").readText())
    }

    @Test fun `Android-style aliased parent paths retain exact registered child ownership`() {
        val parent = temporary.newFolder("physical")
        val realRoot = File(parent, "recordings").apply { mkdir() }
        val child = File(realRoot, "rec1").apply { mkdir() }
        val aliasParent = File(temporary.root, "parent-alias")
        Files.createSymbolicLink(aliasParent.toPath(), parent.toPath())
        val registered = File(aliasParent, "recordings")
        val storage = ManagedRecordingStorage { listOf(choice("", registered)) }
        assertTrue(storage.owns(File(registered, "rec1").path, "rec1"))
        assertEquals(registered, storage.target(""))
        assertTrue(child.exists())
    }

    private fun choice(id: String, root: File) = RecordingStorageChoice(id, id, root.path, Long.MAX_VALUE)
}
