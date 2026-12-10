package com.nuvio.app.features.livetv.data

import android.os.Build
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** Deliberately limited to private scheduler/phone-plan state, never provider or backup files. */
internal class LiveTvAtomicSmallFile(private val filesRoot: File) {
    private data class Identity(val realPath: String, val fileKey: String)

    private fun directory(): File? = runCatching {
        if (identity(filesRoot) == null) return@runCatching null
        val live = File(filesRoot, "livetv")
        if (!(live.isDirectory || live.mkdir()) || identity(live) == null) return@runCatching null
        val state = File(live, LiveTvDirs.STATE)
        state.takeIf { (it.isDirectory || it.mkdir()) && identity(it) != null }
    }.getOrNull()

    private fun admitted(dir: String, name: String) = dir == LiveTvDirs.STATE && name in NAMES

    private fun identities(directory: File): List<Identity>? {
        return listOf(filesRoot, directory.parentFile!!, directory).map { identity(it) ?: return null }
    }

    private fun filesSafe(file: File): Boolean = listOf(file, File(file.path + ".bak"), File(file.path + ".new"))
        .all { !it.exists() && !isLink(it) || regular(it) }

    fun read(dir: String, name: String, maxBytes: Int): String? = synchronized(lock) {
        if (!admitted(dir, name) || maxBytes !in 1..MAX_BYTES) return@synchronized null
        val directory = directory() ?: return@synchronized null
        val before = identities(directory) ?: return@synchronized null
        val target = File(directory, name)
        if (!filesSafe(target)) return@synchronized null
        runCatching {
            val bytes = ByteArrayOutputStream()
            // openRead also recovers an API 24/25 AtomicFile backup after process death.
            AtomicFile(target).openRead().use { input ->
                val buffer = ByteArray(8192)
                while (bytes.size() <= maxBytes) {
                    val count = input.read(buffer, 0, minOf(buffer.size, maxBytes + 1 - bytes.size()))
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                }
            }
            if (bytes.size() > maxBytes || identities(directory) != before || !filesSafe(target)) return@runCatching null
            bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }.getOrNull()
    }

    fun write(dir: String, name: String, text: String, canCommit: () -> Boolean): Boolean = synchronized(lock) {
        if (!admitted(dir, name) || text.length > MAX_BYTES) return@synchronized false
        val bytes = text.encodeToByteArray().takeIf { it.size <= MAX_BYTES } ?: return@synchronized false
        val directory = directory() ?: return@synchronized false
        val before = identities(directory) ?: return@synchronized false
        val target = File(directory, name)
        if (!filesSafe(target)) return@synchronized false
        val atomic = AtomicFile(target)
        var output: FileOutputStream? = null
        try {
            if (!canCommit() || identities(directory) != before || !filesSafe(target)) return@synchronized false
            output = atomic.startWrite()
            output.write(bytes)
            output.fd.sync()
            if (!canCommit() || identities(directory) != before || !filesSafe(target)) return@synchronized false
            atomic.finishWrite(output)
            output = null
            identities(directory) == before && filesSafe(target) &&
                read(dir, name, MAX_BYTES) == text
        } catch (_: Exception) {
            false
        } finally {
            output?.let { stream ->
                // A substituted directory has lost cleanup authority, including AtomicFile paths.
                if (identities(directory) == before && filesSafe(target)) runCatching { atomic.failWrite(stream) }
                else runCatching { stream.close() }
            }
        }
    }

    private fun identity(directory: File): Identity? = runCatching {
        if (Build.VERSION.SDK_INT < 26) {
            val stat = android.system.Os.lstat(directory.path)
            if (!android.system.OsConstants.S_ISDIR(stat.st_mode) || android.system.OsConstants.S_ISLNK(stat.st_mode)) return@runCatching null
            Identity(directory.canonicalPath, "${stat.st_dev}:${stat.st_ino}")
        } else AtomicStateNio.identity(directory)?.let { Identity(it.first, it.second) }
    }.getOrNull()

    private fun regular(file: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 26) android.system.Os.lstat(file.path).st_mode.let {
            android.system.OsConstants.S_ISREG(it) && !android.system.OsConstants.S_ISLNK(it)
        } else AtomicStateNio.regular(file)
    }.getOrDefault(false)

    private fun isLink(file: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 26) android.system.OsConstants.S_ISLNK(android.system.Os.lstat(file.path).st_mode)
        else AtomicStateNio.link(file)
    }.getOrDefault(false)

    companion object {
        private val lock = Any()
        private const val MAX_BYTES = 4 * 1024 * 1024
        private val NAMES = setOf("recording_schedules.json", "calendar_phone_plans_v1.json")
    }
}

@androidx.annotation.RequiresApi(26)
private object AtomicStateNio {
    private fun attributes(file: File) = java.nio.file.Files.readAttributes(file.toPath(),
        java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    fun identity(file: File): Pair<String, String>? {
        val attributes = attributes(file)
        if (!attributes.isDirectory || attributes.isSymbolicLink || link(file)) return null
        val key = attributes.fileKey()?.toString() ?: return null
        return file.toPath().toRealPath().toString() to key
    }
    fun regular(file: File): Boolean = attributes(file).let { it.isRegularFile && !it.isSymbolicLink && !link(file) }
    fun link(file: File): Boolean = java.nio.file.Files.isSymbolicLink(file.toPath())
}
