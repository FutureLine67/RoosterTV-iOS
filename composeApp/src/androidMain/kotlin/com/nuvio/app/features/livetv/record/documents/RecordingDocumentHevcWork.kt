package com.nuvio.app.features.livetv.record.documents

import android.os.Build
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/** Native conversion staging only. No caller document URI or recording directory is accepted. */
internal class RecordingDocumentHevcWork private constructor(
    private val parent: File,
    private val directory: File,
    private val nonce: String,
    private val parentProof: String,
    private val directoryProof: String,
    private val ownerProof: String,
) : Closeable {
    private var closed = false
    private var inputBinding: Pair<File, String>? = null
    val output: File get() { requireOwned(); return File(directory, "output.mp4") }

    fun input(extension: String): File {
        require(extension == "ts" || extension == "mp4")
        requireOwned()
        return File(directory, "input.$extension")
    }

    fun requireInput(input: File, bytes: Long) {
        requireOwned()
        check(input.parentFile == directory && input.name in setOf("input.ts", "input.mp4"))
        val identity = nativeProof(input, false)
        check(bytes > 0 && input.length() == bytes && identity != null) { "Staged recording changed" }
        val binding = "$identity:${input.length()}:${input.lastModified()}"
        val before = inputBinding
        check(before == null || before == (input to binding)) { "Staged recording changed" }
        if (before == null) inputBinding = input to binding
    }

    fun validOutput(bytes: Long): Boolean {
        requireOwned()
        val file = File(directory, "output.mp4")
        return bytes > 0 && file.length() == bytes && nativeProof(file, false) != null
    }

    private fun requireOwned() {
        check(!closed && directory.parentFile == parent && parent.absoluteFile == parent.canonicalFile &&
            nativeProof(parent, true) == parentProof && directory.absoluteFile == directory.canonicalFile &&
            nativeProof(directory, true) == directoryProof) { "Native staging owner changed" }
        val owner = File(directory, ".owner")
        check(owner.length() == nonce.length.toLong() && nativeProof(owner, false) == ownerProof &&
            owner.readText(Charsets.US_ASCII) == nonce) { "Native staging owner changed" }
    }

    override fun close() {
        if (closed) return
        requireOwned()
        val files = directory.listFiles() ?: throw IOException("Native staging could not be checked")
        // Validate every path before removing anything. Unrecognized entries are retained
        // for diagnosis; never walk a directory or follow a link during cleanup.
        check(files.size <= 3 && files.all { file -> file.parentFile == directory &&
            file.name in setOf(".owner", "input.ts", "input.mp4", "output.mp4") && nativeProof(file, false) != null }) {
            "Native staging contents changed"
        }
        files.filter { it.name != ".owner" }.forEach { check(it.delete()) { "Native staging cleanup failed" } }
        check(File(directory, ".owner").delete() && directory.delete()) { "Native staging cleanup failed" }
        closed = true
    }

    companion object {
        fun open(cacheRoot: File): RecordingDocumentHevcWork {
            val root = cacheRoot.canonicalFile
            check(root.isDirectory && nativeProof(root, true) != null)
            val parent = File(root, "recording-hevc-staging")
            check((parent.mkdir() || parent.isDirectory) && parent.absoluteFile == parent.canonicalFile &&
                parent.canonicalFile.parentFile == root && nativeProof(parent, true) != null) { "Native staging root changed" }
            val nonce = UUID.randomUUID().toString()
            val dir = File(parent, nonce)
            check(dir.mkdir() && dir.canonicalFile.parentFile == parent)
            val directoryProof = checkNotNull(nativeProof(dir, true))
            val owner = File(dir, ".owner")
            try {
                check(owner.createNewFile())
                owner.outputStream().use { out -> out.write(nonce.toByteArray(Charsets.US_ASCII)); out.fd.sync() }
                return RecordingDocumentHevcWork(parent, dir, nonce, checkNotNull(nativeProof(parent, true)),
                    directoryProof, checkNotNull(nativeProof(owner, false)))
            } catch (failure: Exception) {
                if (nativeProof(dir, true) == directoryProof && dir.listFiles().orEmpty().all { it == owner && nativeProof(it, false) != null }) {
                    owner.delete(); dir.delete()
                }
                throw failure
            }
        }
    }
}

private fun nativeProof(file: File, directory: Boolean): String? = runCatching {
    if (Build.VERSION.SDK_INT < 26 || System.getProperty("java.vm.name").orEmpty().equals("Dalvik", true)) {
        val stat = Os.lstat(file.absolutePath)
        check(!OsConstants.S_ISLNK(stat.st_mode) && if (directory) OsConstants.S_ISDIR(stat.st_mode) else OsConstants.S_ISREG(stat.st_mode))
        "${stat.st_dev}:${stat.st_ino}"
    } else RecordingDocumentHevcNio.proof(file, directory)
}.getOrNull()

@androidx.annotation.RequiresApi(26)
private object RecordingDocumentHevcNio {
    fun proof(file: File, directory: Boolean): String {
        val attrs = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        check(!attrs.isSymbolicLink && if (directory) attrs.isDirectory else attrs.isRegularFile)
        return attrs.fileKey()?.toString() ?: throw IOException("Native staging identity unavailable")
    }
}
