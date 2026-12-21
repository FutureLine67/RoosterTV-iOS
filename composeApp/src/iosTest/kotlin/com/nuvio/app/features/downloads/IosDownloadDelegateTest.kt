package com.nuvio.app.features.downloads

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
class IosDownloadDelegateTest {
    @Test
    fun onlySuccessfulHttpResponsesCanBeSavedAsDownloads() {
        assertTrue(isSuccessfulDownloadResponse(200))
        assertTrue(isSuccessfulDownloadResponse(206))
        assertFalse(isSuccessfulDownloadResponse(404))
        assertFalse(isSuccessfulDownloadResponse(416))
        assertFalse(isSuccessfulDownloadResponse(null))
    }

    @Test
    fun restoresAFileCommittedBeforeRepositoryStateWasSaved() {
        val id = NSUUID().UUIDString
        val interrupted = DownloadItem(
            id = id,
            contentType = "movie",
            parentMetaId = "movie",
            parentMetaType = "movie",
            videoId = "movie",
            title = "Movie",
            streamTitle = "Source",
            providerName = "Provider",
            sourceUrl = "https://example.com/video.mp4",
            fileName = "$id.mp4",
            status = DownloadStatus.Downloading,
            downloadedBytes = 10,
            totalBytes = 20,
            createdAtEpochMs = 0,
            updatedAtEpochMs = 0,
        )
        val path = "${NSHomeDirectory()}/Documents/nuvio_downloads/${interrupted.fileName}"
        val files = NSFileManager.defaultManager
        val paused = DownloadsPlatformDownloader.restoreItem(interrupted)
        assertEquals(DownloadStatus.Paused, paused.status)
        assertEquals(10L, paused.downloadedBytes)
        val contents = byteArrayOf(1, 2, 3).usePinned {
            NSData.create(bytes = it.addressOf(0), length = 3uL)
        }
        assertTrue(files.createFileAtPath(path, contents = contents, attributes = null))
        try {
            val restored = DownloadsPlatformDownloader.restoreItem(paused)
            assertEquals(DownloadStatus.Completed, restored.status)
            assertTrue(restored.isPlayable)
            assertEquals(3L, restored.downloadedBytes)
        } finally {
            files.removeItemAtPath(path, error = null)
        }
    }
}
