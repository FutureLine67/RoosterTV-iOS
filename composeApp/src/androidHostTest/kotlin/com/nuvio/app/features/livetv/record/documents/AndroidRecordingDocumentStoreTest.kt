package com.nuvio.app.features.livetv.record.documents

import android.app.Application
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

/** Actual temporary files + Android AtomicFile under SDK34; not native fsync/provider proof. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidRecordingDocumentStoreTest {
    private lateinit var fixture: File
    private lateinit var files: File
    private lateinit var store: AndroidRecordingDocumentStore
    private fun encoded(label: String) = RecordingDocumentStateCodec.encode(RecordingDocumentState(roots = listOf(
        RecordingDocumentRoot("document-tree:11111111-1111-4111-8111-111111111111", "content://local.documents/tree/picked", "local.documents",
            "picked", "namespace", "marker", "22222222-2222-4222-8222-222222222222", 1, label, 10))))
    private val before get() = encoded("Before")
    private val after get() = encoded("After")
    private fun target() = File(files, "livetv/recording-documents/state.v1.json")
    private fun companion(suffix: String) = File(target().path + suffix)
    @Before fun setup() {
        fixture = Files.createTempDirectory("nuvio-doc-store-").toFile()
        files = File(fixture, "files").apply { check(mkdir()) }
        store = AndroidRecordingDocumentStore(files)
    }
    @After fun cleanup() {
        // No FOLLOW_LINKS: a linked candidate/root never grants authority over its target.
        Files.walk(fixture.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }

    @Test fun exactAcknowledgedWritesRemainReadableAcrossIndependentStoreInstances() {
        assertEquals(RecordingDocumentStoredState.Absent, store.read())
        assertTrue(store.compareAndWrite(null, before) { true })
        assertEquals(RecordingDocumentStoredState.Present(before), AndroidRecordingDocumentStore(files).read())
        assertTrue(AndroidRecordingDocumentStore(files).compareAndWrite(before, after) { true })
        assertEquals(RecordingDocumentStoredState.Present(after), store.read())
        assertFalse(companion(".new").exists()); assertFalse(companion(".bak").exists())
    }
    @Test fun staleOrWhitespaceDifferentExpectedBytesCannotOverwriteAnotherAcknowledgedWriter() {
        assertTrue(store.compareAndWrite(null, before) { true })
        assertFalse(store.compareAndWrite("$before ", after) { true })
        assertTrue(AndroidRecordingDocumentStore(files).compareAndWrite(before, after) { true })
        assertFalse(store.compareAndWrite(before, encoded("Lost update")) { true })
        assertEquals(after, target().readText())
    }
    @Test fun backupRecoveryReadsTheLastCommittedBytesBeforeAnySubsequentCas() {
        assertTrue(store.compareAndWrite(null, before) { true })
        Files.move(target().toPath(), companion(".bak").toPath())
        target().writeText("interrupted new bytes")
        assertEquals(RecordingDocumentStoredState.Present(before), store.read())
        assertTrue(store.compareAndWrite(before, after) { true })
        assertEquals(after, target().readText())
    }
    @Test fun interruptedNewFileCannotBecomeTheCommittedRegistry() {
        assertTrue(store.compareAndWrite(null, before) { true })
        companion(".new").writeText(after.take(17))
        assertEquals(RecordingDocumentStoredState.Present(before), store.read())
        assertTrue(store.compareAndWrite(before, after) { true })
        assertEquals(RecordingDocumentStoredState.Present(after), store.read())
    }
    @Test fun invalidUtf8IsTypedUnreadableAndCannotBeReplacedAsAnAbsentRegistry() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val bytes = byteArrayOf(0xc3.toByte(), 0x28)
        target().writeBytes(bytes)
        assertEquals(RecordingDocumentStoredState.Unreadable, store.read())
        assertFalse(store.compareAndWrite(null, after) { true })
        assertContentEquals(bytes, target().readBytes())
    }
    @Test fun oversizeStateIsTypedUnreadableWithoutAdoptingOrTruncatingIt() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val bytes = ByteArray(RecordingDocumentStateCodec.MAX_BYTES + 1) { 'x'.code.toByte() }
        target().writeBytes(bytes)
        assertEquals(RecordingDocumentStoredState.Unreadable, store.read())
        assertFalse(store.compareAndWrite(null, after) { true })
        assertEquals(bytes.size.toLong(), target().length())
    }
    @Test fun actualCorruptFutureOrUnknownFieldStateNeverDefaultsOrPublishesThroughRegistry() {
        for (invalid in listOf("not JSON", "{\"version\":2}", "{\"version\":1,\"future\":true}")) {
            target().parentFile!!.mkdirs(); target().writeText(invalid)
            val registry = RecordingDocumentRegistry(AndroidRecordingDocumentStore(files))
            assertNull(registry.state()); assertNull(registry.cachedState())
            assertFalse(registry.mutateLatest({ true }, { true }) { RecordingDocumentState() })
            assertEquals(invalid, target().readText())
        }
    }
    @Test fun invalidNextStateCannotCreateOrReplaceAValidPrivateFile() {
        assertFalse(store.compareAndWrite(null, "not JSON") { true })
        assertFalse(target().exists())
        assertTrue(store.compareAndWrite(null, before) { true })
        assertFalse(store.compareAndWrite(before, "{\"version\":2}") { true })
        assertEquals(before, target().readText())
    }
    @Test fun linkedTargetBackupAndNewFileNeverRedirectReadWriteOrCleanup() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val other = File(fixture, "other-owner").apply { writeText("must keep") }
        for (suffix in listOf("", ".bak", ".new")) {
            val link = companion(suffix)
            Files.deleteIfExists(link.toPath()); Files.createSymbolicLink(link.toPath(), other.toPath())
            assertEquals(RecordingDocumentStoredState.Unreadable, store.read(), suffix)
            assertFalse(store.compareAndWrite(before, after) { true }, suffix)
            assertEquals("must keep", other.readText())
            Files.delete(link.toPath())
            if (suffix.isEmpty()) target().writeText(before)
        }
        assertEquals(before, target().readText())
    }
    @Test fun linkedAppRootOrAncestorsCannotBeAdoptedAsPrivateState() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val alias = File(fixture, "linked-files")
        Files.createSymbolicLink(alias.toPath(), files.toPath())
        assertEquals(RecordingDocumentStoredState.Unreadable, AndroidRecordingDocumentStore(alias).read())
        assertFalse(AndroidRecordingDocumentStore(alias).compareAndWrite(before, after) { true })
        for (relative in listOf("livetv/recording-documents", "livetv")) {
            val original = File(files, relative)
            val retired = File(fixture, "retired-${original.name}")
            Files.move(original.toPath(), retired.toPath()); Files.createSymbolicLink(original.toPath(), retired.toPath())
            assertEquals(RecordingDocumentStoredState.Unreadable, store.read())
            assertFalse(store.compareAndWrite(before, after) { true })
            Files.delete(original.toPath()); Files.move(retired.toPath(), original.toPath())
        }
        assertEquals(before, target().readText())
    }
    @Test fun revocationWhileNewBytesAreFlushedKeepsPreviousCommittedState() {
        assertTrue(store.compareAndWrite(null, before) { true })
        var sawUncommitted = false
        assertFalse(store.compareAndWrite(before, after) {
            if (companion(".new").exists()) { sawUncommitted = true; false } else true
        })
        assertTrue(sawUncommitted); assertEquals(RecordingDocumentStoredState.Present(before), store.read())
    }
    @Test fun postRenameRevocationRollsBackOnlyItsNewBytesToThePreviousCommittedState() {
        assertTrue(store.compareAndWrite(null, before) { true })
        var sawPublished = false
        assertFalse(store.compareAndWrite(before, after) {
            if (target().isFile && !companion(".new").exists() && target().readText() == after) { sawPublished = true; false } else true
        })
        assertTrue(sawPublished); assertEquals(RecordingDocumentStoredState.Present(before), store.read())
    }
    @Test fun postRenameRevocationOfTheFirstWriteRestoresActualAbsence() {
        var sawPublished = false
        assertFalse(store.compareAndWrite(null, after) {
            if (target().isFile && !companion(".new").exists() && target().readText() == after) { sawPublished = true; false } else true
        })
        assertTrue(sawPublished); assertEquals(RecordingDocumentStoredState.Absent, store.read())
    }
    @Test fun rollbackCannotClobberAThirdWritersDifferentVisibleBytes() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val other = encoded("Different owner")
        var replaced = false
        assertFalse(store.compareAndWrite(before, after) {
            if (target().isFile && !companion(".new").exists() && target().readText() == after) {
                replaced = true; target().writeText(other); false
            } else true
        })
        assertTrue(replaced); assertEquals(other, target().readText())
    }
    @Test fun replacementBetweenPriorReadAndAdmissionCannotEstablishANewWriteAuthority() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val directory = target().parentFile!!
        val retired = File(fixture, "prior-directory")
        val foreign = encoded("Foreign replacement")
        var replaced = false
        assertFalse(store.compareAndWrite(before, after) {
            if (!replaced) {
                replaced = true; Files.move(directory.toPath(), retired.toPath())
                check(directory.mkdir()); target().writeText(foreign)
            }
            true
        })
        assertTrue(replaced); assertEquals(foreign, target().readText())
        assertEquals(before, File(retired, "state.v1.json").readText())
    }
    @Test fun replacementAfterRenameLosesRollbackAuthorityOverTheNewDirectory() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val directory = target().parentFile!!
        val retired = File(fixture, "published-directory")
        val foreign = encoded("Foreign replacement")
        var replaced = false
        assertFalse(store.compareAndWrite(before, after) {
            if (!replaced && target().isFile && !companion(".new").exists() && target().readText() == after) {
                replaced = true; Files.move(directory.toPath(), retired.toPath())
                check(directory.mkdir()); target().writeText(foreign)
                false
            } else true
        })
        assertTrue(replaced); assertEquals(foreign, target().readText())
        assertEquals(after, File(retired, "state.v1.json").readText())
    }
    @Test fun rawFileReplacementAfterPriorReadCannotPassExpectedByteCasUnderTheSameDirectory() {
        assertTrue(store.compareAndWrite(null, before) { true })
        val foreign = encoded("Concurrent raw replacement")
        var replaced = false
        assertFalse(store.compareAndWrite(before, after) {
            if (!replaced) { replaced = true; target().writeText(foreign) }
            true
        })
        assertTrue(replaced); assertEquals(foreign, target().readText())
    }

}
