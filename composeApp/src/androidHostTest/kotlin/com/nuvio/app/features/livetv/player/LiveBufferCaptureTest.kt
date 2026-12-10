package com.nuvio.app.features.livetv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class LiveBufferCaptureTest {
    @get:Rule val temporary = TemporaryFolder()
    private val options = LiveBufferOptions(true, false, true, 10)

    @Test fun `live TS publishes first usable chunk and remains open ended with one GET`() = runBlocking {
        val disk = disk()
        val transport = FixtureTransport(mapOf(URL to LiveBufferFixtures.ts()), blockAtEnd = true)
        val ready = CompletableDeferred<File>()
        val capture = capture(disk, transport, continuous = true) { file, ts, position ->
            assertTrue(ts); assertEquals(0L, position); ready.complete(file)
        }
        val job = launch(Dispatchers.IO) { capture.run() }
        try {
            val file = withTimeout(5000) { ready.await() }
            assertFalse(file.readText().contains("#EXT-X-ENDLIST"))
            assertFalse(file.readText().contains("#EXT-X-PLAYLIST-TYPE:EVENT"))
            assertTrue(LiveBufferHls.savedSec(file) >= 2)
            assertEquals(1, transport.opens.get())
            assertEquals(1, transport.peak.get())
            assertEquals(DataSpec.HTTP_METHOD_GET, transport.lastSpec!!.httpMethod)
        } finally { withContext(NonCancellable) {
            // Establish coroutine cancellation before revoking permission/closing the reader.
            // Otherwise its expected IOException can win the race and fail the test parent.
            job.cancel(); capture.revoke(); capture.closeConnections(); job.join(); capture.deleteOwned()
        } }
        assertEquals(0, transport.active.get())
        assertFalse(disk.dir.exists())
    }

    @Test fun `finite TS replay publishes before EOF and then closes its local timeline`() = runBlocking {
        val disk = disk()
        val transport = FixtureTransport(mapOf(URL to LiveBufferFixtures.ts()))
        var published: File? = null
        val capture = capture(disk, transport, continuous = false) { file, _, _ ->
            assertFalse("Ready doesn't wait for the whole response to end", transport.reachedEof.get())
            published = file
        }
        try {
            withTimeout(5000) { capture.run() }
            assertNotNull(published)
            assertTrue(published!!.readText().contains("#EXT-X-ENDLIST"))
            assertEquals(1, transport.opens.get())
            assertEquals(0, transport.active.get())
        } finally { capture.revoke(); capture.closeConnections(); capture.deleteOwned() }
    }

    @Test fun `separate HLS audio and video are copied sequentially into a local master`() = runBlocking {
        val master = "https://fixture.invalid/master.m3u8"
        val payloads = mapOf(
            master to ("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"a.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO=\"aud\",CODECS=\"avc1.4d401f,mp4a.40.2\"\nv.m3u8\n").toByteArray(),
            "https://fixture.invalid/v.m3u8" to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:6,\nv.ts\n".toByteArray(),
            "https://fixture.invalid/a.m3u8" to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:6,\na.ts\n".toByteArray(),
            "https://fixture.invalid/v.ts" to byteArrayOf(1, 3, 5),
            "https://fixture.invalid/a.ts" to byteArrayOf(2, 4, 6),
        )
        val transport = FixtureTransport(payloads)
        val disk = disk()
        val ready = CompletableDeferred<File>()
        val capture = LiveBufferCapture(disk, transport, master, mapOf("X-Fixture" to "owned"), true, true,
            options, null, "en", { true }) { file, ts, _ -> assertFalse(ts); ready.complete(file) }
        val job = launch(Dispatchers.IO) { capture.run() }
        try {
            val file = withTimeout(5000) { ready.await() }
            assertTrue(file.readText().contains("audio.m3u8"))
            assertFalse(file.readText().contains("https://"))
            assertArrayEquals(byteArrayOf(1, 3, 5), File(disk.dir, "vseg0.ts").readBytes())
            assertArrayEquals(byteArrayOf(2, 4, 6), File(disk.dir, "aseg0.ts").readBytes())
            assertEquals(1, transport.peak.get())
            assertEquals("owned", transport.lastSpec!!.httpRequestHeaders["X-Fixture"])
        } finally { withContext(NonCancellable) {
            job.cancel(); capture.revoke(); capture.closeConnections(); job.join(); capture.deleteOwned()
        } }
        assertEquals(0, transport.active.get())
    }

    @Test fun `encrypted HLS stays unexposed and never downloads its media or key`() = runBlocking {
        val source = "https://fixture.invalid/live.m3u8"
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:6,\nsegment.ts\n"
        val transport = FixtureTransport(mapOf(source to manifest.toByteArray()))
        val disk = disk()
        var ready = false
        val capture = LiveBufferCapture(disk, transport, source, emptyMap(), true, true, options, null, null, { true }) { _, _, _ -> ready = true }
        try {
            try { capture.run(); fail("Encrypted HLS must leave caching") } catch (_: IOException) { }
            assertFalse(ready)
            assertEquals(1, transport.opens.get())
        } finally { capture.revoke(); capture.closeConnections(); capture.deleteOwned() }
    }

    @Test fun `HLS refresh keeps the redirected URL across unchanged and advancing manifests after close`() {
        val source = "https://fixture.invalid/live.m3u8"
        val resolved = "https://edge.invalid/channel/index.m3u8"
        val first = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:2,\n8.ts\n"
        val payloads = mutableMapOf(
            source to first.toByteArray(), resolved to first.toByteArray(),
            "https://edge.invalid/channel/8.ts" to byteArrayOf(1, 3, 5),
            "https://edge.invalid/channel/9.ts" to byteArrayOf(2, 4, 6),
        )
        val transport = FixtureTransport(payloads, resolvedUrls = mapOf(source to resolved))
        val connections = LiveBufferConnections(transport) { true }
        val dir = temporary.newFolder()
        val track = LiveBufferHls.Track(source, dir, "v", emptyMap(), connections::open)
        val playlist = File(dir, "video.m3u8")
        fun refresh(): Double {
            val added = track.saveNew(track.fetch(), startAt = { 0 })
            track.write(playlist, ended = false)
            return added
        }
        assertEquals(2.0, refresh(), 0.0)
        assertEquals(resolved, track.url)
        assertEquals(0.0, refresh(), 0.0)
        payloads[resolved] = (first + "#EXTINF:2,\n9.ts\n").toByteArray()
        assertEquals(2.0, refresh(), 0.0)
        assertEquals(listOf(source, "https://edge.invalid/channel/8.ts", resolved, resolved,
            "https://edge.invalid/channel/9.ts"), transport.requests)
        assertArrayEquals(byteArrayOf(1, 3, 5), File(dir, "vseg0.ts").readBytes())
        assertArrayEquals(byteArrayOf(2, 4, 6), File(dir, "vseg1.ts").readBytes())
        assertEquals(4.0, LiveBufferHls.savedSec(playlist), 0.0)
        assertFalse(playlist.readText().contains("#EXT-X-ENDLIST"))
        assertEquals(1, transport.peak.get())
        assertEquals(0, transport.active.get())
    }

    @Test fun `HLS refresh retains the request URL when a source does not expose a resolved URI`() {
        val source = "https://fixture.invalid/live.m3u8"
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:2,\n8.ts\n"
        val transport = FixtureTransport(mapOf(source to manifest.toByteArray()))
        val noUri = DataSource.Factory {
            object : DataSource by transport.createDataSource() { override fun getUri(): Uri? = null }
        }
        val connections = LiveBufferConnections(noUri) { true }
        val track = LiveBufferHls.Track(source, temporary.newFolder(), "v", emptyMap(), connections::open)
        repeat(2) {
            assertEquals(8L, track.fetch().pieces.single().seq)
            assertEquals(source, track.url)
        }
        assertEquals(listOf(source, source), transport.requests)
        assertEquals(0, transport.active.get())
    }

    @Test fun `initial redirected HLS master and renditions resolve media after their responses close`() = runBlocking {
        val source = "https://fixture.invalid/start.m3u8"
        val resolvedMaster = "https://edge.invalid/live/master.m3u8"
        val video = "https://edge.invalid/live/v.m3u8"
        val audio = "https://edge.invalid/live/a.m3u8"
        val payloads = mapOf(
            source to ("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"a.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO=\"aud\",CODECS=\"avc1.4d401f,mp4a.40.2\"\nv.m3u8\n").toByteArray(),
            video to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:6,\npart.ts\n".toByteArray(),
            audio to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:8\n#EXTINF:6,\npart.ts\n".toByteArray(),
            "https://media.invalid/video/part.ts" to byteArrayOf(1, 3, 5),
            "https://media.invalid/audio/part.ts" to byteArrayOf(2, 4, 6),
        )
        val transport = FixtureTransport(payloads, resolvedUrls = mapOf(
            source to resolvedMaster,
            video to "https://media.invalid/video/index.m3u8",
            audio to "https://media.invalid/audio/index.m3u8",
        ))
        val disk = disk()
        val ready = CompletableDeferred<File>()
        val capture = LiveBufferCapture(disk, transport, source, mapOf("X-Fixture" to "owned"), true, true,
            options, null, "en", { true }) { file, ts, _ -> assertFalse(ts); ready.complete(file) }
        val job = launch(Dispatchers.IO) { capture.run() }
        try {
            val file = withTimeout(5000) { ready.await() }
            assertTrue(file.readText().contains("audio.m3u8"))
            assertArrayEquals(byteArrayOf(1, 3, 5), File(disk.dir, "vseg0.ts").readBytes())
            assertArrayEquals(byteArrayOf(2, 4, 6), File(disk.dir, "aseg0.ts").readBytes())
            assertTrue(transport.requests.containsAll(listOf(source, video, audio,
                "https://media.invalid/video/part.ts", "https://media.invalid/audio/part.ts")))
            assertEquals("owned", transport.lastSpec!!.httpRequestHeaders["X-Fixture"])
            assertEquals(1, transport.peak.get())
        } finally { withContext(NonCancellable) {
            job.cancel(); capture.revoke(); capture.closeConnections(); job.join(); capture.deleteOwned()
        } }
        assertEquals(0, transport.active.get())
    }

    @Test fun `scrambled transport never becomes a clear local replay`() = runBlocking {
        val bytes = LiveBufferFixtures.ts().also { it[3] = (it[3].toInt() or 0x80).toByte() }
        val disk = disk()
        val transport = FixtureTransport(mapOf(URL to bytes))
        val capture = capture(disk, transport, continuous = false) { _, _, _ -> fail("Encrypted TS exposed") }
        try {
            try { capture.run(); fail("Encrypted TS must leave caching") } catch (_: IOException) { }
            assertFalse(capture.published)
        } finally { capture.revoke(); capture.closeConnections(); capture.deleteOwned() }
    }

    @Test fun `cancellation closes a provider blocked while opening before another lease starts`() {
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val valid = AtomicBoolean(true)
        val factory = DataSource.Factory { object : DataSource {
            override fun open(dataSpec: DataSpec): Long { entered.countDown(); check(closed.await(5, TimeUnit.SECONDS)); throw IOException("closed") }
            override fun close() { closed.countDown() }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri = Uri.parse(URL)
            override fun addTransferListener(transferListener: TransferListener) {}
        } }
        val connections = LiveBufferConnections(factory) { valid.get() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit { runCatching { connections.open(URL, emptyMap()) } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            valid.set(false); connections.closeAll()
            future.get(5, TimeUnit.SECONDS)
            assertEquals(0L, closed.count)
            val lease = LiveBufferProviderGate.acquire(true) { true }; lease()
        } finally { closed.countDown(); executor.shutdownNow() }
    }

    @Test fun `native loaders relinquish provider before a buffer and can be reused after close`() {
        val transport = FixtureTransport(mapOf(URL to byteArrayOf(1, 2, 3)))
        val native = LiveBufferNativeReads(transport)
        val source = native.createDataSource()
        val executor = Executors.newSingleThreadExecutor()
        try {
            source.open(DataSpec(Uri.parse(URL)))
            val entered = CountDownLatch(1)
            val future = executor.submit {
                val release = LiveBufferProviderGate.acquire(true) { true }
                try { entered.countDown(); assertEquals(0, transport.active.get()) } finally { release() }
            }
            assertFalse(entered.await(50, TimeUnit.MILLISECONDS))
            native.closeAll()
            future.get(5, TimeUnit.SECONDS)
            try { source.open(DataSpec(Uri.parse(URL))); fail("Old loader reopened after handoff") } catch (_: IOException) { }
            val replacement = native.createDataSource()
            repeat(2) {
                replacement.open(DataSpec(Uri.parse(URL)))
                assertEquals(1, replacement.read(ByteArray(1), 0, 1))
                replacement.close()
            }
            assertEquals(0, transport.active.get())
        } finally { native.closeAll(); executor.shutdownNow() }
    }

    @Test fun `phone disk caps charge partial writes and retain a free space floor`() {
        var free = LiveBufferDisk.FREE_FLOOR + 128L * 1024 * 1024
        val disk = LiveBufferDisk(temporary.newFolder(), { free })
        try {
            disk.create()
            assertEquals(64L * 1024 * 1024, disk.limit)
            disk.beforeWrite(60 * 1024 * 1024 - 100)
            try { disk.beforeWrite(1024); fail("Partial output must count") } catch (_: IOException) { }
            free = LiveBufferDisk.FREE_FLOOR - 1
            try { disk.refresh(); fail("Free space floor must stop writes") } catch (_: IOException) { }
        } finally { disk.deleteOwned() }
    }

    @Test fun `new capture removes only stale marked sessions and keeps another active owner`() {
        val base = temporary.newFolder()
        val stale = File(base, UUID.randomUUID().toString()).apply { mkdir(); File(this, ".owner").writeText(name) }
        val unknown = File(base, "family-recording").apply { mkdir(); File(this, "keep.ts").writeText("keep") }
        val first = LiveBufferDisk(base, { 1024L * 1024 * 1024 })
        val second = LiveBufferDisk(base, { 1024L * 1024 * 1024 })
        try {
            first.create(); second.create()
            assertFalse(stale.exists()); assertTrue(unknown.exists()); assertTrue(first.dir.exists())
            assertTrue(second.dir.exists())
        } finally { first.deleteOwned(); second.deleteOwned() }
        assertTrue(unknown.exists())
    }

    @Test fun `pause rewind and replay options keep separate admission semantics with bounded minutes`() {
        assertFalse(LiveBufferOptions(false, true, false, 10).startsAtTune(true, false))
        assertFalse(options.startsAtTune(true, false))
        assertTrue(options.copy(rewind = true).startsAtTune(true, false))
        assertTrue(options.copy(pause = false).startsAtTune(false, true))
        assertFalse(options.copy(replay = false).startsAtTune(false, true))
        assertEquals(60.0, options.copy(minutes = 0).windowSeconds, 0.0)
        assertEquals(1800.0, options.copy(minutes = Int.MAX_VALUE).windowSeconds, 0.0)
    }

    @Test fun `unsupported range and low latency HLS cache layouts are rejected`() {
        for (tag in listOf("#EXT-X-BYTERANGE:10@0", "#EXT-X-MAP:URI=\"init\",BYTERANGE=\"10@0\"", "#EXT-X-PART:DURATION=1,URI=\"part\"")) {
            try { LiveBufferHls.parseMedia("#EXTM3U\n$tag\n#EXTINF:6,\nseg.ts\n"); fail(tag) } catch (_: IOException) { }
        }
    }

    private fun disk() = LiveBufferDisk(temporary.newFolder(), { 1024L * 1024 * 1024 })
    private fun capture(disk: LiveBufferDisk, transport: FixtureTransport, continuous: Boolean,
        ready: suspend (File, Boolean, Long) -> Unit) = LiveBufferCapture(disk, transport, URL, emptyMap(), continuous,
        false, options, null, null, { true }, onReady = ready)

    private class FixtureTransport(
        private val payloads: Map<String, ByteArray>,
        private val blockAtEnd: Boolean = false,
        private val resolvedUrls: Map<String, String> = emptyMap(),
    ) : DataSource.Factory {
        val opens = AtomicInteger(); val active = AtomicInteger(); val peak = AtomicInteger(); val reachedEof = AtomicBoolean()
        val requests: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile var lastSpec: DataSpec? = null
        override fun createDataSource(): DataSource = object : DataSource {
            private var data: ByteArrayDataSource? = null
            private var uri: Uri? = null
            private var closed = AtomicBoolean(true)
            private var stop = CountDownLatch(1)
            override fun open(dataSpec: DataSpec): Long {
                val requested = dataSpec.uri.toString()
                uri = Uri.parse(resolvedUrls[requested] ?: requested); lastSpec = dataSpec
                val payload = payloads[requested] ?: throw IOException("Unexpected fixture URL")
                requests += requested
                opens.incrementAndGet(); closed.set(false); stop = CountDownLatch(1)
                peak.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
                return ByteArrayDataSource(payload).also { data = it }.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (closed.get()) throw IOException("closed")
                val count = data!!.read(buffer, offset, length)
                if (count == C.RESULT_END_OF_INPUT) {
                    if (blockAtEnd) { check(stop.await(5, TimeUnit.SECONDS)); throw IOException("closed") }
                    reachedEof.set(true)
                }
                return count
            }
            override fun close() {
                try { if (closed.compareAndSet(false, true)) { active.decrementAndGet(); stop.countDown(); data?.close() } }
                finally { uri = null } // Match Media3's HTTP source lifetime, including redirected URIs.
            }
            override fun getUri(): Uri? = uri
            override fun addTransferListener(transferListener: TransferListener) {}
        }
    }
    companion object { private const val URL = "https://fixture.invalid/channel.ts" }
}

internal object LiveBufferFixtures {
    fun ts(): ByteArray = pat() + pmt() + clock(0) + clock(180_000) + clock(720_000)
    private fun packet(pid: Int, start: Boolean = false) = ByteArray(188) { 0xff.toByte() }.also {
        it[0] = 0x47; it[1] = ((pid shr 8) or if (start) 0x40 else 0).toByte(); it[2] = pid.toByte(); it[3] = 0x10
    }
    private fun pat() = packet(0, true).also {
        it[4] = 0; it[5] = 0; it[6] = 0xb0.toByte(); it[7] = 13; it[13] = 0; it[14] = 1; it[15] = 0xe0.toByte(); it[16] = 100
    }
    private fun pmt() = packet(100, true).also { it[4] = 0; it[5] = 2; it[13] = 0xe1.toByte(); it[14] = 0 }
    private fun clock(ticks: Long) = packet(256).also {
        it[3] = 0x30; it[4] = 7; it[5] = 0x50
        it[6] = (ticks shr 25).toByte(); it[7] = (ticks shr 17).toByte(); it[8] = (ticks shr 9).toByte(); it[9] = (ticks shr 1).toByte()
        it[10] = (((ticks and 1) shl 7) or 0x7e).toByte(); it[11] = 0
    }
}
