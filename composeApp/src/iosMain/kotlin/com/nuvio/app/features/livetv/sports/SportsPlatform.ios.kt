package com.nuvio.app.features.livetv.sports

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.countryCode
import platform.Foundation.create
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.precomposedStringWithCanonicalMapping

private val sportsHttpClient by lazy {
    HttpClient(Darwin) {
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 40_000
            connectTimeoutMillis = 12_000
            socketTimeoutMillis = 20_000
        }
    }
}

internal actual object SportsPlatform {
    actual suspend fun get(url: String, headers: Map<String, String>): String =
        getSportsFeedText(sportsHttpClient, url, headers)

    actual fun countryCode(): String =
        NSLocale.currentLocale().countryCode.orEmpty().uppercase()

    actual fun languageCode(): String =
        NSLocale.currentLocale().languageCode.orEmpty().lowercase().ifBlank { "en" }

    actual fun pause(ms: Long) {
        NSThread.sleepForTimeInterval(ms.coerceAtLeast(0L).toDouble() / 1_000.0)
    }

    @OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
    actual fun composeUnicode(text: String): String = NSString.create(string = text).precomposedStringWithCanonicalMapping

    actual fun foldAccents(text: String): String = SportsAccents.fold(text)
}

internal suspend fun getSportsFeedText(
    client: HttpClient,
    url: String,
    headers: Map<String, String>,
): String {
    val response = try {
        client.get(url) {
            header(HttpHeaders.Accept, "application/json")
            // ESPN can reject requests that claim to be a browser without behaving like one.
            // Let URLSession use its normal request identity unless a caller explicitly supplies a header.
            headers.forEach { (name, value) -> header(name, value) }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        val message = error.message
            ?.take(80)
            ?.ifBlank { null }
            ?: error::class.simpleName
            ?: "request failed"
        throw IllegalStateException(
            if (message.contains("timeout", ignoreCase = true)) "timed out" else message,
            error,
        )
    }

    if (!response.status.isSuccess()) {
        throw IllegalStateException("HTTP ${response.status.value}")
    }
    return response.bodyAsText().ifEmpty { throw IllegalStateException("empty answer") }
}
