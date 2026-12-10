package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.parseObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/** The original is never removed before a flushed, read-back-verified copy is published and
 * accepted by the recorder. Interrupted hidden copies are not recordings. No recovery path
 * removes a source; an interrupted publication can leave a second complete copy safely. */
internal class ManagedRecordingMove(
    private val storage: ManagedRecordingStorage,
    private val freeBytes: (File) -> Long = { it.usableSpace },
    private val deleteSource: (File) -> Boolean = { it.deleteRecursively() },
) {
    private data class Entry(val relative: String, val size: Long, val modified: Long)

    fun move(expected: LiveTvRecording, destinationId: String, current: () -> Boolean,
        progress: (Long, Long) -> Unit, publish: (String) -> Boolean): RecordingMoveResult {
        check(expected.status == RecordingStatus.DONE && storage.owns(expected.dir, expected.id)) { "Recording changed or its drive is unavailable" }
        val source = File(expected.dir).canonicalFile
        val targetRoot = storage.target(destinationId)
        check(source.parentFile != targetRoot.canonicalFile) { "Recording is already on that device" }
        val destination = File(targetRoot, expected.id)
        check(!destination.exists()) { "A copy of this recording already exists on the destination" }
        val token = UUID.randomUUID().toString()
        val temporary = File(targetRoot, ".moving-${expected.id}-$token")
        check(temporary.canonicalFile.parentFile == targetRoot.canonicalFile && temporary.mkdir() &&
            storage.owns(temporary.path, temporary.name)) { "Cannot create the recording move folder" }
        var committed = false
        var published = false
        try {
            File(temporary, OWNER).writeText(token)
            val info = readInfo(source)
            check(runCatching { LiveTvRecording.fromJson(parseObject(info), expected.dir) }.getOrNull() == expected) { "Recording metadata changed" }
            val entries = inventory(source)
            check(entries.any { it.relative == expected.fileName && it.size > 0 } && entries.any { it.relative == "info.json" }) { "Recording media is incomplete" }
            val total = entries.sumOf { it.size }
            check(freeBytes(targetRoot) >= total + MARGIN) { "Not enough space on the destination" }
            fun admitted() {
                check(current() && storage.owns(expected.dir, expected.id) && storage.target(destinationId) == targetRoot) {
                    "Move stopped; recording, profile, playback or storage changed"
                }
                check(freeBytes(targetRoot) >= MARGIN) { "Destination storage is low" }
            }
            var copied = 0L
            val contentHashes = HashMap<String, ByteArray>()
            val ordered = entries.filter { it.relative != "info.json" } + entries.filter { it.relative == "info.json" }
            ordered.forEach { entry ->
                admitted()
                val inputFile = File(source, entry.relative)
                val outputFile = File(temporary, entry.relative)
                check(outputFile.canonicalPath.startsWith(temporary.canonicalPath + File.separator))
                outputFile.parentFile?.mkdirs()
                val writtenHash = MessageDigest.getInstance("SHA-256")
                inputFile.inputStream().use { input -> FileOutputStream(outputFile).use { output ->
                    val bytes = ByteArray(64 * 1024)
                    var unsynced = 0L
                    while (true) {
                        admitted()
                        val count = input.read(bytes)
                        if (count < 0) break
                        output.write(bytes, 0, count)
                        writtenHash.update(bytes, 0, count)
                        copied += count; unsynced += count
                        if (unsynced >= 4 * 1024 * 1024) { output.fd.sync(); unsynced = 0 }
                        progress(copied, total)
                    }
                    output.fd.sync()
                } }
                val contentHash = writtenHash.digest()
                check(outputFile.length() == entry.size && MessageDigest.isEqual(contentHash, hash(outputFile, ::admitted))) {
                    "The copied recording could not be verified"
                }
                contentHashes[entry.relative] = contentHash
            }
            admitted()
            check(inventory(source) == entries && readInfo(source) == info) { "Recording files changed while moving" }
            check(!destination.exists()) { "A copy of this recording already exists on the destination" }
            check(temporary.renameTo(destination)) { "Could not publish the verified recording copy" }
            published = true
            // This callback rechecks the recorder's own identity under its existing lock.
            check(current() && publish(destination.path)) { "Recording changed before the move could be committed" }
            committed = true
            fun transactionCurrent(): Boolean = current() && storage.owns(expected.dir, expected.id) &&
                storage.owns(destination.path, expected.id) && storage.target(destinationId) == targetRoot &&
                File(destination, OWNER).let { unlinkedEntry(it, directory = false) && it.length() == token.length.toLong() && it.readText() == token }
            fun sameFiles(directory: File): Boolean = inventory(directory).map { it.relative to it.size } == entries.map { it.relative to it.size }
            // Recorder acceptance is an identity CAS, not a promise that a removable drive's
            // files stayed intact. Re-prove both copies after that callback before deleting.
            fun contentMatches(directory: File, valid: () -> Boolean): Boolean = entries.all { entry ->
                    fun stillCurrent() { check(valid()) { "Recording move permission changed" } }
                    val file = File(directory, entry.relative)
                    unlinkedEntry(file, directory = false) && MessageDigest.isEqual(contentHashes.getValue(entry.relative), hash(file, ::stillCurrent))
                }
            fun sourceCurrent() = current() && storage.owns(expected.dir, expected.id)
            val sourceIntact = runCatching { sourceCurrent() && inventory(source) == entries && readInfo(source) == info &&
                contentMatches(source, ::sourceCurrent) && inventory(source) == entries && readInfo(source) == info && sourceCurrent() }.getOrDefault(false)
            val destinationIntact = runCatching { transactionCurrent() && sameFiles(destination) && readInfo(destination) == info &&
                contentMatches(destination, ::transactionCurrent) && transactionCurrent() && sameFiles(destination) && readInfo(destination) == info }.getOrDefault(false)
            val canRemove = sourceIntact && destinationIntact && runCatching { transactionCurrent() && inventory(source) == entries &&
                sameFiles(destination) && readInfo(source) == info && readInfo(destination) == info && current() }.getOrDefault(false)
            val removed = canRemove && runCatching { deleteSource(source) }.getOrDefault(false)
            // Never select a source after deletion was attempted: it may have been partial.
            val restoreSource = !canRemove && sourceIntact && !destinationIntact && runCatching { current() &&
                storage.owns(expected.dir, expected.id) && inventory(source) == entries && readInfo(source) == info }.getOrDefault(false)
            runCatching { File(destination, OWNER).takeIf {
                unlinkedEntry(it, directory = false) && it.length() == token.length.toLong() && it.readText() == token
            }?.delete() }
            return RecordingMoveResult(destination.path, removed, restoreSource)
        } finally {
            // Only the directory created by this transaction is eligible for cleanup.
            val abandoned = if (published) destination else temporary
            if (!committed && storage.owns(abandoned.path, abandoned.name) && abandoned.canonicalFile.parentFile == targetRoot.canonicalFile &&
                (File(abandoned, OWNER).takeIf { it.isFile && it.length() == token.length.toLong() }?.readText() == token ||
                    (!published && abandoned == temporary && abandoned.listFiles().orEmpty().isEmpty()))) abandoned.deleteRecursively()
        }
    }

    private fun inventory(root: File): List<Entry> {
        val base = root.canonicalFile
        val result = ArrayList<Entry>()
        var directories = 0
        root.walkTopDown().onEnter { dir ->
            check(++directories <= 4096 && dir.relativeTo(root).path.count { it == File.separatorChar } < 8) { "The recording has too many nested folders" }
            check(dir.canonicalPath == base.path || dir.canonicalPath.startsWith(base.path + File.separator)) { "Linked recording directories cannot be moved" }
            check(unlinkedEntry(dir, directory = true)) { "Linked recording directories cannot be moved" }
            true
        }.filter { !it.isDirectory && it.name != OWNER }.forEach { file ->
            check(unlinkedEntry(file, directory = false) && file.canonicalPath.startsWith(base.path + File.separator)) { "Linked recording files cannot be moved" }
            check(result.size < 4096) { "The recording has too many files to move safely" }
            result += Entry(file.relativeTo(root).path, file.length(), file.lastModified())
        }
        return result.sortedBy { it.relative }
    }
    private fun hash(file: File, admitted: () -> Unit): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) { admitted(); val count = input.read(bytes); if (count < 0) break; digest.update(bytes, 0, count) }
        }
        return digest.digest()
    }
    private fun readInfo(directory: File): String {
        val file = File(directory, "info.json")
        check(file.length() in 1..MAX_INFO.toLong()) { "Recording metadata is invalid or too large" }
        val bytes = java.io.ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (bytes.size() <= MAX_INFO) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_INFO + 1 - bytes.size()))
                if (count < 0) break
                bytes.write(buffer, 0, count)
            }
        }
        check(bytes.size() <= MAX_INFO) { "Recording metadata grew during the move" }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }
    companion object {
        private const val OWNER = ".move-owner"
        private const val MAX_INFO = 4 * 1024 * 1024
        const val MARGIN = 64L * 1024 * 1024
    }
}

/** File.canonicalFile can retain a Windows link in host checks. Reject the entry itself. */
private fun unlinkedEntry(file: File, directory: Boolean): Boolean = runCatching {
    val androidRuntime = System.getProperty("java.vm.name").orEmpty().equals("Dalvik", ignoreCase = true)
    if (androidRuntime && android.os.Build.VERSION.SDK_INT < 26) {
        val mode = android.system.Os.lstat(file.path).st_mode
        !android.system.OsConstants.S_ISLNK(mode) && if (directory) android.system.OsConstants.S_ISDIR(mode)
            else android.system.OsConstants.S_ISREG(mode)
    } else RecordingMoveNio.entry(file, directory)
}.getOrDefault(false)

private object RecordingMoveNio {
    @androidx.annotation.RequiresApi(26)
    fun entry(file: File, directory: Boolean): Boolean {
        val path = file.toPath()
        val attributes = java.nio.file.Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        return !attributes.isSymbolicLink && !java.nio.file.Files.isSymbolicLink(path) &&
            if (directory) attributes.isDirectory else attributes.isRegularFile
    }
}
