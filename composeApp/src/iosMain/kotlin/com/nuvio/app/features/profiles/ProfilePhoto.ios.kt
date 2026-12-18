package com.nuvio.app.features.profiles

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import platform.posix.rewind

@Composable
internal actual fun rememberProfilePhotoPicker(onResult: (Result<ByteArray?>) -> Unit): () -> Unit {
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
                                readProfilePhoto(url)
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
            documentTypes = listOf("public.image"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
        )
        picker.delegate = delegate
        picker.allowsMultipleSelection = false
        presenter.presentViewController(picker, true, null)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readProfilePhoto(url: NSURL): ByteArray {
    val path = requireNotNull(url.path) { "The selected picture file has no path" }
    val file = fopen(path, "rb") ?: error("Couldn't open the selected picture file")
    try {
        check(fseek(file, 0, SEEK_END) == 0) { "Couldn't read the selected picture file" }
        val size = ftell(file)
        require(size in 1L..MAX_PHOTO_BYTES.toLong()) { "The file is too large to be a picture" }
        rewind(file)
        val bytes = ByteArray(size.toInt())
        bytes.usePinned {
            val count = fread(it.addressOf(0), 1.convert(), bytes.size.convert(), file).toInt()
            require(count == bytes.size) { "Couldn't read the selected picture file" }
        }
        return bytes
    } finally {
        fclose(file)
    }
}
