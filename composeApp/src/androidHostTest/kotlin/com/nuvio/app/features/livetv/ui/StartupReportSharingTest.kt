package com.nuvio.app.features.livetv.ui

import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.nuvio.app.R
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartupReportSharingTest {
    @Test
    fun sharesSeparateReadableTextAttachmentsWithTheFullUtf8Report() {
        val context = RuntimeEnvironment.getApplication()
        val info = ProviderInfo().apply {
            authority = "${context.packageName}.fileprovider"
            name = FileProvider::class.java.name
            packageName = context.packageName
            applicationInfo = context.applicationInfo
            grantUriPermissions = true
            metaData = Bundle().apply { putInt("android.support.FILE_PROVIDER_PATHS", R.xml.file_paths) }
        }
        shadowOf(context.packageManager).addOrUpdateProvider(info)
        val provider = FileProvider().apply { attachInfo(context, info) }
        val longReport = "Start-up report\nResolución — 日本語\n" + "Diagnostic line\n".repeat(5_000)

        val first = createStartupReportShareIntent(context, "Startup report", longReport)
        val firstUri = assertNotNull(first.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        val second = createStartupReportShareIntent(context, "Startup report", "Later report")
        val secondUri = assertNotNull(second.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))

        assertEquals(Intent.ACTION_SEND, first.action)
        assertEquals("text/plain", first.type)
        assertEquals("Startup report", first.getStringExtra(Intent.EXTRA_SUBJECT))
        assertNull(first.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(firstUri, first.clipData?.getItemAt(0)?.uri)
        assertTrue(first.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, first.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals("content", firstUri.scheme)
        assertEquals(info.authority, firstUri.authority)
        assertEquals("nuvio_startup_reports", firstUri.pathSegments.first())
        assertTrue(Regex("nuvio-iptv-report-\\d{8}-\\d{6}Z-\\d+\\.txt").matches(firstUri.lastPathSegment.orEmpty()))
        assertNotEquals(firstUri, secondUri)
        val directory = File(context.cacheDir, "startup-reports")
        assertEquals(longReport, provider.readAttachment(directory, firstUri))
        assertEquals("Later report", provider.readAttachment(directory, secondUri))
    }

    private fun FileProvider.readAttachment(directory: File, uri: Uri): String =
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            val file = File(directory, cursor.getString(0))
            assertEquals(cursor.getLong(1), file.length())
            file.readText(Charsets.UTF_8)
        }
}
