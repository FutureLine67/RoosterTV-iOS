package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.data.LiveTvAtomicSmallFile
import com.nuvio.app.features.livetv.data.LiveTvDirs
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Comparator
import kotlin.test.*

/** Real owned-file IO and AtomicFile recovery; no app/provider/device work. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveTvAtomicSmallFileTest {
    private lateinit var root: File
    private lateinit var store: LiveTvAtomicSmallFile
    private val name = "calendar_phone_plans_v1.json"
    private fun target() = File(root, "livetv/state/$name")
    @Before fun setup() { root = Files.createTempDirectory("nuvio-plans-").toFile(); store = LiveTvAtomicSmallFile(root) }
    @After fun cleanup() {
        // Files.walk does not follow symbolic links; every deletion stays under this test root.
        Files.walk(root.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }

    @Test fun acknowledgesOnlyExactBoundedPrivateWritesAndReads() {
        assertFalse(store.write("calendar", name, "wrong dir") { true })
        assertFalse(store.write(LiveTvDirs.STATE, "../elsewhere", "wrong name") { true })
        assertTrue(store.write(LiveTvDirs.STATE, name, "before ☃") { true })
        assertEquals("before ☃", store.read(LiveTvDirs.STATE, name, 1024))
        assertNull(store.read(LiveTvDirs.STATE, name, 2))
        assertFalse(store.write(LiveTvDirs.STATE, name, "x".repeat(4 * 1024 * 1024 + 1)) { true })
        assertEquals("before ☃", store.read(LiveTvDirs.STATE, name, 1024))
    }

    @Test fun cancellationAfterFlushKeepsPreviousCommittedValue() {
        assertTrue(store.write(LiveTvDirs.STATE, name, "before") { true })
        var checks = 0
        assertFalse(store.write(LiveTvDirs.STATE, name, "after") { ++checks < 2 })
        assertEquals(2, checks)
        assertEquals("before", store.read(LiveTvDirs.STATE, name, 1024))
    }

    @Test fun backupRecoveryReadsLastCommittedValueBeforeAnyNewWrite() {
        assertTrue(store.write(LiveTvDirs.STATE, name, "committed") { true })
        val backup = File(target().path + ".bak")
        Files.move(target().toPath(), backup.toPath())
        target().writeText("interrupted")
        assertEquals("committed", store.read(LiveTvDirs.STATE, name, 1024))
        assertTrue(store.write(LiveTvDirs.STATE, name, "next") { true })
        assertEquals("next", store.read(LiveTvDirs.STATE, name, 1024))
    }

    @Test fun directoryReplacementDuringCommitLosesPublicationAndCleanupAuthority() {
        assertTrue(store.write(LiveTvDirs.STATE, name, "before") { true })
        val directory = target().parentFile!!
        val retired = File(directory.parentFile, "retired")
        var checks = 0
        assertFalse(store.write(LiveTvDirs.STATE, name, "after") {
            if (++checks == 1) {
                Files.move(directory.toPath(), retired.toPath())
                check(directory.mkdir())
                File(directory, name).writeText("different owner")
            }
            true
        })
        assertEquals("different owner", target().readText())
        assertTrue(File(retired, name).exists() || File(retired, "$name.bak").exists())
    }

    @Test fun targetAndAtomicCompanionSymlinksCannotRedirectReadsWritesOrCleanup() {
        assertTrue(store.write(LiveTvDirs.STATE, name, "before") { true })
        val elsewhere = File(root, "other").apply { writeText("other owner") }
        Files.delete(target().toPath())
        Files.createSymbolicLink(target().toPath(), elsewhere.toPath())
        assertNull(store.read(LiveTvDirs.STATE, name, 1024))
        assertFalse(store.write(LiveTvDirs.STATE, name, "after") { true })
        assertEquals("other owner", elsewhere.readText())
        Files.delete(target().toPath())
        target().writeText("before")
        val companion = File(target().path + ".new")
        Files.createSymbolicLink(companion.toPath(), elsewhere.toPath())
        assertFalse(store.write(LiveTvDirs.STATE, name, "after") { true })
        assertEquals("before", target().readText()); assertEquals("other owner", elsewhere.readText())
    }

    @Test fun invalidUtf8IsNotAcknowledgedAsValidState() {
        assertTrue(store.write(LiveTvDirs.STATE, name, "before") { true })
        target().writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        assertNull(store.read(LiveTvDirs.STATE, name, 1024))
    }
}
