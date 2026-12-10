package com.nuvio.app.features.livetv.record.documents

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal data class RecordingDocumentNode(val id: String, val name: String, val mime: String, val flags: Int,
    val bytes: Long?, val modifiedMs: Long?) {
    val directory: Boolean get() = mime == Document.MIME_TYPE_DIR
}

/** One resolver/descriptor owner. Cancellation closes resources; it never deletes documents. */
internal class RecordingDocumentIoLease(private val current: () -> Boolean) : Closeable {
    private val closed = AtomicBoolean(false)
    val cancellation = CancellationSignal()
    private val descriptors = ConcurrentHashMap.newKeySet<Closeable>()
    fun check() {
        if (closed.get() || !current() || cancellation.isCanceled) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
    }
    fun own(descriptor: Closeable) {
        check(); descriptors += descriptor
        try { check() } catch (error: Exception) { descriptors -= descriptor; runCatching { descriptor.close() }; throw error }
    }
    fun release(descriptor: Closeable) { descriptors -= descriptor }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancellation.cancel()
        descriptors.toList().forEach { runCatching { it.close() } }
        descriptors.clear()
    }
}

internal data class RecordingDocumentFileIdentity(val device: Long, val inode: Long, val bytes: Long)

/** A regular local file descriptor. Positioned IO preserves the media byte stream exactly. */
internal class RecordingDocumentDescriptor(private val parcel: ParcelFileDescriptor,
    private val lease: RecordingDocumentIoLease, private val maximumBytes: Long,
    private val expected: RecordingDocumentFileIdentity?, private val writable: Boolean) : Closeable {
    private val closed = AtomicBoolean(false)
    init {
        lease.own(this)
        try { identity() } catch (error: Exception) { lease.release(this); throw error }
    }
    fun identity(): RecordingDocumentFileIdentity {
        lease.check()
        if (closed.get()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val stat = Os.fstat(parcel.fileDescriptor)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size < 0 || stat.st_size > maximumBytes || stat.st_ino <= 0)
            throw RecordingDocumentException(RecordingDocumentDenial.NOT_SEEKABLE)
        Os.lseek(parcel.fileDescriptor, 0, OsConstants.SEEK_CUR)
        if (expected != null && (stat.st_dev != expected.device || stat.st_ino != expected.inode))
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return RecordingDocumentFileIdentity(stat.st_dev, stat.st_ino, stat.st_size)
    }
    fun freeBytes(): Long? = runCatching {
        identity()
        val fs = Os.fstatvfs(parcel.fileDescriptor)
        if (fs.f_bavail < 0 || fs.f_frsize <= 0 || fs.f_bavail > Long.MAX_VALUE / fs.f_frsize) null
        else fs.f_bavail * fs.f_frsize
    }.getOrNull()
    fun revision(): String {
        identity()
        val stat = Os.fstat(parcel.fileDescriptor)
        lease.check()
        return "${stat.st_dev}:${stat.st_ino}:${stat.st_size}:${stat.st_mtime}:${stat.st_ctime}"
    }
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        require(position >= 0 && offset >= 0 && count >= 0 && offset <= buffer.size - count && count <= 64 * 1024)
        val size = identity().bytes
        if (count == 0) return 0
        if (position >= size) return -1
        return Os.pread(parcel.fileDescriptor, buffer, offset, minOf(count.toLong(), size - position).toInt(), position)
    }
    fun write(position: Long, buffer: ByteArray, offset: Int, count: Int, committed: (Int) -> Unit = {}) {
        require(position >= 0 && offset >= 0 && count >= 0 && offset <= buffer.size - count && count <= 64 * 1024)
        require(position <= maximumBytes && count.toLong() <= maximumBytes - position)
        if (!writable) throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
        identity()
        var written = 0
        while (written < count) {
            lease.check()
            val n = Os.pwrite(parcel.fileDescriptor, buffer, offset + written, count - written, position + written)
            if (n <= 0) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
            committed(n)
            written += n
        }
        if (identity().bytes < position + count) throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
    }
    fun truncate(bytes: Long) {
        require(bytes in 0..maximumBytes)
        if (!writable) throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
        identity(); Os.ftruncate(parcel.fileDescriptor, bytes); identity()
    }
    fun sync() { identity(); Os.fsync(parcel.fileDescriptor); identity() }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lease.release(this)
        parcel.close()
    }
}

/** Returned document IDs and exact parent membership only: no display-name/prefix/path adoption. */
internal class AndroidRecordingDocuments(private val resolver: ContentResolver, treeUri: String,
    private val localProvider: (String) -> Boolean = { it == "com.android.externalstorage.documents" },
    private val temporaryGrant: ((Uri, Boolean) -> Boolean)? = null) {
    private val tree = Uri.parse(treeUri)
    val treeId: String
    val authority: String
    init {
        require(tree.scheme == "content" && tree.query == null && tree.fragment == null && DocumentsContract.isTreeUri(tree))
        authority = requireNotNull(tree.authority)
        treeId = DocumentsContract.getTreeDocumentId(tree)
        require(treeId.length in 1..4096 && authority.length in 1..256)
    }
    fun requireGrant(lease: RecordingDocumentIoLease, writable: Boolean = false) {
        lease.check()
        if (!localProvider(authority)) throw RecordingDocumentException(RecordingDocumentDenial.UNSUPPORTED_PROVIDER)
        if (resolver.persistedUriPermissions.none { RecordingTreeGrantGroups.same(it.uri, tree) && it.isReadPermission && (!writable || it.isWritePermission) } &&
            temporaryGrant?.invoke(tree, writable) != true)
            throw RecordingDocumentException(RecordingDocumentDenial.RECONNECT)
    }
    private fun uri(id: String): Uri {
        require(id.length in 1..4096)
        return DocumentsContract.buildDocumentUriUsingTree(tree, id)
    }
    private fun node(cursor: Cursor): RecordingDocumentNode {
        val id = cursor.getString(0).orEmpty()
        val name = cursor.getString(1).orEmpty()
        val mime = cursor.getString(2).orEmpty()
        if (id.length !in 1..4096 || name.length > 512 || mime.length > 256)
            throw RecordingDocumentException(RecordingDocumentDenial.INVALID_STATE)
        return RecordingDocumentNode(id, name, mime, cursor.getInt(3),
            if (cursor.isNull(4)) null else cursor.getLong(4).takeIf { it >= 0 },
            if (cursor.isNull(5)) null else cursor.getLong(5).takeIf { it >= 0 })
    }
    fun stat(id: String, lease: RecordingDocumentIoLease): RecordingDocumentNode {
        requireGrant(lease)
        val result = resolver.query(uri(id), COLUMNS, null, null, null, lease.cancellation)?.use { cursor ->
            if (!cursor.moveToFirst()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
            node(cursor).also { if (it.id != id || cursor.moveToNext()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED) }
        } ?: throw RecordingDocumentException(RecordingDocumentDenial.RECONNECT)
        lease.check()
        return result
    }
    fun children(parent: String, maximum: Int, lease: RecordingDocumentIoLease): List<RecordingDocumentNode> {
        require(maximum in 1..8192)
        requireGrant(lease)
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val cursor = if (Build.VERSION.SDK_INT >= 26) resolver.query(childUri, COLUMNS, Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, maximum + 1)
        }, lease.cancellation) else resolver.query(childUri, COLUMNS, null, null, null, lease.cancellation)
        val result: List<RecordingDocumentNode> = cursor?.use { rows: Cursor ->
            buildList<RecordingDocumentNode> {
                while (rows.moveToNext()) {
                    lease.check()
                    if (size >= maximum) throw RecordingDocumentException(RecordingDocumentDenial.TOO_LARGE)
                    add(node(rows))
                }
            }
        } ?: throw RecordingDocumentException(RecordingDocumentDenial.RECONNECT)
        if (result.map { it.id }.distinct().size != result.size) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        lease.check()
        return result
    }
    fun child(parent: String, id: String, maximum: Int, lease: RecordingDocumentIoLease): RecordingDocumentNode =
        children(parent, maximum, lease).singleOrNull { it.id == id }
            ?: throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)

    fun create(parent: String, name: String, directory: Boolean, lease: RecordingDocumentIoLease): RecordingDocumentNode {
        require(RecordingDocumentIds.child(name))
        requireGrant(lease, writable = true)
        val before = stat(parent, lease)
        if (!before.directory || before.flags and Document.FLAG_DIR_SUPPORTS_CREATE == 0)
            throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
        val existing = children(parent, 8192, lease).mapTo(HashSet()) { it.id }
        lease.check()
        val returned = DocumentsContract.createDocument(resolver, uri(parent),
            if (directory) Document.MIME_TYPE_DIR else "application/octet-stream", name)
            ?: throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        lease.check()
        if (returned.scheme != "content" || returned.authority != authority)
            throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        val id = DocumentsContract.getDocumentId(returned)
        if (id in existing || id == parent) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        return child(parent, id, 8192, lease).also {
            if (it.directory != directory) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        }
    }
    fun open(parent: String, id: String, writable: Boolean, lease: RecordingDocumentIoLease,
        expected: RecordingDocumentFileIdentity? = null,
        maximumBytes: Long = RecordingDocumentMedia.PART_BYTES): RecordingDocumentDescriptor {
        // Recording roots are registered with R+W. Keep every identity-bearing descriptor
        // on that same rw view: ExternalStorageProvider can expose a different FUSE device
        // through r, which cannot be compared with the identity sealed by the writer.
        // There is deliberately no r fallback or device/inode alias acceptance.
        requireGrant(lease, writable = true)
        val node = child(parent, id, 8192, lease)
        if (node.directory || node.flags and Document.FLAG_VIRTUAL_DOCUMENT != 0 || node.flags and Document.FLAG_SUPPORTS_WRITE == 0)
            throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
        lease.check()
        val parcel = resolver.openFileDescriptor(uri(id), "rw", lease.cancellation)
            ?: throw RecordingDocumentException(RecordingDocumentDenial.IO_FAILED)
        try { return RecordingDocumentDescriptor(parcel, lease, maximumBytes, expected, writable) }
        catch (error: Exception) { runCatching { parcel.close() }; throw error }
    }
    /** Callers must first prove their private registration/marker and full expected inventory. */
    fun delete(parent: String, id: String, lease: RecordingDocumentIoLease): Boolean {
        requireGrant(lease, writable = true)
        val node = child(parent, id, 8192, lease)
        if (node.flags and Document.FLAG_SUPPORTS_DELETE == 0) throw RecordingDocumentException(RecordingDocumentDenial.READ_ONLY)
        // Never ask a provider to recursively remove an inventory we have not proved.
        if (node.directory && children(id, 1, lease).isNotEmpty()) throw RecordingDocumentException(RecordingDocumentDenial.CHANGED)
        lease.check()
        return DocumentsContract.deleteDocument(resolver, uri(id)).also { lease.check() }
    }
    companion object {
        private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
