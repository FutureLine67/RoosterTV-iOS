package com.nuvio.app.features.livetv.record.documents

import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Real loopback/worker clocks. No storage provider, codec, virtual time or account is used. */
class RecordingDocumentRangeServerTest {
    private class Access(override val length: Long = 29, val chunk: Int = 3) : RecordingDocumentReadAccess {
        override val sessionId = "owned-session"
        override val title = "Saved program"
        override val mime = "video/mp2t"
        val current = AtomicBoolean(true)
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val cancelled = AtomicInteger()
        val closes = AtomicInteger()
        val closed = CountDownLatch(1)
        var reader: ((Long, ByteArray, Int, Int) -> Int)? = null
        override fun isCurrent() = current.get()
        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            check(count in 1..64 * 1024)
            calls.incrementAndGet()
            val running = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, running) }
            try {
                return reader?.invoke(position, buffer, offset, count) ?: run {
                    val take = minOf(count.toLong(), chunk.toLong(), length - position).toInt()
                    if (take <= 0) -1 else {
                        for (i in 0 until take) buffer[offset + i] = byteAt(position + i)
                        take
                    }
                }
            } finally { active.decrementAndGet() }
        }
        override fun cancelReads() { cancelled.incrementAndGet() }
        override fun close() { check(active.get() == 0); closes.incrementAndGet(); closed.countDown() }
    }

    private data class Reply(val status: Int, val headers: Map<String, String>, val bytes: ByteArray)
    private fun socket(server: RecordingDocumentRangeServer): Socket = URI(server.url).let {
        Socket().apply { soTimeout = 3000; connect(java.net.InetSocketAddress(it.host, it.port), 3000) }
    }
    private fun send(socket: Socket, server: RecordingDocumentRangeServer, method: String = "GET",
        headers: String = "", path: String = URI(server.url).rawPath) {
        val request = "$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\n$headers\r\n"
        socket.getOutputStream().write(request.toByteArray(StandardCharsets.US_ASCII))
        socket.getOutputStream().flush()
    }
    private fun read(socket: Socket): Reply {
        val input = socket.getInputStream()
        val header = ByteArrayOutputStream()
        var state = 0
        while (state != 4) {
            val b = input.read()
            if (b < 0) throw IOException("Response ended before headers")
            header.write(b); check(header.size() <= 8192)
            state = when { state == 0 && b == 13 -> 1; state == 1 && b == 10 -> 2
                state == 2 && b == 13 -> 3; state == 3 && b == 10 -> 4; b == 13 -> 1; else -> 0 }
        }
        val lines = header.toString("US-ASCII").split("\r\n")
        val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        if (headers["content-length"] == "0") return Reply(lines.first().split(' ')[1].toInt(), headers, byteArrayOf())
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            bytes.write(buffer, 0, count); check(bytes.size() <= 1024 * 1024)
        }
        return Reply(lines.first().split(' ')[1].toInt(), headers, bytes.toByteArray())
    }
    private fun request(server: RecordingDocumentRangeServer, method: String = "GET", headers: String = "", path: String = URI(server.url).rawPath): Reply =
        socket(server).use { send(it, server, method, headers, path); read(it) }
    private fun retire(server: RecordingDocumentRangeServer, access: Access) {
        server.close(); server.close()
        assertTrue(access.closed.await(3, TimeUnit.SECONDS), "Real IO retirement must release the access")
        assertEquals(1, access.cancelled.get()); assertEquals(1, access.closes.get())
    }
    private fun hold(latch: CountDownLatch) {
        var interrupted = false
        while (true) try { latch.await(); break } catch (_: InterruptedException) { interrupted = true }
        if (interrupted) Thread.currentThread().interrupt()
    }

    @Test fun fullGetAndCrossPartShortReadsProduceExactLengthAndHeaders() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            val full = request(server)
            assertEquals(200, full.status); assertEquals("29", full.headers["content-length"])
            assertEquals("video/mp2t", full.headers["content-type"]); assertEquals("bytes", full.headers["accept-ranges"])
            assertEquals("close", full.headers["connection"])
            assertContentEquals(ByteArray(29) { byteAt(it.toLong()) }, full.bytes)
            val partial = request(server, headers = "rAnGe: bytes=4-12\r\n")
            assertEquals(206, partial.status); assertEquals("bytes 4-12/29", partial.headers["content-range"])
            assertEquals("9", partial.headers["content-length"])
            assertContentEquals(ByteArray(9) { byteAt(4L + it) }, partial.bytes)
            assertTrue(access.calls.get() > 2, "Short source reads must be joined rather than treated as EOF")
        } finally { retire(server, access) }
    }

    @Test fun headUsesTheSameRangeHeadersWithoutReadingMediaAndPauseKeepsItsSession() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            val result = request(server, "HEAD", "Range: bytes=4-12\r\n")
            assertEquals(206, result.status); assertEquals("9", result.headers["content-length"])
            assertEquals("bytes 4-12/29", result.headers["content-range"])
            assertTrue(result.bytes.isEmpty()); assertEquals(0, access.calls.get())
            assertTrue(server.isCurrent(), "No active socket does not retire a paused user session")
        } finally { retire(server, access) }
    }

    @Test fun suffixOpenEndedAndLongOffsetsStayExactWithoutWholeRecordBuffering() {
        val access = Access(Long.MAX_VALUE)
        val server = RecordingDocumentRangeServer.start(access)
        try {
            for (header in listOf("bytes=-5", "bytes=${Long.MAX_VALUE - 5}-")) {
                val result = request(server, headers = "Range: $header\r\n")
                assertEquals(206, result.status); assertEquals("5", result.headers["content-length"])
                assertEquals("bytes ${Long.MAX_VALUE - 5}-${Long.MAX_VALUE - 1}/${Long.MAX_VALUE}", result.headers["content-range"])
                assertContentEquals(ByteArray(5) { byteAt(Long.MAX_VALUE - 5 + it) }, result.bytes)
            }
        } finally { retire(server, access) }
    }

    @Test fun malformedMultipleOverflowAndConflictingRangesAreRejectedBeforeMediaRead() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            for (header in listOf("Range: bytes=29-\r\n", "Range: bytes=4-3\r\n", "Range: bytes=0-1,4-5\r\n",
                "Range: bytes=9223372036854775808-\r\n", "Range: bytes=-0\r\n", "Range: nope\r\n",
                "Range: bytes=0-1\r\nRange: bytes=4-5\r\n")) {
                val result = request(server, headers = header)
                assertEquals(416, result.status, header); assertTrue(result.bytes.isEmpty())
            }
            assertEquals(0, access.calls.get())
            assertEquals(206, request(server, headers = "Range: bytes=0-1\r\nRange: bytes=0-1\r\n").status)
        } finally { retire(server, access) }
    }

    @Test fun exactPrivateTokenMethodAndRequestBodyBoundaryDoNotExposeAnyMedia() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            for (path in listOf("/", "/../", URI(server.url).rawPath + "?extra=1", "/" + "0".repeat(64)))
                assertEquals(404, request(server, path = path).status)
            assertEquals(405, request(server, method = "POST").status)
            assertEquals(400, request(server, headers = "Content-Length: 1\r\n").status)
            assertEquals(400, request(server, headers = "Transfer-Encoding: chunked\r\n").status)
            assertEquals(0, access.calls.get())
            assertTrue(Regex("/[a-f0-9]{64}").matches(URI(server.url).rawPath))
            assertFalse(server.url.contains(access.sessionId)); assertFalse(server.url.contains(access.title))
        } finally { retire(server, access) }
    }

    @Test fun oversizedHeadersCannotGrowBuffersOrReachTheSource() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            assertEquals(431, request(server, headers = "X-Large: ${"x".repeat(2500)}\r\n").status)
            val many = (1..100).joinToString("") { "X-Entry: ${"x".repeat(90)}\r\n" }
            assertEquals(431, request(server, headers = many).status)
            assertEquals(0, access.calls.get())
        } finally { retire(server, access) }
    }

    @Test fun unfinishedHeadersHaveAnAbsoluteBudgetBeforeAnyMediaRead() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            socket(server).use { peer ->
                peer.soTimeout = 7000
                val began = System.nanoTime()
                peer.getOutputStream().write('G'.code); peer.getOutputStream().flush()
                assertEquals(-1, peer.getInputStream().read())
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 6500)
            }
            assertEquals(0, access.calls.get()); assertTrue(server.isCurrent())
        } finally { retire(server, access) }
    }

    @Test fun earlyEofZeroReadOrReadFailureAbortsRatherThanFabricatingThePromisedBytes() {
        for (mode in 0..2) {
            val access = Access(20).apply { reader = { position, buffer, offset, _ ->
                if (position < 3) { for (i in 0..2) buffer[offset + i] = byteAt(i.toLong()); 3 }
                else when (mode) { 0 -> -1; 1 -> 0; else -> throw IOException("Synthetic read failure") }
            } }
            val server = RecordingDocumentRangeServer.start(access)
            try {
                val result = request(server)
                assertEquals(200, result.status); assertEquals("20", result.headers["content-length"])
                assertContentEquals(ByteArray(3) { byteAt(it.toLong()) }, result.bytes)
                assertEquals(2, access.calls.get())
            } finally { retire(server, access) }
        }
    }

    @Test fun twoActualReadersRemainBoundedAndCloseKeepsAccessUntilBothReallyRetire() {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val access = Access().apply { reader = { _, _, _, _ -> entered.countDown(); hold(release); -1 } }
        val server = RecordingDocumentRangeServer.start(access)
        val first = socket(server); val second = socket(server)
        try {
            send(first, server); send(second, server)
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            socket(server).use { third ->
                runCatching { send(third, server) }
                val response = runCatching { third.getInputStream().read() }
                if (response.isFailure) assertFalse(response.exceptionOrNull() is SocketTimeoutException, "Over-capacity peers must close, not become another waiting reader")
                else assertEquals(-1, response.getOrThrow())
            }
            assertEquals(2, access.calls.get()); assertEquals(2, access.peak.get())
            server.close()
            assertEquals(1, access.cancelled.get()); assertEquals(0, access.closes.get())
            assertFalse(server.isCurrent()); assertEquals(2, access.active.get())
            release.countDown()
            assertTrue(access.closed.await(3, TimeUnit.SECONDS)); assertEquals(0, access.active.get())
            assertEquals(1, access.closes.get())
        } finally { release.countDown(); first.close(); second.close(); retire(server, access) }
    }

    @Test fun staleCoreOwnerRetiresTheSessionWithoutAddingAnyForegroundRequirement() {
        val access = Access()
        val server = RecordingDocumentRangeServer.start(access)
        try {
            assertTrue(server.isCurrent())
            access.current.set(false)
            assertTrue(access.closed.await(3, TimeUnit.SECONDS), "Pure owner monitor must retire stale sessions")
            assertFalse(server.isCurrent()); assertEquals(0, access.calls.get())
        } finally { retire(server, access) }
    }

    @Test fun aNonReadingPeerWithLargeResponseCannotPreventExplicitCloseFromRetiringItsWorker() {
        val entered = CountDownLatch(1)
        val access = Access(1L shl 32, chunk = 64 * 1024).apply { reader = { position, buffer, offset, count ->
            entered.countDown(); for (i in 0 until count) buffer[offset + i] = byteAt(position + i); count
        } }
        val server = RecordingDocumentRangeServer.start(access)
        val peer = socket(server).apply { receiveBufferSize = 1024 }
        try {
            send(peer, server); assertTrue(entered.await(3, TimeUnit.SECONDS))
            server.close()
            assertTrue(access.closed.await(3, TimeUnit.SECONDS)); assertEquals(0, access.active.get())
            assertTrue(access.peak.get() <= 2)
        } finally { peer.close(); retire(server, access) }
    }

    @Test fun realBindFailureClosesOnlyTheNewAccessAndLeavesAnotherListenerAlone() {
        val access = Access()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { held ->
            assertFailsWith<IOException> {
                RecordingDocumentRangeServer.start(access) { ServerSocket(held.localPort, 1, InetAddress.getByName("127.0.0.1")) }
            }
            assertFalse(held.isClosed); assertEquals(1, access.cancelled.get()); assertEquals(1, access.closes.get())
        }
    }

    @Test fun concurrentSocketAdmissionAndCloseNeverLeaveAnAcceptedPeerWaitingAfterRetirement() {
        val callers = Executors.newFixedThreadPool(2)
        try {
            repeat(40) {
                val access = Access()
                val server = RecordingDocumentRangeServer.start(access)
                val begin = CountDownLatch(1)
                val connected = CountDownLatch(2)
                val peers = (1..2).map {
                    callers.submit<Boolean> {
                        val peer = try { socket(server) } catch (_: IOException) { connected.countDown(); return@submit false }
                        peer.use {
                            connected.countDown(); begin.await()
                            runCatching { send(peer, server, "HEAD") }
                            try {
                                val input = peer.getInputStream()
                                while (input.read() >= 0) { }
                                true
                            } catch (_: SocketTimeoutException) { false }
                            catch (_: IOException) { true } // A listener/client close may reset a pending handshake.
                        }
                    }
                }
                try {
                    assertTrue(connected.await(3, TimeUnit.SECONDS), "Both real peers must connect before the close race")
                    begin.countDown(); server.close()
                    peers.forEach { assertTrue(it.get(4, TimeUnit.SECONDS), "Accepted client survived session retirement") }
                    assertTrue(access.closed.await(3, TimeUnit.SECONDS)); assertEquals(0, access.active.get())
                } finally { begin.countDown(); retire(server, access) }
            }
        } finally { callers.shutdownNow(); assertTrue(callers.awaitTermination(3, TimeUnit.SECONDS)) }
    }

    @Test fun closingAnOldSessionDoesNotRetireAnotherServersAccessOrToken() {
        val old = Access(); val next = Access()
        val first = RecordingDocumentRangeServer.start(old)
        val second = RecordingDocumentRangeServer.start(next)
        try {
            assertNotEquals(URI(first.url).rawPath, URI(second.url).rawPath)
            retire(first, old)
            assertTrue(second.isCurrent()); assertEquals(0, next.closes.get())
            assertEquals(200, request(second, "HEAD").status)
        } finally { retire(first, old); retire(second, next) }
    }

    companion object { private fun byteAt(position: Long) = (position % 251).toByte() }
}
