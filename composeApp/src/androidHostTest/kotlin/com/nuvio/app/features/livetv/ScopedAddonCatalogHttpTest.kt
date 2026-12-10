package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsSnapshot
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.fetchScopedAddonCatalogText
import com.nuvio.app.features.livetv.ondemand.onDemandCatalogSearch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerCatalog
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Cache
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Real production transport and local sockets, without mocking the suspending fetch function. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScopedAddonCatalogHttpTest {
    @get:Rule val temporary = TemporaryFolder()
    private val profile = MutableStateFlow(1)
    private val calls = ConcurrentLinkedQueue<Call>()
    private val bodyReads = AtomicInteger()
    private lateinit var original: OkHttpClient
    private lateinit var client: OkHttpClient

    @Before fun setup() {
        original = AddonHttpClientProvider.get()
        client = original.newBuilder().connectionPool(ConnectionPool()).dispatcher(Dispatcher()).eventListener(object : EventListener() {
            override fun callStart(call: Call) { calls += call }
            override fun responseBodyStart(call: Call) { bodyReads.incrementAndGet() }
        }).build()
        mockkObject(AddonHttpClientProvider, LiveTvPreferences, ProfileRepository, ServerCatalog, HomeCatalogSettingsRepository)
        every { AddonHttpClientProvider.get() } answers { client }
        every { LiveTvPreferences.activeProfile } returns profile
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { ServerCatalog.searchTargets() } returns emptyList()
        every { HomeCatalogSettingsRepository.snapshot() } returns HomeCatalogSettingsSnapshot(
            heroEnabled = true, showCatalogType = true, hideUnreleasedContent = false, preferences = emptyMap())
    }

    @After fun cleanup() {
        calls.forEach { it.cancel() }
        unmockkObject(HomeCatalogSettingsRepository, ServerCatalog, ProfileRepository, LiveTvPreferences, AddonHttpClientProvider)
        client.connectionPool.evictAll()
    }

    @Test fun cancellationClosesAnActualRequestWaitingForResponseHeaders() = runBlocking(Dispatchers.IO) {
        StalledServer(headers = false).use { server ->
            val request = async { fetchScopedAddonCatalogText(server.url) }
            withTimeout(3_000) { server.ready.await() }
            val began = System.nanoTime()
            withTimeout(3_000) { request.cancelAndJoin(); server.peerClosed.await(); idle() }
            assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
            assertEquals(1, calls.size); assertTrue(calls.single().isCanceled())
        }
    }

    @Test fun cancellationClosesAnActualBodyReadAfterHeadersHaveArrived() = runBlocking(Dispatchers.IO) {
        StalledServer(headers = true).use { server ->
            val request = async { fetchScopedAddonCatalogText(server.url) }
            withTimeout(3_000) { server.ready.await(); while (bodyReads.get() == 0) delay(5) }
            val began = System.nanoTime()
            withTimeout(3_000) { request.cancelAndJoin(); server.peerClosed.await(); idle() }
            assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
            assertTrue(calls.single().isCanceled())
        }
    }

    @Test fun actualMixedKindSocketsShareOnePageDeadlineAndCloseAllPendingCalls() = runBlocking(Dispatchers.IO) {
        MockWebServer().use { server ->
            repeat(6) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
            val manifestUrl = server.url("/manifest.json").toString()
            val addon = ManagedAddon(manifestUrl, AddonManifest("mixed", "Mixed", "", "1", resources = emptyList(),
                types = listOf("movie", "series"), catalogs = (1..6).map { index ->
                    val type = if (index % 2 == 1) "movie" else "series"
                    AddonCatalog(type, "search$index", type, listOf(AddonExtraProperty("search")))
                }, transportUrl = manifestUrl))
            val began = System.nanoTime()
            val states = withTimeout(13_000) { onDemandCatalogSearch("film", null, listOf(addon), 1, false).toList() }
            val elapsed = (System.nanoTime() - began) / 1_000_000
            withTimeout(3_000) { idle() }
            assertEquals(6, server.requestCount)
            assertEquals(6, calls.size)
            assertTrue(elapsed in 8_000..12_999)
            assertFalse(states.last().loading); assertTrue(states.last().rows.isEmpty())
            assertEquals(0, client.dispatcher.runningCallsCount())
        }
    }

    @Test fun scopedCallsRetainNormalRedirectHeadersCacheAndClientTimeoutPolicy() = runBlocking(Dispatchers.IO) {
        val cache = Cache(temporary.newFolder("cache"), 1024 * 1024)
        client = client.newBuilder().cache(cache).build()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/catalog"))
                server.enqueue(MockResponse().addHeader("Cache-Control", "max-age=600")
                    .addHeader("Content-Type", "application/json").setBody("{\"metas\":[]}"))
                assertEquals("{\"metas\":[]}", fetchScopedAddonCatalogText(server.url("/redirect").toString()))
                assertEquals("{\"metas\":[]}", fetchScopedAddonCatalogText(server.url("/catalog").toString()))
                assertEquals(2, server.requestCount)
                repeat(2) { assertEquals("application/json", server.takeRequest(3, TimeUnit.SECONDS)!!.getHeader("Accept")) }
                assertSame(cache, client.cache)
                assertSame(original.dns, client.dns)
                assertEquals(original.proxy, client.proxy)
                assertEquals(original.interceptors, client.interceptors)
                assertEquals(original.readTimeoutMillis, client.readTimeoutMillis)
                assertEquals(original.callTimeoutMillis, client.callTimeoutMillis)
            }
        } finally { cache.close() }
    }

    private suspend fun idle() { while (client.dispatcher.runningCallsCount() != 0 || client.dispatcher.queuedCallsCount() != 0) delay(5) }

    /** A body stall with no timer/sleep on the server: client cancellation must close its
     * real socket before this worker can finish. Headers-only and no-response cases share it. */
    private class StalledServer(private val headers: Boolean) : AutoCloseable {
        private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        private val socket = AtomicReference<Socket?>()
        val ready = CompletableDeferred<Unit>()
        val peerClosed = CompletableDeferred<Unit>()
        val url = "http://127.0.0.1:${listener.localPort}/catalog/movie/search/search=film.json"
        private val worker = thread(name = "scoped-catalog-stall", isDaemon = true) {
            try {
                listener.accept().use { accepted ->
                    socket.set(accepted)
                    val input = accepted.getInputStream()
                    var tail = ""
                    var bytes = 0
                    while (!tail.endsWith("\r\n\r\n")) {
                        val next = input.read()
                        check(next >= 0 && ++bytes <= 32 * 1024)
                        tail = (tail + next.toChar()).takeLast(4)
                    }
                    if (headers) accepted.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1024\r\n\r\n".toByteArray())
                        // OkHttp reports body start after a read returns. Supply one byte,
                        // then stall the remaining 1023 so cancellation owns an open body.
                        write('{'.code)
                        flush()
                    }
                    ready.complete(Unit)
                    try { check(input.read() == -1) } catch (_: IOException) { }
                    peerClosed.complete(Unit)
                }
            } catch (failure: Exception) {
                ready.completeExceptionally(failure); peerClosed.completeExceptionally(failure)
            }
        }
        override fun close() {
            listener.close(); socket.getAndSet(null)?.close(); worker.join(3_000)
            check(!worker.isAlive) { "Stalled socket worker did not stop" }
        }
    }
}
