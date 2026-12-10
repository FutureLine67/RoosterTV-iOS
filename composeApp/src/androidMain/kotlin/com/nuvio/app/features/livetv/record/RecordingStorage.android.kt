package com.nuvio.app.features.livetv.record

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/** Only Android-provided app-specific roots. No path strings, SAF or all-files permission. */
internal object AndroidRecordingStorage {
    fun choices(context: Context): List<RecordingStorageChoice> {
        val internal = File(File(context.filesDir, "livetv"), "recordings")
        val result = arrayListOf(RecordingStorageChoice("", "", internal.absolutePath, context.filesDir.usableSpace))
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return result
        runCatching { context.getExternalFilesDirs(null).filterNotNull() }.getOrDefault(emptyList()).forEach { base ->
            val mounted = runCatching { Environment.getExternalStorageState(base) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
            if (!mounted) return@forEach
            val volume = runCatching { manager.getStorageVolume(base) }.getOrNull() ?: return@forEach
            if (volume.isPrimary || !volume.isRemovable) return@forEach
            val id = volume.uuid?.let(RecordingStorageSelection::volumeId) ?: return@forEach
            result += RecordingStorageChoice(id, runCatching { volume.getDescription(context) }.getOrDefault(""), File(base, "recordings").absolutePath, base.usableSpace)
        }
        return result.distinctBy { it.id }
    }
}

/** File ownership is re-resolved for each operation, so a removed/replaced volume is denied. */
internal class ManagedRecordingStorage(private val choices: () -> List<RecordingStorageChoice>) {
    fun captureRoot(selection: String): File {
        val all = choices()
        val wanted = RecordingStorageSelection.normalize(selection)
        val choice = all.firstOrNull { it.id == wanted } ?: all.first { it.isDevice }
        return File(choice.root).absoluteFile.also {
            check((it.isDirectory || it.mkdirs()) && recordingStorageRootUsable(it)) { "Recording storage is unavailable" }
        }
    }
    fun rootOf(path: String): File? = runCatching {
        val directory = File(path)
        val canonical = directory.canonicalFile
        choices().firstOrNull { choice ->
            val root = File(choice.root)
            recordingStorageRootUsable(root) && (canonical == root.canonicalFile || canonical.parentFile == root.canonicalFile)
        }?.let { File(it.root).absoluteFile }
    }.getOrNull()
    fun owns(path: String, id: String): Boolean = choices().any { recordingDirectoryOwnedBy(File(it.root), path, id) }
    fun sameRoot(a: String, b: String): Boolean = rootOf(a)?.let { it.canonicalFile == rootOf(b)?.canonicalFile } == true
    fun free(path: String): Long = rootOf(path)?.takeIf { it.isDirectory }?.usableSpace ?: 0
    fun target(id: String): File {
        require(id == RecordingStorageSelection.normalize(id) && id != RecordingStorageSelection.NETWORK)
        val choice = choices().firstOrNull { it.id == id } ?: error("The selected recording drive is unavailable")
        return File(choice.root).absoluteFile.also {
            check((it.isDirectory || it.mkdirs()) && recordingStorageRootUsable(it)) { "Recording storage is unavailable" }
        }
    }
    fun directories(): List<String> = choices().flatMap { choice ->
        val root = File(choice.root)
        if (!recordingStorageRootUsable(root)) emptyList() else root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith('.') && recordingDirectoryOwnedBy(root, it.path, it.name) }
    }.sortedByDescending { File(it, "info.json").lastModified() }.map { it.absolutePath }
}

/** A registered root can still be replaced with a link. Validate it before creating children. */
private fun recordingStorageRootUsable(root: File): Boolean = runCatching {
    val androidRuntime = System.getProperty("java.vm.name").orEmpty().equals("Dalvik", ignoreCase = true)
    if (androidRuntime && Build.VERSION.SDK_INT < 26) {
        val mode = android.system.Os.lstat(root.absolutePath).st_mode
        android.system.OsConstants.S_ISDIR(mode) && !android.system.OsConstants.S_ISLNK(mode)
    } else RecordingStorageNio.directory(root)
}.getOrDefault(false)

private object RecordingStorageNio {
    @androidx.annotation.RequiresApi(26)
    fun directory(root: File): Boolean {
        val path = root.toPath()
        val attributes = java.nio.file.Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        return attributes.isDirectory && !attributes.isSymbolicLink && !java.nio.file.Files.isSymbolicLink(path)
    }
}
