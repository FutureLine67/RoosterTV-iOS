package com.nuvio.app.features.livetv.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.nuvio.app.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val REPORT_DIRECTORY = "startup-reports"
private const val REPORT_PREFIX = "nuvio-iptv-report-"
private const val REPORT_CACHE_AGE_MS = 24 * 60 * 60_000L

@Composable
internal actual fun rememberReportSharer(): ((title: String, text: String) -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) {
        { title: String, text: String ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { createStartupReportShareIntent(context, title, text) }
                }.mapCatching { send ->
                    val chooser = Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(chooser)
                }.onFailure {
                    Toast.makeText(context, R.string.livetv_report_share_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

internal fun createStartupReportShareIntent(
    context: Context,
    title: String,
    text: String,
): Intent {
    val now = System.currentTimeMillis()
    val directory = File(context.cacheDir, REPORT_DIRECTORY).apply { mkdirs() }
    directory.listFiles()?.forEach { file ->
        if (file.isFile && file.name.startsWith(REPORT_PREFIX) && file.extension == "txt" &&
            now - file.lastModified() >= REPORT_CACHE_AGE_MS
        ) {
            file.delete()
        }
    }
    val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(now))
    val file = File.createTempFile("$REPORT_PREFIX$timestamp-", ".txt", directory)
    return try {
        file.writeText(text, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}
