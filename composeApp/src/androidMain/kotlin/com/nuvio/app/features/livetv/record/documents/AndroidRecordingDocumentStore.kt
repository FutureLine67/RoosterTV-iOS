package com.nuvio.app.features.livetv.record.documents

import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** Fixed private app file, independent of tree grants and every external provider. */
internal class AndroidRecordingDocumentStore(private val filesRoot: File) : RecordingDocumentStateStore {
    private data class Identity(val path: String, val key: String)
    private fun identity(file: File): Identity? = runCatching {
        if (Build.VERSION.SDK_INT < 26) {
            val stat = Os.lstat(file.path)
            if (!OsConstants.S_ISDIR(stat.st_mode) || OsConstants.S_ISLNK(stat.st_mode)) return@runCatching null
            Identity(file.canonicalPath, "${stat.st_dev}:${stat.st_ino}")
        } else DocumentStoreNio.directory(file)?.let { Identity(it.first, it.second) }
    }.getOrNull()
    private fun directory(): File? = runCatching {
        if (identity(filesRoot) == null) return@runCatching null
        val live = File(filesRoot, "livetv")
        if (!(live.isDirectory || live.mkdir()) || identity(live) == null) return@runCatching null
        val dir = File(live, "recording-documents")
        dir.takeIf { (it.isDirectory || it.mkdir()) && identity(it) != null }
    }.getOrNull()
    private fun chain(dir: File): List<Identity>? {
        return listOf(filesRoot, dir.parentFile!!, dir).map { identity(it) ?: return null }
    }
    private fun regular(file: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 26) Os.lstat(file.path).st_mode.let {
            OsConstants.S_ISREG(it) && !OsConstants.S_ISLNK(it)
        } else DocumentStoreNio.regular(file)
    }.getOrDefault(false)
    private fun link(file: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 26) OsConstants.S_ISLNK(Os.lstat(file.path).st_mode) else DocumentStoreNio.link(file)
    }.getOrDefault(false)
    private fun safe(target: File): Boolean = listOf(target, File(target.path + ".bak"), File(target.path + ".new"))
        .all { !it.exists() && !link(it) || regular(it) }

    override fun read(): RecordingDocumentStoredState = synchronized(lock) {
        val dir = directory() ?: return@synchronized RecordingDocumentStoredState.Unreadable
        val before = chain(dir) ?: return@synchronized RecordingDocumentStoredState.Unreadable
        val target = File(dir, "state.v1.json")
        if (!safe(target)) return@synchronized RecordingDocumentStoredState.Unreadable
        if (listOf(target, File(target.path + ".bak"), File(target.path + ".new")).none { it.exists() })
            return@synchronized RecordingDocumentStoredState.Absent
        runCatching {
            val bytes = ByteArrayOutputStream()
            AtomicFile(target).openRead().use { input ->
                val buffer = ByteArray(8192)
                while (bytes.size() <= RecordingDocumentStateCodec.MAX_BYTES) {
                    val count = input.read(buffer, 0, minOf(buffer.size, RecordingDocumentStateCodec.MAX_BYTES + 1 - bytes.size()))
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                }
            }
            if (bytes.size() > RecordingDocumentStateCodec.MAX_BYTES || chain(dir) != before || !safe(target))
                return@runCatching RecordingDocumentStoredState.Unreadable
            RecordingDocumentStoredState.Present(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
        }.getOrDefault(RecordingDocumentStoredState.Unreadable)
    }

    override fun compareAndWrite(expected: String?, next: String, current: () -> Boolean): Boolean = synchronized(lock) {
        if (RecordingDocumentStateCodec.decode(next) == null) return@synchronized false
        val dir = directory() ?: return@synchronized false
        val before = chain(dir) ?: return@synchronized false
        val prior = when (val saved = read()) {
            RecordingDocumentStoredState.Unreadable -> return@synchronized false
            RecordingDocumentStoredState.Absent -> null
            is RecordingDocumentStoredState.Present -> saved.text
        }
        if (chain(dir) != before || prior != expected || !current()) return@synchronized false
        val target = File(dir, "state.v1.json")
        if (!safe(target)) return@synchronized false
        val atomic = AtomicFile(target)
        var stream: FileOutputStream? = null
        try {
            if (!current() || chain(dir) != before || !safe(target) ||
                read() != (prior?.let { RecordingDocumentStoredState.Present(it) } ?: RecordingDocumentStoredState.Absent) ||
                chain(dir) != before) return@synchronized false
            stream = atomic.startWrite()
            stream.write(next.encodeToByteArray()); stream.fd.sync()
            if (!current() || chain(dir) != before || !safe(target)) return@synchronized false
            atomic.finishWrite(stream); stream = null
            val exact = chain(dir) == before && read() == RecordingDocumentStoredState.Present(next)
            if (!exact) return@synchronized false
            if (!syncDirectory(dir, before.last()) || !current()) {
                // A stale command cannot publish a registration merely because the rename won
                // its race. Roll back only our exact new bytes under the same owned directory.
                rollback(dir, before, target, next, prior)
                return@synchronized false
            }
            true
        } catch (_: Exception) { false }
        finally {
            stream?.let { output ->
                if (chain(dir) == before && safe(target)) runCatching { atomic.failWrite(output) }
                else runCatching { output.close() }
            }
        }
    }
    private fun rollback(dir: File, before: List<Identity>, target: File, next: String, prior: String?) {
        if (chain(dir) != before || !safe(target) || read() != RecordingDocumentStoredState.Present(next)) return
        val atomic = AtomicFile(target)
        if (prior == null) { atomic.delete(); syncDirectory(dir, before.last()); return }
        var output: FileOutputStream? = null
        try {
            output = atomic.startWrite(); output.write(prior.encodeToByteArray()); output.fd.sync()
            if (chain(dir) != before || !safe(target)) return
            atomic.finishWrite(output); output = null
            syncDirectory(dir, before.last())
        } finally {
            output?.let { if (chain(dir) == before && safe(target)) runCatching { atomic.failWrite(it) } else runCatching { it.close() } }
        }
    }
    private fun syncDirectory(dir: File, expected: Identity): Boolean {
        // Real Android is the durability target. Host fixtures check AtomicFile contents/guards;
        // Windows does not expose a directory FileChannel equivalent to Android's fsync.
        if (!System.getProperty("java.vm.name").orEmpty().equals("Dalvik", true)) return true
        return runCatching {
            check(identity(dir) == expected)
            val captured = Os.lstat(dir.absolutePath)
            check(OsConstants.S_ISDIR(captured.st_mode) && !OsConstants.S_ISLNK(captured.st_mode))
            val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
            try {
                fun matches(stat: android.system.StructStat): Boolean = OsConstants.S_ISDIR(stat.st_mode) &&
                    !OsConstants.S_ISLNK(stat.st_mode) && stat.st_dev == captured.st_dev && stat.st_ino == captured.st_ino
                check(matches(Os.fstat(fd)) && matches(Os.lstat(dir.absolutePath)) && identity(dir) == expected)
                Os.fsync(fd)
                matches(Os.fstat(fd)) && matches(Os.lstat(dir.absolutePath)) && identity(dir) == expected
            } finally { Os.close(fd) }
        }.getOrDefault(false)
    }
    companion object { private val lock = Any() }
}

@androidx.annotation.RequiresApi(26)
private object DocumentStoreNio {
    private fun attributes(file: File) = java.nio.file.Files.readAttributes(file.toPath(),
        java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    fun directory(file: File): Pair<String, String>? {
        val stat = attributes(file)
        if (!stat.isDirectory || stat.isSymbolicLink || link(file)) return null
        return file.toPath().toRealPath().toString() to (stat.fileKey()?.toString() ?: return null)
    }
    fun regular(file: File): Boolean = attributes(file).let { it.isRegularFile && !it.isSymbolicLink && !link(file) }
    fun link(file: File): Boolean = java.nio.file.Files.isSymbolicLink(file.toPath())
}
