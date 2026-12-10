package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.features.livetv.ForkService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Cancellation awaits actual response/output closure before the caller deletes its temp. */
internal class OnDemandGenreDownload(private val calls: Call.Factory) {
    suspend fun get(publicUrl: String, target: File, maxBytes: Long, timeoutMs: Long, current: () -> Boolean) {
        val mapped = ForkService.dataUrl(publicUrl)
        val request = Request.Builder().url(mapped ?: publicUrl).header("Accept", "application/octet-stream")
            .header("Cache-Control", "no-cache")
            .apply { if (mapped != null) header(ForkService.HEADER, ForkService.appKey) }.build()
        val call = calls.newCall(request)
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        val retired = CompletableDeferred<Unit>()
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val responseOwner = AtomicReference<Response?>(null)
                continuation.invokeOnCancellation { call.cancel(); runCatching { responseOwner.getAndSet(null)?.close() } }
                try { call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        retired.complete(Unit)
                        if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                    }
                    override fun onResponse(call: Call, response: Response) {
                        responseOwner.set(response)
                        try {
                            val result = runCatching {
                                response.use {
                                    if (!continuation.isActive || !current()) throw IOException("Genre request retired")
                                    if (!response.isSuccessful) throw IOException("Genre source unavailable")
                                    val body = response.body ?: throw IOException("Genre source is empty")
                                    if (body.contentLength() > maxBytes) throw IOException("Genre download limit exceeded")
                                    body.byteStream().use { input -> target.outputStream().buffered().use { output ->
                                        val buffer = ByteArray(32 * 1024)
                                        var total = 0L
                                        while (true) {
                                            if (!continuation.isActive || !current()) throw IOException("Genre request retired")
                                            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes + 1 - total).toInt())
                                            if (count < 0) break
                                            total += count
                                            if (total > maxBytes) throw IOException("Genre download limit exceeded")
                                            output.write(buffer, 0, count)
                                        }
                                        check(total > 0) { "Genre source is empty" }
                                    } }
                                }
                            }
                            if (continuation.isActive) continuation.resumeWith(result)
                        } finally {
                            responseOwner.compareAndSet(response, null)
                            runCatching { response.close() }
                            retired.complete(Unit)
                        }
                    }
                }) } catch (failure: Exception) {
                    retired.complete(Unit)
                    if (continuation.isActive) continuation.resumeWith(Result.failure(failure))
                }
            }
        } finally { withContext(NonCancellable) { retired.await() } }
    }
}
