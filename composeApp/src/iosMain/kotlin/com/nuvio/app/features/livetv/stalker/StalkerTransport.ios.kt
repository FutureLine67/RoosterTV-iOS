package com.nuvio.app.features.livetv.stalker

import com.nuvio.stalker.StalkerError
import com.nuvio.stalker.StalkerException
import com.nuvio.stalker.StalkerGuideHttpResponse
import com.nuvio.stalker.StalkerGuideRow
import com.nuvio.stalker.StalkerHttpResponse
import com.nuvio.stalker.StalkerWire
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSURL

private const val PORTAL_BODY_LIMIT = 32 * 1024 * 1024
private const val BODY_READ_CHUNK = 16 * 1024
private const val PROBE_BODY_LIMIT = 8 * 1024
private const val PROBE_TIMEOUT_MS = 1_200L
private const val MAX_MEDIA_REDIRECTS = 20
private const val STALKER_MEDIA_USER_AGENT = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG250 stbapp ver: 2 rev: 250 Safari/533.3"

private val portalHttpClient by lazy { createStalkerHttpClient(requestTimeout = 65_000L) }
private val guideHttpClient by lazy { createStalkerHttpClient(requestTimeout = null) }
private val mediaHttpClient by lazy { createStalkerHttpClient(requestTimeout = PROBE_TIMEOUT_MS) }

private fun createStalkerHttpClient(requestTimeout: Long?): HttpClient = HttpClient(Darwin) {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) {
        connectTimeoutMillis = 20_000
        socketTimeoutMillis = 30_000
        requestTimeout?.let { requestTimeoutMillis = it }
    }
}

internal class IosStalkerPortalTransport(
    private val portalClient: HttpClient,
    private val guideClient: HttpClient,
    private val currentRouteIdentity: suspend () -> String,
) {
    private data class Reply<T>(
        val status: Int,
        val url: String,
        val location: String?,
        val value: T?,
    )

    suspend fun get(url: String, headers: Map<String, String>, route: String): StalkerHttpResponse {
        val reply = portalGet(url, headers, route, streaming = false) { response ->
            readIosStalkerBody(response.bodyAsChannel())
        }
        return StalkerHttpResponse(reply.status, reply.value.orEmpty(), finalUrl = reply.url)
    }

    suspend fun guide(
        url: String,
        headers: Map<String, String>,
        route: String,
        onRow: (String?, StalkerGuideRow) -> Unit,
    ): StalkerGuideHttpResponse {
        val reply = portalGet(url, headers, route, streaming = true) { response ->
            val channel = response.bodyAsChannel()
            try {
                IosStalkerGuideReader.read(channel, onRow)
            } finally {
                channel.cancel()
            }
        }
        return StalkerGuideHttpResponse(reply.status, reply.value, reply.url)
    }

    private suspend fun <T> portalGet(
        url: String,
        headers: Map<String, String>,
        route: String,
        streaming: Boolean,
        read: suspend (HttpResponse) -> T,
    ): Reply<T> {
        val origin = parsePortalUrl(url, StalkerError.INVALID_CONFIG)
        var target = fragmentless(origin)
        repeat(6) { redirects ->
            if (currentRouteIdentity() != route) throw StalkerException(StalkerError.STALE_SESSION)
            val client = if (streaming) guideClient else portalClient
            val reply = try {
                client.prepareRequest {
                    url(target)
                    method = HttpMethod.Get
                    headers.forEach { (name, value) -> header(name, value) }
                }.execute { response ->
                    val status = response.status.value
                    val location = response.headers[HttpHeaders.Location]
                    val finalUrl = response.call.request.url.toString()
                    val redirect = status in REDIRECT_STATUS_CODES
                    val value = if (!redirect && (!streaming || status in 200..299)) {
                        read(response)
                    } else {
                        response.bodyAsChannel().cancel()
                        null
                    }
                    Reply(status, finalUrl, location, value)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: StalkerException) {
                throw failure
            } catch (failure: StalkerRoutingException) {
                throw failure
            } catch (failure: StalkerRouteMismatchException) {
                throw failure
            } catch (_: Exception) {
                throw StalkerException(StalkerError.NETWORK)
            }
            if (currentRouteIdentity() != route) throw StalkerException(StalkerError.STALE_SESSION)
            if (reply.status in REDIRECT_STATUS_CODES) {
                val next = reply.location?.let { resolveIosRedirect(target, it, StalkerError.INVALID_RESPONSE) }
                    ?: throw StalkerException(StalkerError.INVALID_RESPONSE)
                if (redirects == 5 || !StalkerWire.sameOrigin(origin, StalkerWire.httpUrl(next, StalkerError.INVALID_RESPONSE))) {
                    throw StalkerException(StalkerError.INVALID_RESPONSE)
                }
                target = next
            } else {
                return reply
            }
        }
        throw StalkerException(StalkerError.INVALID_RESPONSE)
    }
}

internal actual suspend fun stalkerRouteIdentity(): String = currentIosStalkerRouteIdentity()

internal actual suspend fun stalkerHttpGet(
    url: String,
    headers: Map<String, String>,
    route: String,
): StalkerHttpResponse = iosStalkerPortalTransport().get(url, headers, route)

internal actual suspend fun stalkerHttpGuide(
    url: String,
    headers: Map<String, String>,
    route: String,
    onRow: (String?, StalkerGuideRow) -> Unit,
): StalkerGuideHttpResponse = iosStalkerPortalTransport().guide(url, headers, route, onRow)

internal actual suspend fun stalkerCheckMediaRoute(url: String, route: String, portalUrl: String) {
    try {
        StalkerWire.httpUrl(url, StalkerError.LINK_UNAVAILABLE)
    } catch (failure: StalkerException) {
        throw failure
    }
    if (!iosStalkerUrlsUseSameRoute(portalUrl, url)) throw StalkerRouteMismatchException()
    if (currentIosStalkerRouteIdentity() != route) throw StalkerException(StalkerError.STALE_SESSION)
}

internal actual fun stalkerCheckRouteNow(route: String, portalUrl: String?, actualUrl: String) {
    checkIosStalkerRoute(route, portalUrl, actualUrl)
}

internal actual suspend fun stalkerProbeStreamType(url: String, policy: StalkerMediaPolicy): String? =
    probeIosStalkerStreamType(url, policy::headersFor, mediaHttpClient)

private val stalkerTransport by lazy {
    IosStalkerPortalTransport(portalHttpClient, guideHttpClient, ::currentIosStalkerRouteIdentity)
}

private fun iosStalkerPortalTransport(): IosStalkerPortalTransport = stalkerTransport

internal suspend fun readIosStalkerBody(channel: ByteReadChannel, maxBytes: Int = PORTAL_BODY_LIMIT): String {
    val body = IosStalkerBodyBuffer(maxBytes)
    val chunk = ByteArray(BODY_READ_CHUNK)
    try {
        while (true) {
            val count = channel.readAvailable(chunk, 0, chunk.size)
            if (count < 0) break
            if (count == 0) continue
            body.append(chunk, count)
        }
    } catch (failure: Throwable) {
        channel.cancel()
        throw failure
    }
    return body.toByteArray().decodeToString()
}

private class IosStalkerBodyBuffer(private val maxBytes: Int) {
    private var bytes = ByteArray(minOf(BODY_READ_CHUNK, maxBytes))
    private var size = 0

    fun append(value: ByteArray, count: Int) {
        if (count > maxBytes - size) throw StalkerException(StalkerError.TOO_LARGE)
        val targetSize = size + count
        if (targetSize > bytes.size) {
            var capacity = maxOf(1, bytes.size)
            while (capacity < targetSize) capacity = minOf(maxBytes, capacity * 2)
            bytes = bytes.copyOf(capacity)
        }
        value.copyInto(bytes, size, 0, count)
        size = targetSize
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)
}

internal suspend fun probeIosStalkerStreamType(
    url: String,
    headersFor: (String) -> Map<String, String>,
    client: HttpClient,
): String? {
    val path = runCatching { StalkerWire.httpUrl(url).encodedPath.lowercase() }.getOrNull() ?: return null
    if (path.endsWith(".m3u8")) return "hls"
    if (path.endsWith(".mpd")) return "dash"
    if (KNOWN_MEDIA_EXTENSIONS.any(path::endsWith)) return null

    return withTimeoutOrNull(PROBE_TIMEOUT_MS) {
        try {
            val head = mediaRequest(client, url, HttpMethod.Head, null, headersFor)
            val headType = if (head.status in 200..299) streamType(head.contentType) else null
            if (headType != null) return@withTimeoutOrNull headType
            val mayTryGet = (head.status in 200..299 && !isProgressiveType(head.contentType)) || head.status in setOf(403, 405, 501)
            if (!mayTryGet) return@withTimeoutOrNull null

            val get = mediaRequest(client, url, HttpMethod.Get, "bytes=0-8191", headersFor)
            if (get.status !in 200..299) null
            else streamType(get.contentType) ?: if (isProgressiveType(get.contentType)) null else sniffStreamType(get.prefix.orEmpty())
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            null
        }
    }
}

private data class IosMediaResponse(
    val status: Int,
    val contentType: String?,
    val location: String?,
    val prefix: String?,
)

private suspend fun mediaRequest(
    client: HttpClient,
    url: String,
    method: HttpMethod,
    range: String?,
    headersFor: (String) -> Map<String, String>,
): IosMediaResponse {
    var target = fragmentless(StalkerWire.httpUrl(url, StalkerError.LINK_UNAVAILABLE))
    var secureSeen = false
    for (redirects in 0..MAX_MEDIA_REDIRECTS) {
        val parsed = StalkerWire.httpUrl(target, StalkerError.LINK_UNAVAILABLE)
        if (parsed.protocol.name == "https") secureSeen = true
        else if (secureSeen) throw StalkerException(StalkerError.LINK_UNAVAILABLE)

        val mediaHeaders = headersFor(target)
        val response = client.prepareRequest {
            url(target)
            this.method = method
            header(HttpHeaders.UserAgent, STALKER_MEDIA_USER_AGENT)
            range?.let { header(HttpHeaders.Range, it) }
            mediaHeaders.forEach { (name, value) ->
                headers.remove(name)
                header(name, value)
            }
            timeout { requestTimeoutMillis = PROBE_TIMEOUT_MS }
        }.execute { reply ->
            val status = reply.status.value
            val contentType = reply.headers[HttpHeaders.ContentType]
            val location = reply.headers[HttpHeaders.Location]
            if (status in REDIRECT_STATUS_CODES && location != null) {
                reply.bodyAsChannel().cancel()
                IosMediaResponse(status, contentType, location, null)
            } else {
                val channel = reply.bodyAsChannel()
                val prefix = try {
                    if (method == HttpMethod.Get && status in 200..299 && streamType(contentType) == null && !isProgressiveType(contentType)) {
                        readIosStalkerProbePrefix(channel)
                    } else null
                } finally {
                    channel.cancel()
                }
                IosMediaResponse(status, contentType, null, prefix)
            }
        }
        headersFor(target)

        val location = response.location ?: return response
        if (redirects == MAX_MEDIA_REDIRECTS) throw StalkerException(StalkerError.LINK_UNAVAILABLE)
        target = resolveIosRedirect(target, location, StalkerError.LINK_UNAVAILABLE)
            ?: throw StalkerException(StalkerError.LINK_UNAVAILABLE)
    }
    throw StalkerException(StalkerError.LINK_UNAVAILABLE)
}

internal suspend fun readIosStalkerProbePrefix(channel: ByteReadChannel, maxBytes: Int = PROBE_BODY_LIMIT): String {
    val bytes = ByteArray(maxBytes)
    var size = 0
    while (size < maxBytes) {
        val count = channel.readAvailable(bytes, size, maxBytes - size)
        if (count < 0) break
        if (count == 0) continue
        size += count
    }
    return bytes.copyOf(size).decodeToString()
}

private fun streamType(contentType: String?): String? = when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
    "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> "hls"
    "application/dash+xml" -> "dash"
    else -> null
}

private fun isProgressiveType(contentType: String?): Boolean =
    contentType?.substringBefore(';')?.trim()?.lowercase() in PROGRESSIVE_MEDIA_TYPES

private fun sniffStreamType(value: String): String? {
    val text = value.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    return when {
        text.startsWith("#EXTM3U") -> "hls"
        text.contains("<MPD") && (text.startsWith("<?xml") || text.startsWith("<MPD")) -> "dash"
        else -> null
    }
}

private fun parsePortalUrl(value: String, error: StalkerError): Url {
    val parsed = try {
        StalkerWire.httpUrl(value, error)
    } catch (failure: StalkerException) {
        throw failure
    }
    if (parsed.fragment.isNotEmpty()) throw StalkerException(error)
    return parsed
}

private fun fragmentless(url: Url): String = URLBuilder(url).apply { fragment = "" }.buildString()

private fun resolveIosRedirect(base: String, location: String, error: StalkerError): String? {
    if (location.isBlank()) return null
    val baseUrl = NSURL.URLWithString(base) ?: return null
    val resolved = NSURL.URLWithString(location, relativeToURL = baseUrl)?.absoluteURL?.absoluteString ?: return null
    val parsed = try {
        StalkerWire.httpUrl(resolved, error)
    } catch (_: StalkerException) {
        return null
    }
    if (parsed.fragment.isNotEmpty()) return null
    return fragmentless(parsed)
}

private val KNOWN_MEDIA_EXTENSIONS = listOf(
    ".ts", ".m2ts", ".mp4", ".mkv", ".webm", ".mov", ".avi", ".mpg", ".mpeg", ".m4v", ".m4s", ".flv",
    ".mp3", ".aac", ".flac",
)

private val PROGRESSIVE_MEDIA_TYPES = setOf(
    "video/mp2t", "video/mpeg", "video/mp4", "application/mp4", "video/x-matroska", "video/webm", "video/quicktime", "video/x-msvideo", "video/x-flv",
    "audio/mpeg", "audio/mp4", "audio/aac", "audio/flac", "audio/ogg", "video/ogg", "application/ogg",
)

private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
