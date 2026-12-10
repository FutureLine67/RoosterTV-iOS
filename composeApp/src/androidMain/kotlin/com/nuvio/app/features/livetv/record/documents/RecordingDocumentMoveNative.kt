package com.nuvio.app.features.livetv.record.documents

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.nuvio.app.features.livetv.data.parseObject
import com.nuvio.app.features.livetv.record.LiveTvRecording
import com.nuvio.app.features.livetv.record.ManagedRecordingStorage
import com.nuvio.app.features.livetv.record.RecordingStatus
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** Only exact roots supplied by ManagedRecordingStorage. No document URI enters this leaf. */
internal class RecordingDocumentNativeSource(
    private val storage: ManagedRecordingStorage,
    private val recording: LiveTvRecording,
    private val lease: RecordingDocumentIoLease,
) : RecordingDocumentMoveSource {
    private val directory = File(recording.dir).absoluteFile
    private val root = checkNotNull(storage.rootOf(recording.dir)) { "Recording storage is unavailable" }
    private val rootProof = MoveNativeFiles.stamp(root, true)
    private val folderProof = MoveNativeFiles.stamp(directory, true)
    private val inventory: Map<String, MoveNativeStamp>
    override val location = recording.dir
    override val info: String
    override val files: List<RecordingDocumentMoveFile>
    private var content = emptyMap<String, String>()
    private val oldOwner: String?
    override val hashes: Map<String, String> get() = content

    init {
        check(recording.status == RecordingStatus.DONE && storage.owns(location, recording.id))
        check(recording.fileName.endsWith(".ts", true) || recording.fileName.endsWith(".mp4", true)) { "This recording layout cannot be moved to a custom folder" }
        inventory = MoveNativeFiles.inventory(directory)
        info = MoveNativeFiles.text(File(directory, "info.json"), lease)
        check(LiveTvRecording.fromJson(parseObject(info), location) == recording) { "Recording metadata changed" }
        oldOwner = inventory[OWNER]?.let { stamp ->
            check(stamp.bytes == 36L) { "Unrecognized prior Move marker" }
            MoveNativeFiles.text(File(directory, OWNER), lease).also { check(RecordingDocumentIds.nonce(it)) }
        }
        files = inventory.filterKeys { it != OWNER }.map { (name, stamp) ->
            val text = name == "info.json" || name.substringAfterLast('.', "").lowercase() in TEXT_TYPES
            if (text) check(stamp.bytes <= RecordingDocumentBytes.MAX_TEXT) { "Recording sidecar is too large" }
            RecordingDocumentMoveFile(name, stamp.bytes, media = !text)
        }
        check(files.any { it.name == recording.fileName && it.media && it.bytes > 0 }) { "Recording media is incomplete" }
        check(files.count { it.media } <= 16 && files.count { !it.media && it.name != "info.json" } <= 32)
    }

    private fun currentShape(): Boolean = runCatching {
        lease.check()
        storage.owns(location, recording.id) && storage.rootOf(location) == root &&
            MoveNativeFiles.stamp(root, true).identity == rootProof.identity && MoveNativeFiles.stamp(directory, true).identity == folderProof.identity &&
            MoveNativeFiles.inventory(directory) == inventory && MoveNativeFiles.text(File(directory, "info.json"), lease) == info &&
            (oldOwner == null || MoveNativeFiles.text(File(directory, OWNER), lease) == oldOwner) &&
            MoveNativeFiles.stamp(root, true).identity == rootProof.identity && MoveNativeFiles.stamp(directory, true).identity == folderProof.identity
    }.getOrDefault(false)

    override fun open(name: String): InputStream {
        check(files.any { it.name == name } && currentShape()) { "Recording files changed" }
        return MoveNativeFiles.input(File(directory, name), inventory.getValue(name), lease)
    }

    override fun verify(): Boolean = runCatching {
        if (!currentShape()) return@runCatching false
        val fresh = files.associate { file -> file.name to open(file.name).use { MoveNativeFiles.hash(it, file.bytes, lease) } }
        if (!currentShape()) return@runCatching false
        if (content.isEmpty()) { content = fresh; true } else content == fresh
    }.getOrDefault(false)

    override fun delete(beforeDelete: () -> Boolean): Boolean {
        if (!beforeDelete() || !verify()) return false
        val remaining = inventory.toMutableMap()
        // The recognized prior transaction marker is ownership data, never copied media.
        // Metadata remains last; a partial source deletion is never a fallback candidate.
        val ordered = files.filter { it.name != "info.json" }.map { it.name } +
            (if (oldOwner != null) listOf(OWNER) else emptyList()) + "info.json"
        for (name in ordered) {
            lease.check()
            fun ownedFolder() = storage.owns(location, recording.id) && storage.rootOf(location) == root &&
                MoveNativeFiles.stamp(root, true).identity == rootProof.identity &&
                MoveNativeFiles.stamp(directory, true).identity == folderProof.identity
            if (!ownedFolder() || MoveNativeFiles.inventory(directory) != remaining) return false
            val target = File(directory, name)
            val stamp = remaining.getValue(name)
            val expectedHash = if (name == OWNER) MoveNativeFiles.sha(checkNotNull(oldOwner).encodeToByteArray()) else content.getValue(name)
            val matches = MoveNativeFiles.input(target, stamp, lease).use { MoveNativeFiles.hash(it, stamp.bytes, lease) == expectedHash }
            if (!matches || !beforeDelete()) return false
            lease.check()
            if (!ownedFolder() || MoveNativeFiles.stamp(target, false) != stamp || !target.delete()) return false
            remaining.remove(name)
        }
        return beforeDelete() && storage.owns(location, recording.id) &&
            MoveNativeFiles.stamp(root, true).identity == rootProof.identity &&
            MoveNativeFiles.stamp(directory, true).identity == folderProof.identity &&
            MoveNativeFiles.inventory(directory).isEmpty() && directory.delete()
    }

    companion object { private const val OWNER = ".move-owner"; private val TEXT_TYPES = setOf("json", "edl", "srt", "vtt", "ass", "ssa", "txt", "nfo") }
}

/** Exclusive final namespace; no info.json exists until bounded metadata-last publication.
 * The caller holds the Move storage mutex, and ordinary discovery requires valid info.json. */
internal class RecordingDocumentNativeDestination(
    private val storage: ManagedRecordingStorage,
    private val destinationId: String,
    private val recording: LiveTvRecording,
    private val lease: RecordingDocumentIoLease,
    private val free: (File) -> Long = { it.usableSpace },
) : RecordingDocumentMoveDestination {
    private data class Created(val identity: String, val bytes: Long, val sha: String)
    private val root = storage.target(destinationId)
    private val rootProof = MoveNativeFiles.stamp(root, true)
    private val nonce = UUID.randomUUID().toString()
    private val directory = File(root, recording.id)
    private val ownerName = ".move-owner"
    private val created = mutableMapOf<String, Created>()
    private var folderIdentity = ""
    private var captured = emptyMap<String, MoveNativeStamp>()
    private var expectedInfo: String? = null
    private var expectedHashes = emptyMap<String, String>()
    private var metadataPublished = false
    override val location: String get() = directory.absolutePath

    init {
        check(RecordingDocumentIds.recording(recording.id))
        // mkdir is the exclusive reservation: a raced directory, file or dangling link
        // always makes it fail, without renaming over another namespace.
        check(!MoveNativeFiles.exists(directory) && directory.mkdir()) { "A recording already exists on the selected device" }
        try {
            check(storage.owns(directory.path, recording.id))
            folderIdentity = MoveNativeFiles.stamp(directory, true).identity
            writeCreated(ownerName, nonce.encodeToByteArray().inputStream(), nonce.length.toLong(), lease) { _, _ -> }
        } catch (failure: Throwable) {
            // Only this newly reserved inode and fully accounted creations may be removed.
            try { RecordingDocumentIoLease { true }.use { cleanup -> discardOwned(cleanup, setup = true) } }
            catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun namespace(cleanup: RecordingDocumentIoLease): Boolean = runCatching {
        cleanup.check()
        storage.rootOf(directory.path) == root && MoveNativeFiles.stamp(root, true).identity == rootProof.identity &&
            storage.owns(directory.path, recording.id) && MoveNativeFiles.stamp(directory, true).identity == folderIdentity
    }.getOrDefault(false)
    private fun owned(cleanup: RecordingDocumentIoLease): Boolean = namespace(cleanup) && runCatching {
        val marker = created[ownerName] ?: return@runCatching false
        MoveNativeFiles.stamp(File(directory, ownerName), false).identity == marker.identity &&
            MoveNativeFiles.text(File(directory, ownerName), cleanup) == nonce
    }.getOrDefault(false)

    /** Account only writes that actually returned. An unaccounted partial write is retained. */
    private fun writeCreated(name: String, input: InputStream, expected: Long, io: RecordingDocumentIoLease,
        progress: (Long, Long) -> Unit) {
        check(RecordingDocumentIds.child(name) && expected >= 0)
        val target = File(directory, name)
        MoveNativeFiles.output(target, io).use { output ->
            val identity = MoveNativeFiles.stamp(target, false).identity
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            created[name] = Created(identity, 0, MoveNativeFiles.sha(byteArrayOf()))
            try {
                val buffer = ByteArray(64 * 1024)
                var flushAt = 0L
                while (bytes < expected) {
                    io.check(); check(namespace(io))
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), expected - bytes).toInt())
                    check(count > 0) { "Recording ended while copying" }
                    output.stream.write(buffer, 0, count)
                    digest.update(buffer, 0, count); bytes += count; flushAt += count
                    if (flushAt >= 4L * 1024 * 1024) { check(free(root) >= RESERVE); output.sync(); flushAt = 0 }
                    progress(bytes, expected)
                }
                check(input.read() == -1)
                output.sync()
            } finally { created[name] = Created(identity, bytes, RecordingDocumentBytes.hex(digest.digest())) }
        }
    }

    override fun copy(source: RecordingDocumentMoveSource, progress: (Long, Long) -> Unit) {
        check(expectedInfo == null && !metadataPublished && owned(lease))
        check(source.files.size <= 49 && source.files.map { it.name }.distinct().size == source.files.size &&
            source.files.all { RecordingDocumentIds.child(it.name) && it.name != ownerName && it.bytes >= 0 })
        check(source.totalBytes > 0 && source.totalBytes <= Long.MAX_VALUE - RESERVE && free(root) >= source.totalBytes + RESERVE) { "Not enough space on the selected device" }
        val raw = source.info.encodeToByteArray()
        val infoFile = source.files.single { it.name == "info.json" && !it.media }
        check(raw.size <= RecordingDocumentBytes.MAX_TEXT && infoFile.bytes == raw.size.toLong() &&
            source.hashes.keys == source.files.map { it.name }.toSet() && source.hashes["info.json"] == MoveNativeFiles.sha(raw))
        // Verify cached metadata against the source stream, but do not create info.json yet.
        source.open("info.json").use { input ->
            var offset = 0
            val buffer = ByteArray(8192)
            while (offset < raw.size) {
                lease.check(); val count = input.read(buffer, 0, minOf(buffer.size, raw.size - offset)); check(count > 0)
                for (i in 0 until count) check(buffer[i] == raw[offset + i]); offset += count
            }
            check(input.read() == -1)
        }
        var copied = infoFile.bytes
        progress(copied, source.totalBytes)
        for (file in source.files.filter { it.name != "info.json" }) {
            lease.check(); check(owned(lease))
            val preceding = copied
            source.open(file.name).use { input -> writeCreated(file.name, input, file.bytes, lease) { bytes, _ ->
                progress(preceding + bytes, source.totalBytes)
            } }
            check(created.getValue(file.name).sha == source.hashes[file.name])
            copied += file.bytes
        }
        expectedInfo = source.info
        expectedHashes = source.hashes.toMap()
        captured = MoveNativeFiles.inventory(directory, setOf(ownerName))
        check(!MoveNativeFiles.exists(File(directory, "info.json")))
    }
    override fun verify(source: RecordingDocumentMoveSource): Boolean = runCatching {
        if (!fastProof() || expectedInfo != source.info || expectedHashes != source.hashes ||
            source.files.map { it.name }.toSet() != expectedHashes.keys) return@runCatching false
        source.files.all { file ->
            if (file.name == "info.json" && !metadataPublished) MoveNativeFiles.sha(checkNotNull(expectedInfo).encodeToByteArray()) == source.hashes[file.name]
            else MoveNativeFiles.input(File(directory, file.name), captured.getValue(file.name), lease).use {
                MoveNativeFiles.hash(it, file.bytes, lease) == source.hashes[file.name]
            }
        } && fastProof()
    }.getOrDefault(false)
    override fun fastProof(): Boolean = owned(lease) && runCatching {
        expectedInfo != null && captured == MoveNativeFiles.inventory(directory, setOf(ownerName)) &&
            if (metadataPublished) MoveNativeFiles.text(File(directory, "info.json"), lease) == expectedInfo
            else !MoveNativeFiles.exists(File(directory, "info.json"))
    }.getOrDefault(false)
    override fun publish(): Boolean {
        check(!metadataPublished && fastProof())
        val bytes = checkNotNull(expectedInfo).encodeToByteArray()
        check(MoveNativeFiles.sha(bytes) == expectedHashes["info.json"])
        bytes.inputStream().use { writeCreated("info.json", it, bytes.size.toLong(), lease) { _, _ -> } }
        val stamp = MoveNativeFiles.stamp(File(directory, "info.json"), false)
        check(stamp.identity == created.getValue("info.json").identity && MoveNativeFiles.text(File(directory, "info.json"), lease) == expectedInfo)
        captured = captured + ("info.json" to stamp)
        metadataPublished = true
        check(fastProof()) { "Copied recording changed during publication" }
        return true
    }
    override fun discard(cleanupLease: RecordingDocumentIoLease) { discardOwned(cleanupLease, setup = false) }
    private fun discardOwned(cleanup: RecordingDocumentIoLease, setup: Boolean) {
        if (!namespace(cleanup) || (!setup && !owned(cleanup))) return
        val all = runCatching { MoveNativeFiles.inventory(directory) }.getOrNull() ?: return
        if (all.keys != created.keys) return
        // This is only a private UNACCEPTED candidate. Exact IDs/known lengths and the
        // complete flat inventory bound cleanup without a multi-GB NonCancellable rehash.
        // Token/info are small content proofs; full media hashes belong to acceptance/delete.
        for ((name, stamp) in all) {
            val proof = created[name] ?: return
            if (stamp.identity != proof.identity || stamp.bytes != proof.bytes) return
            if (name == ownerName || name == "info.json") {
                if (stamp.bytes > RecordingDocumentBytes.MAX_TEXT ||
                    runCatching { MoveNativeFiles.input(File(directory, name), stamp, cleanup).use { MoveNativeFiles.hash(it, proof.bytes, cleanup) } }.getOrNull() != proof.sha) return
            }
        }
        val remaining = all.toMutableMap()
        for (name in all.keys.filter { it != ownerName } + all.keys.filter { it == ownerName }) {
            cleanup.check(); if (!namespace(cleanup) || MoveNativeFiles.inventory(directory) != remaining) return
            val file = File(directory, name)
            if (MoveNativeFiles.stamp(file, false) != remaining[name] || !file.delete()) return
            remaining.remove(name)
        }
        if (namespace(cleanup) && MoveNativeFiles.inventory(directory).isEmpty()) directory.delete()
    }
    companion object { private const val RESERVE = 500L * 1024 * 1024 }
}

internal data class MoveNativeStamp(val identity: String, val bytes: Long, val modified: Long)

/** No-follow file IO, small flat inventories, measured lengths and streamed hashes. */
internal object MoveNativeFiles {
    private val android get() = System.getProperty("java.vm.name").orEmpty().equals("Dalvik", true)
    // Os is used on Android API24+; only the lazily loaded JVM branch reaches NIO here.
    @android.annotation.SuppressLint("NewApi")
    fun stamp(file: File, directory: Boolean): MoveNativeStamp = if (android) {
        val value = Os.lstat(file.absolutePath)
        check(!OsConstants.S_ISLNK(value.st_mode) && if (directory) OsConstants.S_ISDIR(value.st_mode) else OsConstants.S_ISREG(value.st_mode))
        MoveNativeStamp("${value.st_dev}:${value.st_ino}", value.st_size, value.st_mtime)
    } else MoveNativeIo26.stamp(file, directory)

    @android.annotation.SuppressLint("NewApi")
    fun exists(file: File): Boolean = if (android) {
        try { Os.lstat(file.absolutePath); true }
        catch (missing: android.system.ErrnoException) { if (missing.errno == OsConstants.ENOENT) false else throw missing }
    } else MoveNativeIo26.exists(file)
    fun sha(bytes: ByteArray): String = RecordingDocumentBytes.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    @android.annotation.SuppressLint("NewApi")
    fun inventory(directory: File, excluded: Set<String> = emptySet()): Map<String, MoveNativeStamp> {
        stamp(directory, true)
        val entries = if (android && Build.VERSION.SDK_INT < 26) checkNotNull(directory.listFiles()).toList() else MoveNativeIo26.entries(directory)
        check(entries.size <= 50) { "Recording contains too many files" }
        return entries.filterNot { it.name in excluded }.associate { file ->
            check(RecordingDocumentIds.child(file.name)) { "Unsupported recording filename" }
            file.name to stamp(file, false)
        }
    }
    @android.annotation.SuppressLint("NewApi")
    fun input(file: File, expected: MoveNativeStamp, lease: RecordingDocumentIoLease): InputStream {
        lease.check(); check(stamp(file, false) == expected) { "Recording file changed" }
        val input = if (android) {
            val owner = ownedDescriptor(file, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, expected)
            try { ParcelFileDescriptor.AutoCloseInputStream(owner) }
            catch (error: Throwable) { runCatching { owner.close() }.onFailure(error::addSuppressed); throw error }
        } else MoveNativeIo26.input(file)
        try { lease.own(input); check(stamp(file, false) == expected) }
        catch (error: Throwable) { lease.release(input); runCatching { input.close() }.onFailure(error::addSuppressed); throw error }
        return object : InputStream() {
            override fun read() = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int { lease.check(); return input.read(buffer, offset, minOf(length, 64 * 1024)) }
            override fun close() { lease.release(input); input.close() }
        }
    }
    internal class Output(val stream: OutputStream, private val flush: () -> Unit, private val lease: RecordingDocumentIoLease) : Closeable {
        fun sync() { lease.check(); flush() }
        override fun close() { lease.release(stream); stream.close() }
    }
    @android.annotation.SuppressLint("NewApi")
    fun output(file: File, lease: RecordingDocumentIoLease): Output {
        lease.check()
        val (stream, sync) = if (android) {
            val owner = ownedDescriptor(file, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW)
            val output = try { ParcelFileDescriptor.AutoCloseOutputStream(owner) }
            catch (error: Throwable) { runCatching { owner.close() }.onFailure(error::addSuppressed); throw error }
            output to { owner.fileDescriptor.sync() }
        } else MoveNativeIo26.output(file)
        try { lease.own(stream) } catch (error: Throwable) { runCatching { stream.close() }.onFailure(error::addSuppressed); throw error }
        return Output(stream, sync, lease)
    }
    // Android's descriptor stream constructors do not own the raw Os descriptor.
    // Transfer a duplicate to AutoClose*Stream and retire the original on every path.
    private fun ownedDescriptor(file: File, flags: Int, expected: MoveNativeStamp? = null): ParcelFileDescriptor {
        val raw = Os.open(file.absolutePath, flags, 384)
        var owner: ParcelFileDescriptor? = null
        var failure: Throwable? = null
        try {
            if (expected != null) {
                val actual = Os.fstat(raw)
                check(OsConstants.S_ISREG(actual.st_mode) && "${actual.st_dev}:${actual.st_ino}" == expected.identity && actual.st_size == expected.bytes)
            }
            return ParcelFileDescriptor.dup(raw).also { owner = it }
        } catch (error: Throwable) { failure = error; throw error }
        finally {
            try { Os.close(raw) }
            catch (error: Throwable) {
                runCatching { owner?.close() }.onFailure(error::addSuppressed)
                failure?.let { it.addSuppressed(error) } ?: throw error
            }
        }
    }
    fun text(file: File, lease: RecordingDocumentIoLease): String {
        val proof = stamp(file, false)
        check(proof.bytes in 0..RecordingDocumentBytes.MAX_TEXT.toLong())
        val bytes = input(file, proof, lease).use { input ->
            val output = java.io.ByteArrayOutputStream(proof.bytes.toInt())
            val buffer = ByteArray(8192)
            while (true) { val n = input.read(buffer); if (n < 0) break; check(output.size() + n <= RecordingDocumentBytes.MAX_TEXT); output.write(buffer, 0, n) }
            output.toByteArray()
        }
        check(bytes.size.toLong() == proof.bytes && stamp(file, false) == proof)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }
    fun hash(input: InputStream, expected: Long, lease: RecordingDocumentIoLease): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) { lease.check(); val n = input.read(buffer); if (n < 0) break; bytes += n; check(bytes <= expected); digest.update(buffer, 0, n) }
        check(bytes == expected)
        return RecordingDocumentBytes.hex(digest.digest())
    }
}

@androidx.annotation.RequiresApi(26)
private object MoveNativeIo26 {
    fun exists(file: File) = java.nio.file.Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    fun stamp(file: File, directory: Boolean): MoveNativeStamp {
        val attributes = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        check(!attributes.isSymbolicLink && if (directory) attributes.isDirectory else attributes.isRegularFile)
        return MoveNativeStamp(checkNotNull(attributes.fileKey()).toString(), attributes.size(), attributes.lastModifiedTime().toMillis())
    }
    fun entries(dir: File): List<File> = java.nio.file.Files.newDirectoryStream(dir.toPath()).use { stream ->
        buildList { for (path in stream) { check(size < 50); add(path.toFile()) } }
    }
    fun input(file: File): InputStream {
        val channel = java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        try { return java.nio.channels.Channels.newInputStream(channel) } catch (error: Throwable) { channel.close(); throw error }
    }
    fun output(file: File): Pair<OutputStream, () -> Unit> {
        val channel = java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        try { return java.nio.channels.Channels.newOutputStream(channel) to { channel.force(true) } }
        catch (error: Throwable) { channel.close(); throw error }
    }
}
