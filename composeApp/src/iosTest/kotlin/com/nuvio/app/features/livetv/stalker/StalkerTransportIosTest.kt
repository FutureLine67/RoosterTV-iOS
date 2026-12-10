package com.nuvio.app.features.livetv.stalker

import com.nuvio.stalker.StalkerError
import com.nuvio.stalker.StalkerException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StalkerTransportIosTest {
    @Test
    fun portalRedirectsKeepHeadersOnlyOnTheSameOrigin() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            if (requests.size == 1) {
                respond(
                    ByteReadChannel(ByteArray(0)),
                    HttpStatusCode.Found,
                    headersOf(HttpHeaders.Location, "/c/redirect.php"),
                )
            } else {
                respond(ByteReadChannel("{\"js\":[]}".encodeToByteArray()), HttpStatusCode.OK)
            }
        }
        val client = testClient(engine)
        try {
            val transport = IosStalkerPortalTransport(client, client) { IOS_DIRECT_STALKER_ROUTE }
            val response = transport.get(
                "https://portal.example/c/portal.php",
                mapOf(HttpHeaders.Cookie to "mac=fixture"),
                IOS_DIRECT_STALKER_ROUTE,
            )
            assertEquals(200, response.status)
            assertEquals("{\"js\":[]}", response.body)
            assertEquals("mac=fixture", requests[1].headers[HttpHeaders.Cookie])
            assertEquals("/c/redirect.php", io.ktor.http.Url(response.finalUrl!!).encodedPath)
        } finally {
            client.close()
        }
    }

    @Test
    fun portalRedirectToAnotherOriginIsRejectedBeforeFollowingIt() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            respond(
                ByteReadChannel(ByteArray(0)),
                HttpStatusCode.Found,
                headersOf(HttpHeaders.Location, "https://other.example/steal"),
            )
        }
        val client = testClient(engine)
        try {
            val transport = IosStalkerPortalTransport(client, client) { IOS_DIRECT_STALKER_ROUTE }
            val failure = assertFailsWith<StalkerException> {
                transport.get("https://portal.example/portal.php", mapOf(HttpHeaders.Cookie to "fixture"), IOS_DIRECT_STALKER_ROUTE)
            }
            assertEquals(StalkerError.INVALID_RESPONSE, failure.error)
            assertEquals(1, requests.size)
        } finally {
            client.close()
        }
    }

    @Test
    fun portalBodyLimitIsEnforcedWhileReading() = runBlocking {
        val failure = assertFailsWith<StalkerException> {
            readIosStalkerBody(ByteReadChannel("12345".encodeToByteArray()), maxBytes = 4)
        }
        assertEquals(StalkerError.TOO_LARGE, failure.error)
    }

    @Test
    fun guideRowsAreDecodedIncrementallyWithAliasesAndUnicode() = runBlocking {
        val body = """{"js":{"data":{"10":{"epg":[{"ch_id":"10","id":"p1","name":"Équipe 東京","title":"ignored","start_timestamp":1700000000,"stop_timestamp":"1700003600","descr":"Line one\nLine two","mark_archive":"1","unused":{"nested":[1,2,3]}}]}}}}"""
        val rows = mutableListOf<Pair<String?, com.nuvio.stalker.StalkerGuideRow>>()
        val error = IosStalkerGuideReader.read(ByteReadChannel(body.encodeToByteArray())) { channel, row -> rows += channel to row }
        assertNull(error)
        assertEquals(1, rows.size)
        assertEquals("10", rows.single().first)
        assertEquals("Équipe 東京", rows.single().second.title)
        assertEquals("Line one\nLine two", rows.single().second.description)
        assertEquals(true, rows.single().second.archive)
    }

    @Test
    fun guideParserPreservesProtocolErrorsAndCancellation() = runBlocking {
        assertEquals(
            StalkerError.AUTHENTICATION_FAILED,
            IosStalkerGuideReader.read(ByteReadChannel("{\"js\":{\"error\":\"Token expired\"}}".encodeToByteArray())) { _, _ -> },
        )
        assertEquals(
            StalkerError.INVALID_RESPONSE,
            IosStalkerGuideReader.read(ByteReadChannel("{\"js\":[".encodeToByteArray())) { _, _ -> },
        )
        assertFailsWith<CancellationException> {
            IosStalkerGuideReader.read(ByteReadChannel("{\"js\":[{}]}".encodeToByteArray())) { _, _ ->
                throw CancellationException("fixture cancellation")
            }
        }
        Unit
    }

    @Test
    fun extensionlessGuideProbeUsesHeadThenAnEightKibibyteRange() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            if (request.method == HttpMethod.Head) {
                respond(
                    ByteReadChannel(ByteArray(0)),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                )
            } else {
                respond(
                    ByteReadChannel("#EXTM3U\n#EXT-X-ENDLIST\n".encodeToByteArray()),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                )
            }
        }
        val client = testClient(engine)
        try {
            assertEquals("hls", probeIosStalkerStreamType("https://portal.example/play.php?id=fixture", { emptyMap() }, client))
            assertEquals(listOf(HttpMethod.Head, HttpMethod.Get), requests.map { it.method })
            assertEquals("bytes=0-8191", requests[1].headers[HttpHeaders.Range])
        } finally {
            client.close()
        }
    }

    @Test
    fun mediaProbeDoesNotFollowAnHttpsDowngrade() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            respond(
                ByteReadChannel(ByteArray(0)),
                HttpStatusCode.Found,
                headersOf(HttpHeaders.Location, "http://portal.example/plain"),
            )
        }
        val client = testClient(engine)
        try {
            assertNull(probeIosStalkerStreamType("https://portal.example/play.php", { emptyMap() }, client))
            assertEquals(1, requests.size)
        } finally {
            client.close()
        }
    }

    @Test
    fun knownStreamExtensionsSkipProbingAndTunnelInterfacesFailClosed() = runBlocking {
        val engine = MockEngine { error("Known stream paths must not issue a request") }
        val client = testClient(engine)
        try {
            assertEquals("hls", probeIosStalkerStreamType("https://portal.example/live.m3u8", { emptyMap() }, client))
        } finally {
            client.close()
        }
        assertEquals(IOS_DIRECT_STALKER_ROUTE, iosStalkerRouteForInterfaces(listOf("lo0", "en0")))
        assertNull(iosStalkerRouteForInterfaces(listOf("en0", "utun4")))
        assertTrue(iosStalkerUrlsUseSameRoute("http://portal.example/portal.php", "https://cdn.example/live"))
        assertTrue(!iosStalkerUrlsUseSameRoute("file:///private/portal.php", "https://cdn.example/live"))
    }

    private fun testClient(engine: MockEngine): HttpClient =
        HttpClient(engine) {
            expectSuccess = false
            followRedirects = false
            install(HttpTimeout) {}
        }
}
