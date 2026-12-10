package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import com.nuvio.app.features.addons.AddonHttpClientProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal actual suspend fun fetchScopedAddonCatalogText(url: String): String = scopedAddonText(url, API_RESPONSE_MAX_BYTES)

internal actual suspend fun fetchScopedAddonArtworkText(url: String): String = scopedAddonText(url, ON_DEMAND_ARTWORK_RESPONSE_BYTES)

private suspend fun scopedAddonText(url: String, maxBytes: Int): String {
    // Use the exact existing client, retaining its cache, DNS, proxy, redirects, interceptors
    // and platform/VPN routing. Only this owned call gets the catalog source's deadline.
    val call = AddonHttpClientProvider.get().newCall(Request.Builder().url(url).header("Accept", "application/json").build())
    call.timeout().timeout(8, TimeUnit.SECONDS)
    return suspendCancellableCoroutine { continuation ->
        val responseOwner = AtomicReference<Response?>(null)
        continuation.invokeOnCancellation {
            call.cancel()
            runCatching { responseOwner.getAndSet(null)?.close() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                responseOwner.set(response)
                val result = runCatching {
                    response.use {
                        if (!continuation.isActive) throw IOException("Catalog search was cancelled")
                        if (!response.isSuccessful) throw IOException("Catalog source returned HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Catalog source returned no content")
                        if (maxBytes < API_RESPONSE_MAX_BYTES && body.contentLength() > maxBytes) throw IOException("Catalog response is too large")
                        val bytes = ByteArrayOutputStream(16 * 1024)
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8 * 1024)
                            while (true) {
                                if (!continuation.isActive) throw IOException("Catalog search was cancelled")
                                val count = input.read(buffer, 0, minOf(buffer.size, maxBytes + 1 - bytes.size()))
                                if (count < 0) break
                                bytes.write(buffer, 0, count)
                                if (bytes.size() > maxBytes) throw IOException("Catalog response is too large")
                            }
                        }
                        bytes.toByteArray().toString(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                            .takeIf { it.isNotBlank() } ?: throw IOException("Catalog source returned no content")
                    }
                }
                responseOwner.compareAndSet(response, null)
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }
}
