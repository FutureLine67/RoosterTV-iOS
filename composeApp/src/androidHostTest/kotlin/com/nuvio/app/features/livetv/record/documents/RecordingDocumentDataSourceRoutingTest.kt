package com.nuvio.app.features.livetv.record.documents

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingDocumentDataSourceRoutingTest {
    private class Remote : DataSource.Factory {
        val requests = mutableListOf<DataSpec>()
        override fun createDataSource(): DataSource = object : DataSource {
            private var opened: Uri? = null
            override fun addTransferListener(listener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long { requests += dataSpec; opened = dataSpec.uri; return 0 }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun getUri() = opened
            override fun close() { opened = null }
        }
    }
    private fun url(server: MockWebServer) = "http://127.0.0.1:${server.port}/${"a".repeat(64)}"
    private fun spec(url: String) = DataSpec.Builder().setUri(url).build()

    @Test fun onlyTheExactCapturedMediaCapabilityUsesLocalHttpWhileRemoteAudioKeepsItsHeaders() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("saved"))
            val remote = Remote()
            val factory = RecordingDocumentDataSourceFactory(url(server), { true }, remote)
            val local = factory.createDataSource()
            try { assertEquals(5L, local.open(spec(url(server)))) } finally { local.close() }
            assertTrue(remote.requests.isEmpty()); assertEquals(1, server.requestCount)
            val audio = DataSpec.Builder().setUri("https://example.invalid/audio")
                .setHttpRequestHeaders(mapOf("Authorization" to "fixture-only")).build()
            val auxiliary = factory.createDataSource()
            try { auxiliary.open(audio) } finally { auxiliary.close() }
            assertSame(audio, remote.requests.single())
            assertEquals("fixture-only", remote.requests.single().httpRequestHeaders["Authorization"])
        }
    }

    @Test fun expiredLocalCapabilityNeverFallsBackToTheRemoteFactory() {
        MockWebServer().use { server ->
            val remote = Remote()
            val source = RecordingDocumentDataSourceFactory(url(server), { false }, remote).createDataSource()
            try { assertFailsWith<IOException> { source.open(spec(url(server))) } } finally { source.close() }
            assertEquals(0, server.requestCount); assertTrue(remote.requests.isEmpty())
        }
    }

    @Test fun closingTheOuterLoaderDuringInitializationCannotStartALateLocalRequest() {
        MockWebServer().use { server ->
            val remote = Remote()
            val outer = RecordingDocumentDataSourceFactory(url(server), { true }, remote).createDataSource()
            outer.addTransferListener(object : TransferListener {
                override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) { outer.close() }
                override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) = Unit
                override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, bytes: Int) = Unit
                override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            })
            try { assertFailsWith<IOException> { outer.open(spec(url(server))) } } finally { outer.close() }
            assertEquals(0, server.requestCount); assertTrue(remote.requests.isEmpty()); assertNull(outer.uri)
        }
    }
}
