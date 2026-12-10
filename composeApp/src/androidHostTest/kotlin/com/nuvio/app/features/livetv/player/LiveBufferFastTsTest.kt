package com.nuvio.app.features.livetv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class LiveBufferFastTsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun closingDuringFeedInitializationNeverAttachesAnOrphanOrAuthorizesCapture() {
        val feed = LiveBufferTsFeed(URL) { true }
        val source = feed.createDataSource()
        val starts = AtomicInteger()
        source.addTransferListener(object : Listener() {
            override fun onTransferInitializing(owner: DataSource, spec: DataSpec, network: Boolean) { owner.close() }
            override fun onTransferStart(owner: DataSource, spec: DataSpec, network: Boolean) { starts.incrementAndGet() }
        })
        assertFailsWith<IOException> { source.open(spec(URL)) }
        assertFalse(feed.firstReader.isCompleted); assertEquals(0, starts.get())
        val replacement = feed.createDataSource()
        try {
            replacement.open(spec(URL)); feed.bytes.append(byteArrayOf(7), 1)
            val bytes = ByteArray(1); assertEquals(1, replacement.read(bytes, 0, 1)); assertEquals(7, bytes[0].toInt())
        } finally { replacement.close(); feed.retire() }
    }

    @Test fun feedInitializationCloseAndReentrantReplacementKeepTheNewAttemptReadable() {
        val feed = LiveBufferTsFeed(URL) { true }
        val source = feed.createDataSource()
        var first = true
        val starts = AtomicInteger(); val ends = AtomicInteger()
        source.addTransferListener(object : Listener() {
            override fun onTransferInitializing(owner: DataSource, dataSpec: DataSpec, network: Boolean) {
                if (first) { first = false; owner.close(); owner.open(spec(URL)) }
            }
            override fun onTransferStart(owner: DataSource, spec: DataSpec, network: Boolean) { starts.incrementAndGet() }
            override fun onTransferEnd(owner: DataSource, spec: DataSpec, network: Boolean) { ends.incrementAndGet() }
        })
        try {
            assertFailsWith<IOException> { source.open(spec(URL)) }
            assertTrue(feed.firstReader.isCompleted); assertEquals(1, starts.get()); assertEquals(0, ends.get())
            feed.bytes.append(byteArrayOf(9), 1)
            val bytes = ByteArray(1); assertEquals(1, source.read(bytes, 0, 1)); assertEquals(9, bytes[0].toInt())
            source.close(); assertEquals(1, ends.get())
        } finally { source.close(); feed.retire() }
    }

    @Test fun closingDuringFeedStartedEndsOnlyThatAttemptAndNeverAuthorizesCapture() {
        val feed = LiveBufferTsFeed(URL) { true }
        val source = feed.createDataSource()
        val starts = AtomicInteger(); val ends = AtomicInteger()
        source.addTransferListener(object : Listener() {
            override fun onTransferStart(owner: DataSource, spec: DataSpec, network: Boolean) { starts.incrementAndGet(); owner.close() }
            override fun onTransferEnd(owner: DataSource, spec: DataSpec, network: Boolean) { ends.incrementAndGet() }
        })
        try {
            assertFailsWith<IOException> { source.open(spec(URL)) }
            assertFalse(feed.firstReader.isCompleted); assertEquals(1, starts.get()); assertEquals(1, ends.get())
            source.close(); assertEquals(1, ends.get())
        } finally { source.close(); feed.retire() }
    }

    @Test fun closingDuringRouteInitializationStopsFallbackBeforeItsOpenWork() {
        val fallback = CallbackTransport()
        val source = LiveBufferTsRoute(URL, { null }, fallback).createDataSource()
        source.addTransferListener(object : Listener() {
            override fun onTransferInitializing(owner: DataSource, spec: DataSpec, network: Boolean) { assertSame(source, owner); owner.close() }
        })
        assertFailsWith<IOException> { source.open(spec(URL)) }
        assertEquals(0, fallback.opens.get()); assertEquals(1, fallback.closes.get()); assertNull(source.uri)
        source.close(); assertEquals(1, fallback.closes.get())
    }

    @Test fun closingTheRouteDuringStartedCannotAuthorizeItsOwnedFeed() {
        val feed = LiveBufferTsFeed(URL) { true }
        val fallback = CallbackTransport()
        val source = LiveBufferTsRoute(URL, { feed }, fallback).createDataSource()
        val ends = AtomicInteger()
        source.addTransferListener(object : Listener() {
            override fun onTransferStart(owner: DataSource, spec: DataSpec, network: Boolean) { owner.close() }
            override fun onTransferEnd(owner: DataSource, spec: DataSpec, network: Boolean) { ends.incrementAndGet() }
        })
        try {
            assertFailsWith<IOException> { source.open(spec(URL)) }
            assertFalse(feed.firstReader.isCompleted); assertEquals(1, ends.get())
            assertEquals(0, fallback.opens.get()); assertNull(source.uri)
        } finally { source.close(); feed.retire() }
    }

    @Test fun routeInitializationReplacementSurvivesTheOldOpenFailureAndCleanup() {
        val fallback = CallbackTransport()
        val source = LiveBufferTsRoute(URL, { null }, fallback).createDataSource()
        val replacement = "https://fixture.invalid/replacement.vtt"
        var first = true
        source.addTransferListener(object : Listener() {
            override fun onTransferInitializing(owner: DataSource, dataSpec: DataSpec, network: Boolean) {
                if (first) { first = false; owner.close(); owner.open(spec(replacement)) }
            }
        })
        try {
            assertFailsWith<IOException> { source.open(spec(URL)) }
            assertEquals(1, fallback.opens.get()); assertEquals(1, fallback.closes.get())
            assertEquals(Uri.parse(replacement), source.uri)
            val bytes = ByteArray(1); assertEquals(1, source.read(bytes, 0, 1)); assertEquals(0x47, bytes[0].toInt())
        } finally { source.close() }
        assertEquals(2, fallback.closes.get())
    }

    @Test fun closingWhileTheFallbackFactoryCreatesItsSourceNeverOpensTheLateSource() {
        val fallback = CallbackTransport()
        lateinit var source: DataSource
        val factory = DataSource.Factory { source.close(); fallback.createDataSource() }
        source = LiveBufferTsRoute(URL, { null }, factory).createDataSource()
        assertFailsWith<IOException> { source.open(spec(URL)) }
        assertEquals(0, fallback.opens.get()); assertEquals(1, fallback.closes.get()); assertNull(source.uri)
        source.close(); assertEquals(1, fallback.closes.get())
    }

    private open class Listener : TransferListener {
        override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) {}
        override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) {}
        override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, bytes: Int) {}
        override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) {}
    }
    /** Real Media3 callback machinery, with recorded synthetic open work and no network IO. */
    private class CallbackTransport : DataSource.Factory {
        val opens = AtomicInteger(); val closes = AtomicInteger()
        override fun createDataSource(): DataSource = object : BaseDataSource(false) {
            private var address: Uri? = null
            override fun open(spec: DataSpec): Long {
                transferInitializing(spec)
                opens.incrementAndGet(); address = spec.uri; transferStarted(spec)
                return C.LENGTH_UNSET.toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                buffer[offset] = 0x47; return 1
            }
            override fun getUri(): Uri? = address
            override fun close() { closes.incrementAndGet(); if (address != null) { address = null; transferEnded() } }
        }
    }

    @Test fun historyOverrunDoesNotBackpressureThePlayingCursor() {
        val ring = LiveTsBuffer(8)
        val reader = Any()
        ring.attach(reader, 0)
        ring.append(ByteArray(8) { it.toByte() }, 8)
        assertEquals(8, ring.readLive(reader, 0, ByteArray(8), 0, 8))
        ring.append(ByteArray(8) { (it + 8).toByte() }, 8)
        assertFailsWith<IOException> { ring.readHistory(0, ByteArray(8), -1) }
        val actual = ByteArray(8)
        assertEquals(8, ring.readLive(reader, 8, actual, 0, 8))
        assertContentEquals(ByteArray(8) { (it + 8).toByte() }, actual)
    }

    @Test fun pausedReaderCannotResumeFromAnOverwrittenPosition() {
        val ring = LiveTsBuffer(8)
        val reader = Any()
        ring.attach(reader, 0)
        ring.setPaused(true)
        ring.append(ByteArray(16) { it.toByte() }, 16)
        assertFalse(ring.liveReaderViable)
        assertFailsWith<IOException> { ring.readLive(reader, 0, ByteArray(1), 0, 1) }
        assertEquals(8, ring.readHistory(8, ByteArray(8), -1))
    }

    @Test fun stoppingWakesBothWaitingCursors() {
        val ring = LiveTsBuffer(8)
        val reader = Any()
        ring.attach(reader, 0)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val live = workers.submit<Boolean> { try { ring.readLive(reader, 0, ByteArray(1), 0, 1); false } catch (_: IOException) { true } }
            val history = workers.submit<Boolean> { try { ring.readHistory(0, ByteArray(1), -1); false } catch (_: IOException) { true } }
            ring.stop()
            assertTrue(live.get(3, TimeUnit.SECONDS)); assertTrue(history.get(3, TimeUnit.SECONDS))
        } finally { workers.shutdownNow() }
    }

    @Test fun feedsHaveIndependentCursorsAndCannotExceedTheMemoryBound() {
        assertFailsWith<IllegalArgumentException> { LiveTsBuffer(2 * 1024 * 1024 + 1) }
        val a = LiveTsBuffer(8); val b = LiveTsBuffer(8)
        val owner = Any(); val foreign = Any()
        a.attach(owner, 0); b.attach(foreign, 0)
        a.append(byteArrayOf(1), 1); b.append(byteArrayOf(2), 1)
        assertFailsWith<IOException> { a.readLive(foreign, 0, ByteArray(1), 0, 1) }
        val bytes = ByteArray(1)
        a.readLive(owner, 0, bytes, 0, 1); assertEquals(1, bytes[0].toInt())
        b.readLive(foreign, 0, bytes, 0, 1); assertEquals(2, bytes[0].toInt())
    }

    @Test fun routeUsesOnlyTheExactFeedAndKeepsOtherRequestsOnTheirOriginalFactory() {
        val fallback = Transport()
        val feed = LiveBufferTsFeed(URL) { true }
        feed.bytes.append(byteArrayOf(7), 1)
        val factory = LiveBufferTsRoute(URL, { feed }, fallback)
        val local = factory.createDataSource()
        local.open(spec(URL)); val bytes = ByteArray(1)
        assertEquals(1, local.read(bytes, 0, 1)); assertEquals(7, bytes[0].toInt()); local.close()
        assertEquals(0, fallback.opens.get())
        for (address in listOf("https://remote.invalid/subtitle.srt", URL + "?different=1")) {
            factory.createDataSource().also { it.open(spec(address)); it.close() }
        }
        assertEquals(2, fallback.opens.get())
        feed.retire()
        assertFailsWith<IOException> { factory.createDataSource().open(spec(URL)) }
        assertEquals(2, fallback.opens.get())
    }

    @Test fun protectedBytesReachTheForwardReaderWhileDiskSetupIsBlocked() = runBlocking {
        val entered = CountDownLatch(1); val allowDisk = CountDownLatch(1)
        val disk = LiveBufferDisk(temporary.newFolder(), freeBytes = {
            entered.countDown(); check(allowDisk.await(5, TimeUnit.SECONDS)); 1024L * 1024 * 1024
        })
        val harness = Harness(disk)
        try {
            harness.start(this)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val read = withTimeout(5_000) { harness.firstByte.await() }
            assertEquals(0x47, read)
            assertEquals(1L, allowDisk.count)
            assertEquals(1, harness.transport.opens.get())
        } finally { allowDisk.countDown(); harness.close() }
    }

    @Test fun unavailableHistoryKeepsTheSingleForwardTransportAlive() = runBlocking {
        val harness = Harness(LiveBufferDisk(temporary.newFolder(), freeBytes = { 0 }))
        try {
            harness.start(this)
            assertEquals(0x47, withTimeout(5_000) { harness.firstByte.await() })
            withTimeout(5_000) { while (harness.capture.historyAvailable) delay(5) }
            assertEquals(1, harness.transport.opens.get()); assertEquals(0, harness.transport.closes.get())
            assertTrue(harness.capture.feed.receivedBytes)
        } finally { harness.close() }
    }

    @Test fun revocationRetiresBlockedProviderAndDecoderBeforeOwnedCleanup() = runBlocking {
        val disk = LiveBufferDisk(temporary.newFolder())
        val harness = Harness(disk)
        harness.start(this)
        withTimeout(5_000) { harness.firstByte.await() }
        harness.close()
        assertEquals(1, harness.transport.opens.get()); assertEquals(1, harness.transport.closes.get())
        disk.deleteOwned()
        assertFalse(disk.dir.exists())
    }

    private class Harness(disk: LiveBufferDisk) {
        val transport = Transport()
        private val connections = LiveBufferConnections(transport) { true }
        val firstByte = CompletableDeferred<Int>()
        private var reader: Job? = null
        private var worker: Job? = null
        val capture = LiveBufferFastTs(disk, connections, URL, emptyMap(), LiveBufferOptions(true, true, false, 1),
            { true }, { _, _ -> }, onLive = { feed ->
                reader = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.IO) {
                    val source = feed.createDataSource()
                    try {
                        source.open(spec(URL)); val bytes = ByteArray(64 * 1024)
                        while (true) {
                            val count = source.read(bytes, 0, bytes.size)
                            if (count > 0) firstByte.complete(bytes[0].toInt() and 255)
                            if (count < 0) break
                        }
                    } catch (_: IOException) { } finally { source.close() }
                }
            }, onHistory = {})
        fun start(scope: CoroutineScope) { worker = scope.launch(Dispatchers.IO) { try { capture.run() } catch (_: IOException) { } } }
        suspend fun close() {
            capture.feed.retire(); connections.closeAll()
            withTimeout(5_000) { worker?.cancelAndJoin(); reader?.cancelAndJoin() }
        }
    }

    private class Transport : DataSource.Factory {
        val opens = AtomicInteger(); val closes = AtomicInteger()
        override fun createDataSource(): DataSource = object : DataSource {
            private var offset = 0; private val closed = AtomicBoolean()
            private val stop = CountDownLatch(1)
            private val bytes = LiveBufferFixtures.ts()
            override fun open(dataSpec: DataSpec): Long { opens.incrementAndGet(); return C.LENGTH_UNSET.toLong() }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (this.offset >= bytes.size) { check(stop.await(5, TimeUnit.SECONDS)); throw IOException("closed") }
                val count = minOf(length, bytes.size - this.offset)
                bytes.copyInto(buffer, offset, this.offset, this.offset + count); this.offset += count
                return count
            }
            override fun close() { if (closed.compareAndSet(false, true)) { closes.incrementAndGet(); stop.countDown() } }
            override fun getUri() = Uri.parse(URL)
            override fun addTransferListener(transferListener: TransferListener) {}
        }
    }
    companion object {
        private const val URL = "https://fixture.invalid/channel.ts"
        private fun spec(url: String) = DataSpec.Builder().setUri(url).build()
    }
}
