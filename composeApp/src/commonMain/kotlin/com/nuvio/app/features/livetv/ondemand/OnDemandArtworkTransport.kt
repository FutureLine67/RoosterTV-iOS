package com.nuvio.app.features.livetv.ondemand

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import kotlinx.coroutines.withTimeout

/** Common streaming transport for the new iOS artwork path, injectable for boundary tests. */
internal class OnDemandArtworkTransport(private val client: HttpClient) {
    suspend fun get(url: String): String = withTimeout(8_000) {
        require(url.startsWith("https://", true) || url.startsWith("http://", true))
        client.prepareGet(url) {
            header("Accept", "application/json")
            timeout { requestTimeoutMillis = 8_000; connectTimeoutMillis = 5_000; socketTimeoutMillis = 8_000 }
        }.execute { response ->
            check(response.status.value in 200..299) { "Artwork source unavailable" }
            readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), ON_DEMAND_ARTWORK_RESPONSE_BYTES)
                .also { check(it.isNotBlank()) { "Artwork source returned no content" } }
        }
    }

    companion object {
        // Match the existing Darwin addon client's redirect behavior for this new iOS path.
        val shared by lazy { OnDemandArtworkTransport(createApiHttpClient().config { followRedirects = true }) }
    }
}
