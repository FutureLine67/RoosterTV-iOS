package com.nuvio.app.features.downloads

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistDownloadSizeTest {
    private val client = OkHttpClient.Builder().followRedirects(false).build()

    @Test
    fun lengthFromHeadWinsOverAnEstimate(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Length", "10000000000"))
            val size = probeAndroidPlaylistDownloadSize(client, server.url("/movie.mp4").toString(), emptyMap(), 100)

            assertEquals(PlaylistDownloadSize(10_000_000_000L, estimated = false), size)
            assertEquals("HEAD", server.takeRequest().method)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun readsTotalFromOneByteRangeWhenHeadIsRejected(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setResponseCode(206).setBody("x")
                .setHeader("Content-Type", "video/mp4").setHeader("Content-Range", "bytes 0-0/500000"))
            val size = probeAndroidPlaylistDownloadSize(client, server.url("/episode.mp4").toString(), emptyMap(), null)

            assertEquals(PlaylistDownloadSize(500_000L, estimated = false), size)
            assertEquals("HEAD", server.takeRequest().method)
            val range = server.takeRequest()
            assertEquals("GET", range.method)
            assertEquals("bytes=0-0", range.getHeader("Range"))
            assertEquals("identity", range.getHeader("Accept-Encoding"))
        }
    }

    @Test
    fun aFullResponseToRangeReturnsBeforeReadingItsBody(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setBody("video").setHeader("Content-Type", "video/mp4")
                .setBodyDelay(2, TimeUnit.SECONDS))
            val size = withTimeout(1_000L) {
                probeAndroidPlaylistDownloadSize(client, server.url("/movie.mp4").toString(), emptyMap(), null)
            }

            assertEquals(PlaylistDownloadSize(5L, estimated = false), size)
        }
    }

    @Test
    fun redirectsDoNotForwardProviderHeadersOutsideTheirOrigin(): Unit = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/same-origin"))
                origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/video")))
                cdn.enqueue(MockResponse().setHeader("Content-Length", "10000"))
                val size = probeAndroidPlaylistDownloadSize(
                    client, origin.url("/movie.mp4").toString(), mapOf("Authorization" to "Bearer test", "User-Agent" to "provider test"), null,
                )

                assertEquals(PlaylistDownloadSize(10_000L, estimated = false), size)
                assertEquals("Bearer test", origin.takeRequest().getHeader("Authorization"))
                assertEquals("Bearer test", origin.takeRequest().getHeader("Authorization"))
                val redirected = cdn.takeRequest()
                assertNull(redirected.getHeader("Authorization"))
                assertTrue(redirected.getHeader("User-Agent") != "provider test")
            }
        }
    }

    @Test
    fun suggestsOnlyAnEstimateForUnknownSizeAndNoneForAManifest(): Unit = runBlocking {
        MockWebServer().use { server ->
            val url = server.url("/media").toString()
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setResponseCode(206).setBody("x").setHeader("Content-Range", "bytes 1-1/999"))
            assertEquals(PlaylistDownloadSize(99, estimated = true), probeAndroidPlaylistDownloadSize(client, url, emptyMap(), 99))

            server.enqueue(MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setHeader("Content-Length", "52"))
            assertNull(probeAndroidPlaylistDownloadSize(client, url, emptyMap(), 99))
            assertNull(probeAndroidPlaylistDownloadSize(client, server.url("/stream.mpd").toString(), emptyMap(), 99))
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun closingPreviewCancelsTheCallBeforeTryingRange(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val check = async {
                probeAndroidPlaylistDownloadSize(client, server.url("/movie.mp4").toString(), emptyMap(), null)
            }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) })
            withTimeout(1_000L) { check.cancelAndJoin() }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun metadataEstimateUsesBitsAndRejectsMissingOrOverflowingValues() {
        assertEquals(2_250_000_000L, estimatePlaylistDownloadBytes(5_000, 3_600))
        assertNull(estimatePlaylistDownloadBytes(2_000, null))
        assertNull(estimatePlaylistDownloadBytes(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
