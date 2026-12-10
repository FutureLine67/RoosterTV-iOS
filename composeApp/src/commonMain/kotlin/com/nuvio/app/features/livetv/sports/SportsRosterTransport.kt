package com.nuvio.app.features.livetv.sports

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import com.nuvio.app.features.livetv.ForkService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import kotlinx.coroutines.withTimeoutOrNull

/** The app's common HTTP client: streaming limits and cancellation work on Android and iOS. */
internal class SportsRosterTransport(private val client: HttpClient) {
    suspend fun get(name: String, maxBytes: Int): String = withTimeoutOrNull(8_000) {
        require(name == "index.json" || Regex("""\d{1,12}\.json""").matches(name))
        val publicUrl = SportsFeeds.DATA_URL + "sportsdb/players/" + name
        val mapped = ForkService.dataUrl(publicUrl)
        client.prepareGet(mapped ?: publicUrl) {
            header("Accept", "application/json")
            header("User-Agent", "NuvioPlusIPTV")
            if (mapped != null) header(ForkService.HEADER, ForkService.appKey)
            timeout { requestTimeoutMillis = 8_000; connectTimeoutMillis = 5_000; socketTimeoutMillis = 8_000 }
        }.execute { response ->
            check(response.status.value in 200..299) { "Roster unavailable" }
            readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), maxBytes)
        }
    } ?: error("Roster timed out")

    companion object {
        val shared by lazy { SportsRosterTransport(createApiHttpClient()) }
    }
}
