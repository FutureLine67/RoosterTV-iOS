package com.nuvio.app.features.livetv.record

import java.io.File
import java.nio.file.Files
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordingDirectoryOwnershipTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun onlyTheMatchingDirectOwnedDirectoryCanBeDeleted() {
        val root = temporary.newFolder("recordings")
        val local = File(root, "fixture").apply { mkdir() }
        val offline = temporary.newFolder("offline").resolve("fixture").apply { mkdir() }
        val nested = File(root, "other/fixture").apply { mkdirs() }
        assertTrue(recordingDirectoryOwnedBy(root, local.absolutePath, "fixture"))
        assertFalse(recordingDirectoryOwnedBy(root, offline.absolutePath, "fixture"))
        assertFalse(recordingDirectoryOwnedBy(root, nested.absolutePath, "fixture"))
        assertFalse(recordingDirectoryOwnedBy(root, local.absolutePath, "different-id"))
        assertFalse(recordingDirectoryOwnedBy(root, root.absolutePath, root.name))
        for (id in listOf("", ".", "..", "../fixture", "other/fixture", "other\\fixture"))
            assertFalse(recordingDirectoryOwnedBy(root, local.absolutePath, id))
        assertTrue(local.isDirectory && offline.isDirectory && nested.isDirectory)
    }

    @Test fun aRecordingSymlinkCannotAuthorizeDeletionOutsideOrOfAnotherOwnedRecording() {
        val root = temporary.newFolder("recordings")
        val original = temporary.newFolder("outside")
        val link = File(root, "fixture")
        val supported = runCatching { Files.createSymbolicLink(link.toPath(), original.toPath()); true }.getOrDefault(false)
        assumeTrue("The host must support creating symbolic links", supported)
        assertFalse(recordingDirectoryOwnedBy(root, link.absolutePath, "fixture"))
        assertTrue(original.isDirectory)
        val other = File(root, "other").apply { mkdir() }
        val sameRootLink = File(root, "another")
        Files.createSymbolicLink(sameRootLink.toPath(), other.toPath())
        assertFalse(recordingDirectoryOwnedBy(root, sameRootLink.absolutePath, "another"))
        assertTrue(recordingDirectoryOwnedBy(root, other.absolutePath, "other"))
        val linkedRoot = File(temporary.root, "root-link")
        Files.createSymbolicLink(linkedRoot.toPath(), root.toPath())
        assertFalse(recordingDirectoryOwnedBy(linkedRoot, File(linkedRoot, "other").absolutePath, "other"))
        assertFalse(recordingDirectoryOwnedBy(root, File(root, "other/../other").absolutePath, "other"))
        assertTrue(other.isDirectory && original.isDirectory)
    }
}
