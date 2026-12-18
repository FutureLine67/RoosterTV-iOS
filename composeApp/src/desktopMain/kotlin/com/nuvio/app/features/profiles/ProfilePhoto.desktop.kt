package com.nuvio.app.features.profiles

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.awt.EventQueue

@Composable
internal actual fun rememberProfilePhotoPicker(onResult: (Result<ByteArray?>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onResult)
    return {
        EventQueue.invokeLater {
            val dialog = FileDialog(null as Frame?, "Choose a profile picture", FileDialog.LOAD)
            val file = try {
                dialog.isVisible = true
                dialog.files.firstOrNull()
            } finally {
                dialog.dispose()
            }
            if (file != null) scope.launch {
                latest(withContext(Dispatchers.IO) {
                    runCatching {
                        require(file.isFile && file.length() in 1L..MAX_PHOTO_BYTES.toLong())
                        file.inputStream().use { it.readNBytes(MAX_PHOTO_BYTES + 1) }
                    }
                })
            }
        }
    }
}
