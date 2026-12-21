package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.darwin.NSObject

private const val SESSION_ID = "com.nuvio.downloads.background"
private const val PROGRESS_INTERVAL_SECONDS = 0.5
private val iosBackgroundDownloads by lazy { IosBackgroundDownloads() }

fun restoreDownloadsBackgroundSession() {
    DownloadsRepository.ensureLoaded()
    iosBackgroundDownloads.connect()
}

fun handleDownloadsBackgroundEvents(identifier: String, completionHandler: () -> Unit) {
    if (identifier != SESSION_ID) {
        completionHandler()
        return
    }
    iosBackgroundDownloads.backgroundCompletionHandler = completionHandler
    restoreDownloadsBackgroundSession()
}

@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsPlatformDownloader {
    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle = iosBackgroundDownloads.start(
        request, onProgress, onSuccess, onFailure, onPaused,
    )

    actual fun restoreItem(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Downloading && item.status != DownloadStatus.Paused) return item
        val file = NSURL.fileURLWithPath("${downloadsDirectoryPath()}/${item.fileName}")
        val size = file.path?.let(::fileSizeOrNull)
        if (size != null) {
            return item.copy(
                status = DownloadStatus.Completed,
                localFileUri = file.absoluteString,
                downloadedBytes = size,
                totalBytes = size,
                errorMessage = null,
            )
        }
        return if (item.status == DownloadStatus.Downloading && !iosBackgroundDownloads.hasTaskRecord(item.fileName)) {
            item.copy(status = DownloadStatus.Paused, errorMessage = null)
        } else {
            item
        }
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val path = localFileUri.toLocalPath() ?: return false
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return removePathIfExists(path)
        }

        val fileName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return false
        return removePathIfExists("${downloadsDirectoryPath()}/$fileName")
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        iosBackgroundDownloads.cancel(destinationFileName)
        val destinationPath = "${downloadsDirectoryPath()}/$destinationFileName"
        DownloadSubtitleStorage(NSURL.fileURLWithPath(destinationPath).absoluteString!!).remove()
        return removePathIfExists("$destinationPath.part")
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        localFileUri?.toLocalPath()
            ?.takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { path ->
                return NSURL.fileURLWithPath(path).absoluteString ?: "file://$path"
            }

        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri?.toLocalPath()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: return null
        val currentPath = "${downloadsDirectoryPath()}/$fileName"
        return if (NSFileManager.defaultManager.fileExistsAtPath(currentPath)) {
            NSURL.fileURLWithPath(currentPath).absoluteString ?: "file://$currentPath"
        } else {
            null
        }
    }

    actual fun openDownloadsDirectory(): Boolean {
        val url = NSURL.fileURLWithPath(downloadsDirectoryPath())
        UIApplication.sharedApplication.openURL(
            url = url,
            options = emptyMap<Any?, Any>(),
            completionHandler = null,
        )
        return true
    }
}

// Repository calls and URLSession delegate events are serialized on the main queue.
@OptIn(ExperimentalForeignApi::class)
private class IosBackgroundDownloads : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val defaults get() = NSUserDefaults.standardUserDefaults
    private val transfers = mutableMapOf<String, Transfer>()
    private val subtitleJobs = mutableMapOf<String, Job>()
    var backgroundCompletionHandler: (() -> Unit)? = null

    private val session by lazy {
        val configuration = NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(SESSION_ID).apply {
            discretionary = false
            sessionSendsLaunchEvents = true
            timeoutIntervalForRequest = 60.0
            timeoutIntervalForResource = 24.0 * 60.0 * 60.0
        }
        NSURLSession.sessionWithConfiguration(configuration, this, NSOperationQueue.mainQueue)
    }

    fun connect() {
        // Recreate the session on launch so iOS can deliver pending delegate events.
        session
    }

    fun hasTaskRecord(fileName: String): Boolean = taskDescription(fileName) != null

    fun start(
        request: DownloadPlatformRequest,
        onProgress: (Long, Long?) -> Unit,
        onSuccess: (String, Long?) -> Unit,
        onFailure: (String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val fileName = request.destinationFileName
        val transfer = Transfer(onProgress, onSuccess, onFailure, onPaused)
        transfers[fileName] = transfer
        scope.launch {
            if (transfers[fileName] !== transfer) return@launch
            val path = "${downloadsDirectoryPath()}/$fileName"
            val existingSize = fileSizeOrNull(path)
            if (existingSize != null) {
                finish(fileName)?.onSuccess?.invoke(NSURL.fileURLWithPath(path).absoluteString!!, existingSize)
                return@launch
            }

            val description = taskDescription(fileName)
            if (description == null) {
                startNew(request, transfer)
            } else {
                findTask(description) { task ->
                    if (transfers[fileName] !== transfer || taskDescription(fileName) != description) return@findTask
                    if (task == null) {
                        if (request.restoring) {
                            // A completed task can be absent from the snapshot while its final event is pending.
                            // Keep its description valid until that callback arrives or the user retries.
                            transfers.remove(fileName)
                            transfer.onPaused()
                        } else {
                            startNew(request, transfer)
                        }
                    } else {
                        transfer.task = task
                        reportProgress(transfer, task.countOfBytesReceived, task.countOfBytesExpectedToReceive)
                        if (task.state == NSURLSessionTaskStateSuspended) task.resume()
                        prepareSubtitles(request)
                    }
                }
            }
        }

        return object : DownloadsTaskHandle {
            override fun pause() {
                if (transfers[fileName] !== transfer) return
                transfers.remove(fileName)
                subtitleJobs.remove(fileName)?.cancel()
                val description = taskDescription(fileName) ?: return
                val task = transfer.task
                if (task != null) {
                    task.suspend()
                } else {
                    findTask(description) { restored ->
                        if (transfers[fileName] == null && taskDescription(fileName) == description &&
                            restored != null && restored.state != NSURLSessionTaskStateSuspended
                        ) {
                            restored.suspend()
                        }
                    }
                }
            }

            override fun cancel() = this@IosBackgroundDownloads.cancel(fileName)
        }
    }

    fun cancel(fileName: String) {
        val description = taskDescription(fileName)
        val transfer = finish(fileName)
        subtitleJobs.remove(fileName)?.cancel()
        val task = transfer?.task
        if (task != null) {
            task.cancel()
        } else if (description != null) {
            findTask(description) { it?.cancel() }
        }
    }

    private fun startNew(request: DownloadPlatformRequest, transfer: Transfer) {
        val fileName = request.destinationFileName
        val url = NSURL(string = request.sourceUrl)
        val nativeRequest = NSMutableURLRequest(
            uRL = url,
            cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
            timeoutInterval = 60.0,
        )
        nativeRequest.setHTTPMethod("GET")
        request.sourceHeaders.forEach { (key, value) -> nativeRequest.setValue(value, forHTTPHeaderField = key) }

        val description = "$fileName|${NSUUID().UUIDString}"
        val task = session.downloadTaskWithRequest(nativeRequest)
        task.taskDescription = description
        transfer.task = task
        defaults.setObject(description, forKey = taskKey(fileName))
        removePathIfExists("${downloadsDirectoryPath()}/$fileName.part")
        reportProgress(transfer, 0, -1)
        task.resume()
        prepareSubtitles(request)
    }

    private fun prepareSubtitles(request: DownloadPlatformRequest) {
        val fileName = request.destinationFileName
        if (subtitleJobs[fileName]?.isActive == true) return
        val destination = NSURL.fileURLWithPath("${downloadsDirectoryPath()}/$fileName")
        subtitleJobs[fileName] = scope.launch {
            try {
                DownloadSubtitles.prepare(request.item, destination.absoluteString!!)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // Subtitle providers can fail independently of the video download.
            } finally {
                if (subtitleJobs[fileName] === coroutineContext[Job]) subtitleJobs.remove(fileName)
            }
        }
    }

    private fun findTask(description: String, completion: (NSURLSessionDownloadTask?) -> Unit) {
        session.getAllTasksWithCompletionHandler { tasks ->
            val task = tasks.orEmpty().filterIsInstance<NSURLSessionDownloadTask>()
                .firstOrNull { it.taskDescription == description }
            scope.launch { completion(task) }
        }
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        val fileName = fileNameFor(downloadTask) ?: return
        val transfer = transfers[fileName] ?: return
        reportProgress(transfer, totalBytesWritten, totalBytesExpectedToWrite)
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL,
    ) {
        val fileName = fileNameFor(downloadTask) ?: return
        val status = (downloadTask.response as? NSHTTPURLResponse)?.statusCode?.toInt()
        if (!isSuccessfulDownloadResponse(status)) {
            finish(fileName)?.onFailure?.invoke(runBlocking {
                if (status == null) getString(Res.string.download_failed)
                else getString(Res.string.network_request_failed_http, status)
            })
            return
        }

        // iOS removes the temporary file as soon as this callback returns.
        val destination = NSURL.fileURLWithPath("${downloadsDirectoryPath()}/$fileName")
        val moved = NSFileManager.defaultManager.moveItemAtURL(didFinishDownloadingToURL, destination, null)
        val transfer = finish(fileName)
        if (moved) {
            if (transfer != null) {
                transfer.onSuccess(destination.absoluteString!!, destination.path?.let(::fileSizeOrNull))
            } else {
                DownloadsRepository.uiState.value.items.firstOrNull { it.fileName == fileName }?.let { item ->
                    DownloadsRepository.reattachBackgroundDownload(item.id)
                }
            }
        } else {
            transfer?.onFailure?.invoke(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
        }
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val fileName = fileNameFor(task) ?: return
        val transfer = finish(fileName) ?: return
        if (didCompleteWithError != null && didCompleteWithError.domain == NSURLErrorDomain &&
            didCompleteWithError.code == NSURLErrorCancelled
        ) {
            transfer.onPaused()
        } else {
            transfer.onFailure(didCompleteWithError?.localizedDescription ?: runBlocking { getString(Res.string.download_failed) })
        }
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        val handler = backgroundCompletionHandler
        backgroundCompletionHandler = null
        handler?.invoke()
    }

    private fun reportProgress(transfer: Transfer, bytes: Long, expected: Long) {
        val now = NSDate().timeIntervalSince1970
        if (now - transfer.lastProgressTime < PROGRESS_INTERVAL_SECONDS) return
        transfer.lastProgressTime = now
        transfer.onProgress(bytes.coerceAtLeast(0), expected.takeIf { it > 0 })
    }

    private fun finish(fileName: String): Transfer? {
        defaults.removeObjectForKey(taskKey(fileName))
        return transfers.remove(fileName)
    }

    private fun fileNameFor(task: NSURLSessionTask): String? {
        val description = task.taskDescription ?: return null
        val fileName = description.substringBefore('|')
        return fileName.takeIf { taskDescription(it) == description }
    }

    private fun taskDescription(fileName: String): String? = defaults.stringForKey(taskKey(fileName))

    private fun taskKey(fileName: String): String = "downloads_background_task:$fileName"

    private class Transfer(
        val onProgress: (Long, Long?) -> Unit,
        val onSuccess: (String, Long?) -> Unit,
        val onFailure: (String) -> Unit,
        val onPaused: () -> Unit,
        var task: NSURLSessionDownloadTask? = null,
        var lastProgressTime: Double = 0.0,
    )
}

internal fun isSuccessfulDownloadResponse(status: Int?): Boolean = status != null && status in 200..299

@OptIn(ExperimentalForeignApi::class)
private fun downloadsDirectoryPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Documents/nuvio_downloads"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    excludeFromBackupOnce(path)
    return path
}

private var downloadsExcludedFromBackup = false

/**
 * Downloads can be many GB and can be downloaded again, so they must not be part of iCloud or
 * computer backups. The flag is set on the folder and covers everything inside it, files that
 * were downloaded before this change included.
 */
@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackupOnce(path: String) {
    if (downloadsExcludedFromBackup) return
    val excluded = NSURL.fileURLWithPath(path)
        .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    if (excluded) downloadsExcludedFromBackup = true
}

@OptIn(ExperimentalForeignApi::class)
private fun removePathIfExists(path: String): Boolean {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
    return NSFileManager.defaultManager.removeItemAtPath(path, null)
}

@OptIn(ExperimentalForeignApi::class)
private fun fileSizeOrNull(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}

private fun String.toLocalPath(): String? {
    val value = trim()
    if (value.startsWith("file:")) {
        return NSURL(string = value).path ?: value.removePrefix("file://")
    }
    return value.takeIf { it.isNotBlank() }
}
