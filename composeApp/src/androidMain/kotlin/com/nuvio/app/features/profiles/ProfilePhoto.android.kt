package com.nuvio.app.features.profiles

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
internal actual fun rememberProfilePhotoPicker(onResult: (Result<ByteArray?>) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onResult)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            latest(withContext(Dispatchers.IO) {
                runCatching {
                    require(uri.scheme == "content")
                    requireNotNull(resolver.openInputStream(uri)).use { stream ->
                        val out = ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = stream.read(chunk)
                            if (n < 0) break
                            require(out.size() + n <= MAX_PHOTO_BYTES)
                            out.write(chunk, 0, n)
                        }
                        out.toByteArray()
                    }
                }
            })
        }
    }
    return {
        try { pick.launch("image/*") } catch (e: Exception) { latest(Result.failure(e)) }
    }
}
