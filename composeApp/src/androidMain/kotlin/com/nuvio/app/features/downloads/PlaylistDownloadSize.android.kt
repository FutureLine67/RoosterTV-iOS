package com.nuvio.app.features.downloads

import com.nuvio.vpn.android.VpnHttpClient
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

private val previewClient by lazy {
    VpnHttpClient.wrap(downloadHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build())
}

private val redirectCodes = setOf(300, 301, 302, 303, 307, 308)
private val oneByteRange = Regex("bytes\\s+0-0/([0-9]+)", RegexOption.IGNORE_CASE)

internal actual suspend fun probePlaylistDownloadSize(
    url: String,
    headers: Map<String, String>,
    estimatedBytes: Long?,
): PlaylistDownloadSize? = probeAndroidPlaylistDownloadSize(previewClient, url, headers, estimatedBytes)

internal suspend fun probeAndroidPlaylistDownloadSize(
    calls: Call.Factory,
    url: String,
    headers: Map<String, String>,
    estimatedBytes: Long?,
): PlaylistDownloadSize? {
    val origin = url.toHttpUrlOrNull() ?: return null
    if (isUnsupportedPlaylistFile(origin, null)) return null

    val head = withTimeoutOrNull(1_500L) { fetchSizeHeaders(calls, origin, headers, head = true) }
    val result = if (head?.bytes != null || head?.unsupported == true) head else {
        withTimeoutOrNull(2_500L) { fetchSizeHeaders(calls, origin, headers, head = false) }
    }
    if (result?.unsupported == true) return null
    result?.bytes?.let { return PlaylistDownloadSize(it, estimated = false) }
    return estimatedBytes?.takeIf { it > 0L }?.let { PlaylistDownloadSize(it, estimated = true) }
}

private data class SizeHeaders(val bytes: Long? = null, val unsupported: Boolean = false)

private suspend fun fetchSizeHeaders(
    calls: Call.Factory,
    origin: HttpUrl,
    headers: Map<String, String>,
    head: Boolean,
): SizeHeaders? {
    var target = origin
    try {
        repeat(11) {
            if (isUnsupportedPlaylistFile(target, null)) return SizeHeaders(unsupported = true)
            val request = Request.Builder().url(target).apply {
                if (origin.sameDownloadOrigin(target)) headers.forEach { (key, value) ->
                    if (!key.equals("Range", true) && !key.equals("If-Range", true)) header(key, value)
                }
                header("Accept-Encoding", "identity")
                if (head) this.head() else header("Range", "bytes=0-0")
            }.build()
            // Using the protected factory for each redirect preserves the VPN policy for its host.
            val reply = calls.newCall(request).readSizeHeaders()
            if (reply.code in redirectCodes) {
                val next = reply.headers["Location"]?.let(target::resolve) ?: return null
                if (target.isHttps && !next.isHttps) return SizeHeaders(unsupported = true)
                target = next
            } else {
                if (reply.code != 200 && (head || reply.code != 206)) return null
                if (isUnsupportedPlaylistFile(target, reply.headers["Content-Type"])) return SizeHeaders(unsupported = true)
                val encoding = reply.headers["Content-Encoding"]
                if (encoding != null && !encoding.equals("identity", true)) return null
                val range = reply.headers["Content-Range"]
                val bytes = if (reply.code == 206) {
                    range?.trim()?.let(oneByteRange::matchEntire)?.groupValues?.get(1)?.toLongOrNull()
                } else if (range == null) reply.headers["Content-Length"]?.trim()?.toLongOrNull() else null
                return SizeHeaders(bytes?.takeIf { it > 0L })
            }
        }
    } catch (_: IOException) {
        return null
    }
    return null
}

private data class PreviewReply(val code: Int, val headers: Headers)

private suspend fun Call.readSizeHeaders(): PreviewReply = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val reply = PreviewReply(response.code, response.headers)
            // A server may ignore Range and start serving the full file. Do not read it.
            call.cancel()
            response.close()
            if (continuation.isActive) continuation.resume(reply)
        }
    })
}
