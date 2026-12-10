package com.nuvio.app.features.livetv.record.documents

import android.app.Application
import android.content.ContentResolver
import android.content.UriPermission
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.system.StructStatVfs
import io.mockk.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileDescriptor
import java.util.IdentityHashMap
import kotlin.test.*

/** Actual gateway/descriptor/proof logic; controlled resolver + POSIX facade expose distinct
 * read and read-write views. Real provider/fsync/capture acceptance remains the native test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingDocumentFdViewTest {
    private val authority = "local.documents"
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, "picked")
    private val root = RecordingDocumentRoot("document-tree:11111111-1111-4111-8111-111111111111",
        tree.toString(), authority, "picked", "namespace", "marker",
        "22222222-2222-4222-8222-222222222222", 1, "Selected folder", 10L)
    private val resolver = mockk<ContentResolver>()
    private val proof = RecordingDocumentProof(resolver, { it == authority })
    private val gateway get() = proof.gateway(root)
    private var writeGrant = true
    private var supportsWrite = true
    private var regular = true
    private var refuseRw = false
    private var current = true
    private val lease = RecordingDocumentIoLease { current }
    private val modes = mutableListOf<String>()
    private val records = mutableMapOf<String, ByteArray>()
    private data class Opened(val id: String, val mode: String, var closed: Boolean = false)
    private val opened = IdentityHashMap<FileDescriptor, Opened>()
    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    private val free = 1024L * 1024 * 1024

    @Before fun setup() {
        records["marker"] = proof.namespaceMarker(root.id, root.ownerNonce)
        records["media"] = ByteArray(0)
        val permission = mockk<UriPermission>()
        every { permission.uri } returns tree
        every { permission.isReadPermission } returns true
        every { permission.isWritePermission } answers { writeGrant }
        every { resolver.persistedUriPermissions } returns listOf(permission)
        every { resolver.query(any<Uri>(), any<Array<String>>(), null, null, null, any<CancellationSignal>()) } answers {
            rows(firstArg())
        }
        every { resolver.query(any<Uri>(), any<Array<String>>(), any<Bundle>(), any<CancellationSignal>()) } answers {
            rows(firstArg())
        }
        every { resolver.openFileDescriptor(any(), any(), any()) } answers {
            val mode = secondArg<String>()
            modes += mode
            if (mode == "rw" && refuseRw) throw SecurityException("write grant changed")
            val fd = FileDescriptor()
            val item = Opened(DocumentsContract.getDocumentId(firstArg()), mode)
            opened[fd] = item
            mockk<ParcelFileDescriptor>().also { parcel ->
                every { parcel.fileDescriptor } returns fd
                every { parcel.close() } answers { item.closed = true }
            }
        }
        mockkStatic(Os::class)
        every { Os.fstat(any()) } answers {
            val item = opened.getValue(firstArg())
            check(!item.closed)
            // A deliberately different r view reproduces the native mismatch without
            // treating either its device or inode as an accepted alias.
            StructStat(if (item.mode == "rw") 10L else 20L,
                if (item.mode == "rw") 100L else 200L,
                if (regular) OsConstants.S_IFREG else OsConstants.S_IFIFO,
                1L, 0, 0, 0L, records.getValue(item.id).size.toLong(), 0L, 0L, 0L, 4096L, 1L)
        }
        every { Os.lseek(any(), any(), any()) } returns 0L
        every { Os.fstatvfs(any()) } returns StructStatVfs(4096L, 4096L, free / 4096, free / 4096,
            free / 4096, 100L, 100L, 100L, 1L, 0L, 255L)
        every { Os.pread(any(), any<ByteArray>(), any(), any(), any()) } answers {
            val item = opened.getValue(firstArg())
            check(!item.closed)
            val bytes = records.getValue(item.id)
            val at = arg<Long>(4).toInt()
            val count = minOf(arg<Int>(3), bytes.size - at)
            if (count == 0) -1 else {
                bytes.copyInto(arg(1), arg(2), at, at + count)
                count
            }
        }
        every { Os.pwrite(any(), any<ByteArray>(), any(), any(), any()) } answers {
            val item = opened.getValue(firstArg())
            check(!item.closed && item.mode == "rw")
            val at = arg<Long>(4).toInt()
            val count = arg<Int>(3)
            val bytes = records.getValue(item.id).copyOf(maxOf(records.getValue(item.id).size, at + count))
            arg<ByteArray>(1).copyInto(bytes, at, arg(2), arg<Int>(2) + count)
            records[item.id] = bytes
            count
        }
        every { Os.fsync(any()) } just Runs
        every { Os.ftruncate(any(), any()) } answers {
            val item = opened.getValue(firstArg())
            records[item.id] = records.getValue(item.id).copyOf(secondArg<Long>().toInt())
        }
    }

    @After fun cleanup() {
        lease.close()
        try { assertTrue(opened.values.all { it.closed }, "Every owned parcel retired") }
        finally { unmockkStatic(Os::class) }
    }

    private fun rows(uri: Uri): MatrixCursor {
        val id = DocumentsContract.getDocumentId(uri)
        val ids = if (uri.pathSegments.last() == "children") when (id) {
            "picked" -> listOf("namespace")
            "namespace" -> listOf("marker", "media")
            else -> emptyList()
        } else listOf(id)
        return MatrixCursor(columns).apply { ids.forEach { child ->
            val directory = child == "picked" || child == "namespace"
            addRow(arrayOf<Any>(child, child,
                if (directory) Document.MIME_TYPE_DIR else "application/octet-stream",
                if (directory) Document.FLAG_DIR_SUPPORTS_CREATE else if (supportsWrite) Document.FLAG_SUPPORTS_WRITE else 0,
                records[child]?.size?.toLong() ?: 0L, 0L))
        } }
    }

    @Test fun capacityChecksUseTheRegisteredReadWriteDeviceWithoutReadViewAliases() {
        assertEquals(free, proof.freeBytes(root, lease))
        assertTrue(modes.isNotEmpty())
        assertEquals(setOf("rw"), modes.toSet())
    }

    @Test fun aSealedWriteAndIndependentReadbackKeepTheExactSameIdentityAndBytes() {
        val bytes = ByteArray(8193) { (it % 251).toByte() }
        val written = RecordingDocumentBytes.writeNew(gateway, "namespace", "media", bytes, lease)
        assertEquals(RecordingDocumentFileIdentity(10, 100, bytes.size.toLong()), written)
        gateway.open("namespace", "media", false, lease, written).use { reader ->
            assertEquals(written, reader.identity())
            assertEquals(RecordingDocumentBytes.sha256(bytes), RecordingDocumentBytes.digest(reader, bytes.size.toLong(), lease))
        }
        assertContentEquals(bytes, RecordingDocumentBytes.read(gateway, "namespace", "media", lease))
        assertEquals(setOf("rw"), modes.toSet())
    }

    @Test fun losingWriteGrantRejectsEvenReadAndCapacityBeforeAnyDescriptorOpens() {
        writeGrant = false
        assertEquals(RecordingDocumentDenial.RECONNECT,
            assertFailsWith<RecordingDocumentException> { gateway.open("namespace", "media", false, lease) }.reason)
        assertEquals(RecordingDocumentDenial.RECONNECT,
            assertFailsWith<RecordingDocumentException> { proof.freeBytes(root, lease) }.reason)
        assertTrue(modes.isEmpty())
    }

    @Test fun aReadOnlyDocumentIsRejectedBeforeTheCanonicalHandleOpens() {
        supportsWrite = false
        assertEquals(RecordingDocumentDenial.READ_ONLY,
            assertFailsWith<RecordingDocumentException> { gateway.open("namespace", "media", false, lease) }.reason)
        assertTrue(modes.isEmpty())
    }

    @Test fun aRefusedReadWriteOpenNeverFallsBackToTheIncompatibleReadView() {
        refuseRw = true
        assertFailsWith<SecurityException> { gateway.open("namespace", "media", false, lease) }
        assertEquals(listOf("rw"), modes)
    }

    @Test fun readOnlyLogicalDescriptorsCannotWriteOrTruncateTheUnderlyingReadWriteHandle() {
        records["media"] = byteArrayOf(1, 2, 3)
        gateway.open("namespace", "media", false, lease).use { reader ->
            assertEquals(RecordingDocumentDenial.READ_ONLY,
                assertFailsWith<RecordingDocumentException> { reader.write(0, byteArrayOf(9), 0, 1) }.reason)
            assertEquals(RecordingDocumentDenial.READ_ONLY,
                assertFailsWith<RecordingDocumentException> { reader.truncate(0) }.reason)
        }
        assertContentEquals(byteArrayOf(1, 2, 3), records.getValue("media"))
        verify(exactly = 0) { Os.pwrite(any(), any<ByteArray>(), any(), any(), any()) }
        verify(exactly = 0) { Os.ftruncate(any(), any()) }
    }

    @Test fun canonicalModeStillRejectsAnUnexpectedDeviceOrInodeAndClosesFailedHandles() {
        for (expected in listOf(RecordingDocumentFileIdentity(20, 100, 0), RecordingDocumentFileIdentity(10, 200, 0))) {
            assertEquals(RecordingDocumentDenial.CHANGED,
                assertFailsWith<RecordingDocumentException> { gateway.open("namespace", "media", false, lease, expected) }.reason)
        }
        assertEquals(2, opened.size)
        assertTrue(opened.values.all { it.closed })
    }

    @Test fun regularFileAndSizeBoundsStillApplyToCanonicalReaders() {
        regular = false
        assertEquals(RecordingDocumentDenial.NOT_SEEKABLE,
            assertFailsWith<RecordingDocumentException> { gateway.open("namespace", "media", false, lease) }.reason)
        regular = true
        records["media"] = ByteArray(4097)
        assertEquals(RecordingDocumentDenial.NOT_SEEKABLE,
            assertFailsWith<RecordingDocumentException> { gateway.open("namespace", "media", false, lease, maximumBytes = 4096) }.reason)
    }

    @Test fun cancelingAnOwnedReadClosesItsParcelAndRejectsLaterReads() {
        records["media"] = byteArrayOf(1, 2, 3)
        val reader = gateway.open("namespace", "media", false, lease)
        lease.close()
        assertEquals(RecordingDocumentDenial.CHANGED,
            assertFailsWith<RecordingDocumentException> { reader.read(0, ByteArray(3), 0, 3) }.reason)
        assertTrue(opened.values.all { it.closed })
    }
}
