package com.nuvio.app.features.livetv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.uikit.LocalUIViewController
import com.nuvio.app.features.livetv.data.LIVE_TV_BACKUP_FILE_NAME
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerMode
import platform.UIKit.UIDocumentPickerViewController
import platform.darwin.NSObject
import platform.posix.SEEK_END
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.rewind
import kotlin.uuid.Uuid

@Composable
internal actual fun rememberLiveTvBackupImporter(onResult: (Result<String?>) -> Unit): () -> Unit {
    val presenter = LocalUIViewController.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
                if (url == null) {
                    latestResult.value(Result.success(null))
                    return
                }
                scope.launch {
                    val result = withContext(Dispatchers.Default) {
                        runCatching {
                            val accessed = url.startAccessingSecurityScopedResource()
                            try {
                                readBackupText(url)
                            } finally {
                                if (accessed) url.stopAccessingSecurityScopedResource()
                            }
                        }
                    }
                    latestResult.value(result)
                }
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                latestResult.value(Result.success(null))
            }
        }
    }

    return {
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.json", "public.data"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
        )
        picker.delegate = delegate
        picker.allowsMultipleSelection = false
        presenter.presentViewController(picker, true, null)
    }
}

@Composable
internal actual fun rememberLiveTvBackupExporter(text: () -> String, onResult: (Result<Boolean>) -> Unit): () -> Unit {
    val presenter = LocalUIViewController.current
    val scope = rememberCoroutineScope()
    val latestText = rememberUpdatedState(text)
    val latestResult = rememberUpdatedState(onResult)
    val pendingFile = remember { arrayOfNulls<TemporaryBackupFile>(1) }
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                removeTemporaryBackup(pendingFile)
                latestResult.value(Result.success(didPickDocumentsAtURLs.isNotEmpty()))
            }

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                removeTemporaryBackup(pendingFile)
                latestResult.value(Result.success(false))
            }
        }
    }

    return {
        scope.launch {
            val contents = runCatching { latestText.value() }.getOrElse {
                latestResult.value(Result.failure(it))
                return@launch
            }
            val temporary = withContext(Dispatchers.Default) {
                runCatching { writeTemporaryBackup(contents) }
            }
            temporary.fold(
                onSuccess = { file ->
                    pendingFile[0] = file
                    runCatching {
                        val picker = UIDocumentPickerViewController(
                            uRL = NSURL.fileURLWithPath(file.path),
                            inMode = UIDocumentPickerMode.UIDocumentPickerModeExportToService,
                        )
                        picker.delegate = delegate
                        picker.allowsMultipleSelection = false
                        presenter.presentViewController(picker, true, null)
                    }.onFailure {
                        removeTemporaryBackup(pendingFile)
                        latestResult.value(Result.failure(it))
                    }
                },
                onFailure = { latestResult.value(Result.failure(it)) },
            )
        }
    }
}

private class TemporaryBackupFile(val directory: String, val path: String)

@OptIn(ExperimentalForeignApi::class)
private fun readBackupText(url: NSURL): String {
    val path = requireNotNull(url.path) { "The selected backup file has no path" }
    val file = fopen(path, "rb") ?: error("Couldn't open the selected backup file")
    try {
        check(fseek(file, 0, SEEK_END) == 0) { "Couldn't read the selected backup file" }
        val size = ftell(file)
        require(size in 0..MAX_BACKUP_FILE_BYTES.toLong()) { "The file is too large to be a backup" }
        rewind(file)
        if (size == 0L) return ""
        val bytes = ByteArray(size.toInt())
        bytes.usePinned {
            val count = fread(it.addressOf(0), 1.convert(), bytes.size.convert(), file).toInt()
            require(count == bytes.size) { "Couldn't read the selected backup file" }
        }
        return bytes.decodeToString()
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun writeTemporaryBackup(text: String): TemporaryBackupFile {
    val directory = NSTemporaryDirectory().trimEnd('/') + "/nuvio-live-tv-backup-${Uuid.random()}"
    check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null)) {
        "Couldn't prepare the backup file"
    }
    val path = "$directory/$LIVE_TV_BACKUP_FILE_NAME"
    val file = fopen(path, "wb") ?: run {
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
        error("Couldn't write the backup file")
    }
    try {
        val bytes = text.encodeToByteArray()
        if (bytes.isNotEmpty()) {
            val count = bytes.usePinned {
                fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file).toInt()
            }
            check(count == bytes.size) { "Couldn't write the backup file" }
        }
    } catch (error: Throwable) {
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
        throw error
    } finally {
        fclose(file)
    }
    return TemporaryBackupFile(directory, path)
}

@OptIn(ExperimentalForeignApi::class)
private fun removeTemporaryBackup(pendingFile: Array<TemporaryBackupFile?>) {
    val file = pendingFile[0] ?: return
    pendingFile[0] = null
    val manager = NSFileManager.defaultManager
    manager.removeItemAtPath(file.path, null)
    manager.removeItemAtPath(file.directory, null)
}
