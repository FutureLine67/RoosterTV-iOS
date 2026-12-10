package com.nuvio.app.features.livetv.record

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.memcpy
import kotlin.concurrent.Volatile

private const val RECORDING_CONNECT_TIMEOUT_SECONDS = 20.0
private const val RECORDING_READ_TIMEOUT_SECONDS = 45.0
private const val RECORDING_RESOURCE_TIMEOUT_SECONDS = 24.0 * 60.0 * 60.0
private const val RECORDING_STOP_POLL_MS = 250L
private const val MAX_PLAYLIST_BYTES = 8L * 1024L * 1024L
private const val STALKER_MEDIA_USER_AGENT =
    "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG250 stbapp ver: 2 rev: 250 Safari/533.3"
private val STALKER_MEDIA_HEADERS = listOf("Authorization", "Cookie", "SN", "X-User-Agent", "Origin", "Referer")

@OptIn(ExperimentalForeignApi::class)
internal object IosRecordingHttp {
    suspend fun download(
        url: String,
        headers: Map<String, String>,
        path: String,
        append: Boolean,
        shouldStop: () -> Boolean,
        mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?,
        onProgress: (Long) -> Unit,
    ) {
        val parent = path.substringBeforeLast('/', missingDelimiterValue = "")
        check(parent.isNotBlank() && NSFileManager.defaultManager.createDirectoryAtPath(parent, true, null, null)) {
            "The recording folder could not be created"
        }
        if (shouldStop()) return
        IosRecordingTransfer(
            url = url,
            headers = headers,
            mediaPolicy = mediaPolicy,
            targetPath = path,
            append = append,
            shouldStop = shouldStop,
            onProgress = onProgress,
        ).run()
    }

    suspend fun fetchTextAt(
        url: String,
        headers: Map<String, String>,
        mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?,
    ): Pair<String, String> {
        val result = IosRecordingTransfer(
            url = url,
            headers = headers,
            mediaPolicy = mediaPolicy,
            shouldStop = { false },
            onProgress = {},
        ).run()
        val text = result.text?.takeIf { it.isNotEmpty() } ?: error("The provider returned an empty playlist")
        return text to result.finalUrl
    }
}

private data class IosRecordingTransferResult(
    val finalUrl: String,
    val text: String?,
)

@OptIn(ExperimentalForeignApi::class)
private class IosRecordingTransfer(
    private val url: String,
    private val headers: Map<String, String>,
    private val mediaPolicy: com.nuvio.app.features.livetv.stalker.StalkerMediaPolicy?,
    private val targetPath: String? = null,
    private val append: Boolean = false,
    private val shouldStop: () -> Boolean,
    private val onProgress: (Long) -> Unit,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val result = CompletableDeferred<IosRecordingTransferResult>()
    private val textChunks = mutableListOf<ByteArray>()
    private var textLength = 0L
    private var session: NSURLSession? = null
    private var task: NSURLSessionDataTask? = null
    private var outputFile: CPointer<FILE>? = null
    private var responseCode: Int? = null
    private var finalUrl: String = url
    private var downloadBytes = if (append) localFileSize(targetPath.orEmpty()) else 0L
    private var requestError: Throwable? = null
    private var fileError: Throwable? = null
    @Volatile
    private var stopRequested = false
    private var secureMediaRequestStarted = url.startsWith("https://", ignoreCase = true)

    suspend fun run(): IosRecordingTransferResult {
        start()
        val stopMonitor = CoroutineScope(kotlin.coroutines.coroutineContext).launch {
            while (isActive && !result.isCompleted) {
                if (shouldStop()) {
                    stopRequested = true
                    task?.cancel()
                    return@launch
                }
                delay(RECORDING_STOP_POLL_MS)
            }
        }
        return try {
            result.await()
        } finally {
            stopMonitor.cancel()
            if (result.isCompleted) session?.finishTasksAndInvalidate() else session?.invalidateAndCancel()
        }
    }

    private fun start() {
        val nativeUrl = NSURL(string = url) ?: error("The recording address is invalid")
        val request = mutableRequest(nativeUrl).apply { setHTTPMethod("GET") }
        applyHeaders(request, url)

        val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
            timeoutIntervalForRequest = RECORDING_READ_TIMEOUT_SECONDS
            timeoutIntervalForResource = RECORDING_RESOURCE_TIMEOUT_SECONDS
            allowsCellularAccess = true
            allowsExpensiveNetworkAccess = true
            allowsConstrainedNetworkAccess = true
        }
        val queue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
        session = NSURLSession.sessionWithConfiguration(
            configuration = configuration,
            delegate = this,
            delegateQueue = queue,
        )
        task = requireNotNull(session).dataTaskWithRequest(request)
        task?.resume()
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val response = didReceiveResponse as? NSHTTPURLResponse
        val code = response?.statusCode?.toInt() ?: 200
        responseCode = code
        finalUrl = response?.URL?.absoluteString ?: dataTask.currentRequest?.URL?.absoluteString ?: url
        if (code !in 200..299) {
            requestError = RecordingHttpError(code)
            completionHandler(0L)
            return
        }

        if (targetPath != null) {
            outputFile = fopen(targetPath, if (append) "ab" else "wb")
            if (outputFile == null) {
                fileError = IllegalStateException("The recording file could not be opened")
                completionHandler(0L)
                return
            }
        }
        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        if (requestError != null || fileError != null) return
        val count = didReceiveData.length.toLong()
        if (targetPath == null) {
            if (textLength + count > MAX_PLAYLIST_BYTES) {
                fileError = IllegalStateException("The provider playlist is too large to read")
                dataTask.cancel()
                return
            }
            val chunk = ByteArray(count.toInt())
            if (chunk.isNotEmpty()) {
                chunk.usePinned { pinned ->
                    memcpy(pinned.addressOf(0), didReceiveData.bytes, count.convert())
                }
                textChunks += chunk
            }
            textLength += count
            return
        }

        val file = outputFile ?: run {
            fileError = IllegalStateException("The recording file could not be opened")
            dataTask.cancel()
            return
        }
        val written = fwrite(didReceiveData.bytes, 1.convert(), count.convert(), file).toLong()
        if (written != count) {
            fileError = IllegalStateException("The recording file could not be written")
            dataTask.cancel()
            return
        }
        downloadBytes += written
        try {
            onProgress(downloadBytes)
        } catch (failure: Throwable) {
            fileError = failure
            dataTask.cancel()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: platform.Foundation.NSURLRequest,
        completionHandler: (platform.Foundation.NSURLRequest?) -> Unit,
    ) {
        try {
            val redirectedUrl = newRequest.URL?.absoluteString ?: error("The provider redirected to an invalid address")
            if (mediaPolicy != null && secureMediaRequestStarted && !redirectedUrl.startsWith("https://", ignoreCase = true)) {
                error("A secure Stalker stream cannot redirect to an insecure address")
            }
            secureMediaRequestStarted = secureMediaRequestStarted || redirectedUrl.startsWith("https://", ignoreCase = true)
            val redirectedRequest = mutableRequest(requireNotNull(newRequest.URL)).apply { setHTTPMethod("GET") }
            val sourceUrl = task.currentRequest?.URL?.absoluteString ?: url
            applyHeaders(redirectedRequest, redirectedUrl, allowAuthorization = sameOrigin(sourceUrl, redirectedUrl))
            finalUrl = redirectedUrl
            completionHandler(redirectedRequest)
        } catch (failure: Throwable) {
            requestError = failure
            completionHandler(null)
            task.cancel()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: platform.Foundation.NSError?,
    ) {
        closeOutputFile()
        val failure = requestError ?: fileError
        when {
            failure != null -> result.completeExceptionally(failure)
            stopRequested -> result.complete(IosRecordingTransferResult(finalUrl, null))
            didCompleteWithError != null -> result.completeExceptionally(
                IllegalStateException(describe(didCompleteWithError)),
            )
            responseCode == null -> result.completeExceptionally(IllegalStateException("The provider did not return a response"))
            else -> {
                val text = if (targetPath == null) {
                    runCatching { concatenate(textChunks).decodeToString(throwOnInvalidSequence = true) }
                        .getOrNull()
                        ?: run {
                            result.completeExceptionally(IllegalStateException("The provider playlist could not be read"))
                            return
                        }
                } else {
                    null
                }
                result.complete(IosRecordingTransferResult(finalUrl, text))
            }
        }
    }

    private fun applyHeaders(request: NSMutableURLRequest, actualUrl: String, allowAuthorization: Boolean = true) {
        headers.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank() &&
                (allowAuthorization || !name.equals("Authorization", ignoreCase = true))
            ) {
                request.setValue(value, forHTTPHeaderField = name)
            }
        }
        val policy = mediaPolicy ?: return
        STALKER_MEDIA_HEADERS.forEach { request.setValue(null, forHTTPHeaderField = it) }
        request.setValue(STALKER_MEDIA_USER_AGENT, forHTTPHeaderField = "User-Agent")
        policy.headersFor(actualUrl).forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) request.setValue(value, forHTTPHeaderField = name)
        }
    }

    private fun mutableRequest(url: NSURL): NSMutableURLRequest = NSMutableURLRequest(
        uRL = url,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = RECORDING_CONNECT_TIMEOUT_SECONDS,
    ).apply {
        setHTTPMethod("GET")
        setAllowsCellularAccess(true)
        setAllowsExpensiveNetworkAccess(true)
        setAllowsConstrainedNetworkAccess(true)
    }

    private fun closeOutputFile() {
        outputFile?.let { file ->
            if (fflush(file) != 0 && fileError == null) {
                fileError = IllegalStateException("The recording file could not be written")
            }
            fclose(file)
        }
        outputFile = null
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun localFileSize(path: String): Long {
    val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    return (attributes?.get("NSFileSize") as? Number)?.toLong() ?: 0L
}

private fun sameOrigin(first: String, second: String): Boolean {
    val firstUrl = NSURL(string = first) ?: return false
    val secondUrl = NSURL(string = second) ?: return false
    val firstScheme = firstUrl.scheme?.lowercase() ?: return false
    val secondScheme = secondUrl.scheme?.lowercase() ?: return false
    val firstHost = firstUrl.host?.lowercase() ?: return false
    val secondHost = secondUrl.host?.lowercase() ?: return false
    val firstPort = firstUrl.port?.longLongValue ?: if (firstScheme == "https") 443L else 80L
    val secondPort = secondUrl.port?.longLongValue ?: if (secondScheme == "https") 443L else 80L
    return firstScheme == secondScheme && firstHost == secondHost && firstPort == secondPort
}

private fun concatenate(chunks: List<ByteArray>): ByteArray {
    val result = ByteArray(chunks.sumOf { it.size })
    var offset = 0
    chunks.forEach { chunk ->
        chunk.copyInto(result, offset)
        offset += chunk.size
    }
    return result
}

private fun describe(error: platform.Foundation.NSError): String =
    if (error.domain != "NSURLErrorDomain") {
        "The recording connection could not be opened"
    } else {
        when (error.code.toInt()) {
            -1003 -> "Couldn't find the provider's server"
            -1001 -> "The provider stopped sending (timeout)"
            -1004, -1005, -1009 -> "Couldn't connect to the provider's server"
            else -> "The recording connection could not be opened"
        }
    }
