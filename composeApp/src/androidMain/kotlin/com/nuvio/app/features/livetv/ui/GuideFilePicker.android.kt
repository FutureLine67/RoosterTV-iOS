package com.nuvio.app.features.livetv.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.livetv.data.GuideFiles
import com.nuvio.app.features.livetv.data.LiveTvDirs
import com.nuvio.app.features.livetv.data.LiveTvFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** The picked file isn't a TV guide (XMLTV), or couldn't be read in full. */
internal class NotAGuideFile : Exception("The file isn't a TV guide (XMLTV) or couldn't be read")

@Composable
internal actual fun rememberGuideFilePicker(onResult: (Result<String?>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            latestResult.value(Result.success(null))
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val id = (1..4).joinToString("") { Random.nextLong().toULong().toString(16) }.take(24)
                    val ok = requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        LiveTvFiles.storeGuideFile(input, LiveTvDirs.EPG, GuideFiles.pendingName(id), GuideFiles.MAX_BYTES)
                    }
                    if (!ok) throw NotAGuideFile()
                    GuideFiles.SCHEME + id
                }
            }
            latestResult.value(result)
        }
    }
    // XML and gzip first; "*/*" too, since many file managers don't tag .xml.gz files.
    return { launcher.launch(arrayOf("text/xml", "application/xml", "application/gzip", "application/x-gzip", "*/*")) }
}
