package com.nuvio.app.features.livetv.record.documents

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingDocumentLocalDataSourceTest {
    private val token = "a".repeat(64)
    private fun url(server: MockWebServer) = "http://127.0.0.1:${server.port}/$token"
    private fun spec(url: String, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
        DataSpec.Builder().setUri(Uri.parse(url)).setPosition(position).setLength(length).build()
    private fun bytes(source: DataSource): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(7)
        assertEquals(0, source.read(buffer, 0, 0))
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) return output.toByteArray()
            assertTrue(count > 0); output.write(buffer, 0, count); check(output.size() <= 4096)
        }
    }
    private open class Transfers : TransferListener {
        var initializing = 0; var starts = 0; var bytes = 0; var ends = 0
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { assertFalse(isNetwork); initializing++ }
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { assertFalse(isNetwork); starts++ }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { assertFalse(isNetwork); bytes += bytesTransferred }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { assertFalse(isNetwork); ends++ }
    }

    @Test fun exactOwnedFullReadHasCorrectMedia3LengthEofUriAndTransferLifetime() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("saved-media"))
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            val transfers = Transfers(); source.addTransferListener(transfers)
            try {
                assertEquals(11L, source.open(spec(url(server))))
                assertEquals(Uri.parse(url(server)), source.uri)
                assertContentEquals("saved-media".toByteArray(), bytes(source))
                assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
            } finally { source.close(); source.close() }
            assertNull(source.uri)
            assertEquals(1, transfers.initializing); assertEquals(1, transfers.starts)
            assertEquals(11, transfers.bytes); assertEquals(1, transfers.ends)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun loaderClosedDuringTransferInitializingCannotInstallANewCallOrStartNetwork() {
        MockWebServer().use { server ->
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            val transfers = object : Transfers() {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                    super.onTransferInitializing(source, dataSpec, isNetwork)
                    source.close()
                }
            }
            source.addTransferListener(transfers)
            try {
                assertFailsWith<IOException> { source.open(spec(url(server))) }
                assertEquals(0, server.requestCount); assertNull(source.uri)
                assertEquals(1, transfers.initializing); assertEquals(0, transfers.starts); assertEquals(0, transfers.ends)
            } finally { source.close() }
        }
    }

    @Test fun rejectedOldOpenCannotCloseANewerLoaderCreatedFromItsInitializingCallback() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("new"))
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            val replace = AtomicBoolean(true)
            val transfers = object : Transfers() {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                    super.onTransferInitializing(source, dataSpec, isNetwork)
                    if (replace.compareAndSet(true, false)) {
                        source.close()
                        assertEquals(3L, source.open(dataSpec))
                    }
                }
            }
            source.addTransferListener(transfers)
            try {
                assertFailsWith<IOException> { source.open(spec(url(server))) }
                assertEquals(Uri.parse(url(server)), source.uri)
                assertContentEquals("new".toByteArray(), bytes(source))
                assertEquals(1, server.requestCount); assertEquals(2, transfers.initializing); assertEquals(1, transfers.starts)
            } finally { source.close() }
            assertEquals(1, transfers.ends)
        }
    }

    @Test fun generatedBoundedAndOpenEndedRangesUseOnlyDataSpecPositionAndVerifyReturnedBytes() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setBody("456789abc").setHeader("Content-Range", "bytes 4-12/29"))
            server.enqueue(MockResponse().setResponseCode(206).setBody("xyz").setHeader("Content-Range", "bytes 26-28/29"))
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            try {
                assertEquals(9L, source.open(spec(url(server), 4, 9)))
                assertContentEquals("456789abc".toByteArray(), bytes(source))
                source.close()
                assertEquals(3L, source.open(spec(url(server), 26)))
                assertContentEquals("xyz".toByteArray(), bytes(source))
            } finally { source.close() }
            assertEquals("bytes=4-12", server.takeRequest(3, TimeUnit.SECONDS)!!.getHeader("Range"))
            assertEquals("bytes=26-", server.takeRequest(3, TimeUnit.SECONDS)!!.getHeader("Range"))
        }
    }

    @Test fun exactEofOpenSucceedsButAReadBeyondEofHasPositionOutOfRange() {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */29")) }
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            try {
                assertEquals(0L, source.open(spec(url(server), 29)))
                assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
                source.close()
                assertFailsWith<DataSourceException> { source.open(spec(url(server), 30)) }
            } finally { source.close() }
        }
    }

    @Test fun ignoredOrMismatchedRangesAndUnknownLengthsCannotMasqueradeAsTheRequestedOffset() {
        MockWebServer().use { server ->
            for (response in listOf(
                MockResponse().setBody("abc"),
                MockResponse().setResponseCode(206).setBody("abc").setHeader("Content-Range", "bytes 0-2/29"),
                MockResponse().setResponseCode(206).setBody("abc").setHeader("Content-Range", "bytes 4-6/29"),
                MockResponse().setResponseCode(206).setBody("abc").setHeader("Content-Range", "bytes 4-6/*"),
            )) {
                server.enqueue(response)
                val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
                try { assertFailsWith<IOException> { source.open(spec(url(server), 4, 9)) } }
                finally { source.close() }
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun unownedUrlsStaleOwnershipAndPostAreRejectedBeforeAnyNetworkOpen() {
        MockWebServer().use { server ->
            val current = AtomicBoolean(true)
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { current.get() }.createDataSource()
            try {
                for (other in listOf(url(server) + "?other=1", "http://example.invalid/$token", server.url("/other").toString()))
                    assertFailsWith<IOException> { source.open(spec(other)) }
                current.set(false)
                assertFailsWith<IOException> { source.open(spec(url(server))) }
                current.set(true)
                val post = DataSpec.Builder().setUri(Uri.parse(url(server))).setHttpMethod(DataSpec.HTTP_METHOD_POST)
                    .setHttpBody(byteArrayOf(1)).build()
                assertFailsWith<IOException> { source.open(post) }
                assertEquals(0, server.requestCount)
            } finally { source.close() }
        }
    }

    @Test fun factoryItselfRejectsNonLiteralLoopbackCredentialsQueriesAndArbitraryPaths() {
        for (invalid in listOf("http://localhost:1234/$token", "http://192.168.1.2:1234/$token", "https://127.0.0.1:1234/$token",
            "http://user:pass@127.0.0.1:1234/$token", "http://127.0.0.1:1234/$token?extra=1", "http://127.0.0.1:1234/recording"))
            assertFailsWith<IllegalArgumentException> { RecordingDocumentLocalDataSourceFactory(invalid) { true } }
    }

    @Test fun callerCookiesAuthorizationProxyAndRangeHeadersAreNotInherited() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc"))
            val selected = AtomicInteger()
            val previous = ProxySelector.getDefault()
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    if (uri.host == "127.0.0.1" && uri.port == server.port && uri.path == "/$token") {
                        selected.incrementAndGet(); return listOf(Proxy.NO_PROXY)
                    }
                    return previous?.select(uri) ?: listOf(Proxy.NO_PROXY)
                }
                override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
            })
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            try {
                val data = DataSpec.Builder().setUri(Uri.parse(url(server))).setHttpRequestHeaders(mapOf(
                    "Cookie" to "private=fixture", "Authorization" to "Basic fixture", "Proxy-Authorization" to "fixture",
                    "Range" to "bytes=100-200", "X-Remote-Provider" to "fixture")).build()
                assertEquals(3L, source.open(data)); assertEquals(3, bytes(source).size)
                val request = server.takeRequest(3, TimeUnit.SECONDS)!!
                for (key in listOf("Cookie", "Authorization", "Proxy-Authorization", "Range", "X-Remote-Provider"))
                    assertNull(request.getHeader(key), key)
                assertEquals("identity", request.getHeader("Accept-Encoding")); assertEquals(0, selected.get())
            } finally { source.close(); ProxySelector.setDefault(previous) }
        }
    }

    @Test fun redirectsNeverFollowAnotherLoopbackCapabilityOrAnInternetAddress() {
        MockWebServer().use { target -> MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/$token")))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.invalid/$token"))
            repeat(2) {
                val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
                try { assertFailsWith<IOException> { source.open(spec(url(server))) } } finally { source.close() }
            }
            assertEquals(0, target.requestCount); assertEquals(2, server.requestCount)
        } }
    }

    @Test fun headCanInspectHeadersWithoutTreatingDeclaredMediaLengthAsABody() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Length", "29"))
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            try {
                val head = DataSpec.Builder().setUri(Uri.parse(url(server))).setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build()
                assertEquals(0L, source.open(head)); assertTrue(bytes(source).isEmpty())
                assertEquals("HEAD", server.takeRequest(3, TimeUnit.SECONDS)!!.method)
            } finally { source.close() }
        }
    }

    @Test fun actualTruncatedBodyFailsWithoutFabricatingTheDeclaredRemainder() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abc").setHeader("Content-Length", "10").setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { true }.createDataSource()
            try {
                assertEquals(10L, source.open(spec(url(server))))
                assertFailsWith<IOException> { bytes(source) }
                assertNull(source.uri)
            } finally { source.close() }
        }
    }

    @Test fun ownershipRetirementCancelsARealCallWaitingForResponseHeaders() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val current = AtomicBoolean(true)
            val source = RecordingDocumentLocalDataSourceFactory(url(server)) { current.get() }.createDataSource()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val opening = executor.submit<Long> { source.open(spec(url(server))) }
                assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                current.set(false)
                assertTrue(assertFailsWith<ExecutionException> { opening.get(3, TimeUnit.SECONDS) }.cause is IOException)
                assertNull(source.uri)
            } finally { source.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS)) }
        }
    }

    @Test fun ownershipRetirementClosesARealStalledBodyBeforeItsReadTimeout() = runBlocking {
        RecordingDocumentTestServer().use { server ->
            val local = "http://${URI(server.url).rawAuthority}/$token"
            val current = AtomicBoolean(true)
            val source = RecordingDocumentLocalDataSourceFactory(local) { current.get() }.createDataSource()
            val first = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val reading = executor.submit<Int> {
                    source.open(spec(local))
                    assertEquals(1, source.read(ByteArray(1), 0, 1)); first.countDown()
                    source.read(ByteArray(1023), 0, 1023)
                }
                withTimeout(3000) { server.ready.await() }
                assertTrue(first.await(3, TimeUnit.SECONDS)); current.set(false)
                assertTrue(assertFailsWith<ExecutionException> { reading.get(3, TimeUnit.SECONDS) }.cause is IOException)
                withTimeout(3000) { server.peerClosed.await() }
                assertNull(source.uri)
            } finally { source.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS)) }
        }
    }
}
