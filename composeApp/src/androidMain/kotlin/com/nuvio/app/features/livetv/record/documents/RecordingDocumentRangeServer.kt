package com.nuvio.app.features.livetv.record.documents

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A fixed completed logical recording, never a URI/path proxy or a whole-recording cache. */
internal class RecordingDocumentRangeServer private constructor(
    private val access: RecordingDocumentReadAccess,
    private val listener: ServerSocket,
    private val token: String,
) : RecordingDocumentReadSession {
    override val sessionId = access.sessionId
    override val title = access.title
    val url = "http://127.0.0.1:${listener.localPort}/$token"
    private val mime = access.mime
    private val length = access.length
    private val closed = AtomicBoolean()
    private val finalClose = AtomicBoolean()
    private val clients = ConcurrentHashMap<Socket, Client>()
    private val admission = Any()
    private val threadLabel = token.take(8)
    private val workers = ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_CLIENTS),
        { runnable -> Thread(runnable, "recording-doc-read-$threadLabel").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy())
    private val acceptor = Thread({ acceptLoop() }, "recording-doc-http-$threadLabel").apply { isDaemon = true }

    private class Client(val socket: Socket) {
        @Volatile var phase = HEADER
        @Volatile var phaseAt = System.nanoTime()
        fun phase(next: Int) { phaseAt = System.nanoTime(); phase = next }
    }

    override fun isCurrent() = !closed.get() && runCatching { access.isCurrent() }.getOrDefault(false)

    /** No provider query, fsync or join here. Work reservations outlive blocked IO children. */
    override fun close() {
        val retiring = synchronized(admission) {
            if (!closed.compareAndSet(false, true)) return
            // Admission cannot publish another client after this exact snapshot. Even
            // queued work discarded by shutdownNow owns an already-closed socket.
            clients.keys.toList().also { clients.clear() }
        }
        runCatching { listener.close() }
        retiring.forEach { runCatching { it.close() } }
        runCatching { access.cancelReads() }
        workers.shutdownNow()
        // This owner is created once per retired server, never per connection. A blocked
        // provider keeps its reservation; neither early release nor replacement workers.
        Thread({
            var interrupted = false
            while (acceptor.isAlive) try { acceptor.join() }
            catch (_: InterruptedException) { interrupted = true }
            while (!workers.isTerminated) try { workers.awaitTermination(1, TimeUnit.SECONDS) }
            catch (_: InterruptedException) { interrupted = true }
            if (finalClose.compareAndSet(false, true)) runCatching { access.close() }
            if (interrupted) Thread.currentThread().interrupt()
        }, "recording-doc-retire-$threadLabel").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        try {
            while (!closed.get()) {
                maintain()
                if (closed.get()) break
                val socket = try { listener.accept() }
                catch (_: SocketTimeoutException) { continue }
                if (!socket.inetAddress.isLoopbackAddress) { socket.close(); continue }
                val client = Client(socket)
                val accepted = synchronized(admission) {
                    if (closed.get() || clients.size >= MAX_CLIENTS) false
                    else { clients[socket] = client; true }
                }
                if (!accepted) { socket.close(); continue }
                try {
                    socket.soTimeout = HEADER_TIMEOUT_MS
                    socket.sendBufferSize = BUFFER_BYTES
                    socket.tcpNoDelay = true
                    workers.execute { serve(client) }
                } catch (_: RejectedExecutionException) {
                    clients.remove(socket); socket.close()
                } catch (_: IOException) {
                    clients.remove(socket); socket.close()
                }
            }
        } catch (_: IOException) { /* A closed listener has no replacement owner. */ }
        finally { close() }
    }

    private fun maintain() {
        if (!isCurrent()) { close(); return }
        val now = System.nanoTime()
        for (client in clients.values) {
            val ms = TimeUnit.NANOSECONDS.toMillis(now - client.phaseAt)
            when {
                // SO_TIMEOUT alone resets per received byte; cap the entire header too.
                client.phase == HEADER && ms >= HEADER_TIMEOUT_MS -> runCatching { client.socket.close() }
                // Cancel the source/FDs, retain reservations and await actual read retirement.
                client.phase == SOURCE && ms >= SOURCE_TIMEOUT_MS -> { close(); return }
                client.phase == WRITE && ms >= WRITE_TIMEOUT_MS -> runCatching { client.socket.close() }
            }
        }
    }

    private fun serve(client: Client) {
        try {
            client.socket.use { socket ->
                if (!isCurrent()) return@use
                val request = try { parse(socket.getInputStream()) }
                catch (failure: RequestFailure) { reply(socket, failure.status); return@use }
                if (!MessageDigest.isEqual(request.path.toByteArray(Charsets.US_ASCII), "/$token".toByteArray(Charsets.US_ASCII))) {
                    reply(socket, 404); return@use
                }
                if (request.method !in setOf("GET", "HEAD")) { reply(socket, 405); return@use }
                if (!isCurrent()) return@use
                val range = RecordingDocumentRanges.http(request.range, length)
                if (range == null) { reply(socket, 416, listOf("Content-Range: bytes */$length")); return@use }
                val partial = request.range != null
                val headers = buildList {
                    add("Content-Type: $mime"); add("Accept-Ranges: bytes"); add("Content-Length: ${range.count}")
                    if (partial) add("Content-Range: bytes ${range.start}-${range.start + range.count - 1}/$length")
                }
                client.phase(WRITE)
                reply(socket, if (partial) 206 else 200, headers, empty = false)
                if (request.method == "HEAD" || range.count == 0L) return@use
                val output = socket.getOutputStream()
                val buffer = ByteArray(BUFFER_BYTES)
                var position = range.start
                var remaining = range.count
                while (remaining > 0) {
                    if (!isCurrent() || socket.isClosed) return@use
                    client.phase(SOURCE)
                    val requested = minOf(remaining, buffer.size.toLong()).toInt()
                    val read = access.read(position, buffer, 0, requested)
                    if (read !in 1..requested) throw EOFException("Saved recording ended before its declared range")
                    if (!isCurrent() || socket.isClosed) return@use
                    client.phase(WRITE)
                    output.write(buffer, 0, read)
                    position += read; remaining -= read
                }
                output.flush()
            }
        } catch (_: Exception) {
            // Source failure retires the exact snapshot; no fallback/replacement reader.
            // A disconnected/paused network peer only loses its socket and can request a range.
            if (client.phase == SOURCE) close()
        } finally {
            runCatching { client.socket.close() }
            clients.remove(client.socket)
        }
    }

    private data class Request(val method: String, val path: String, val range: String?)
    private class RequestFailure(val status: Int) : IOException()

    private fun parse(input: InputStream): Request {
        var bytes = 0
        fun line(): String {
            val text = StringBuilder()
            while (true) {
                val value = input.read()
                if (value < 0) throw RequestFailure(400)
                if (++bytes > MAX_HEADER_BYTES || text.length >= MAX_LINE_BYTES) throw RequestFailure(431)
                if (value == '\n'.code) {
                    if (text.lastOrNull() != '\r') throw RequestFailure(400)
                    return text.dropLast(1).toString()
                }
                if (value !in 32..126 && value != '\r'.code && value != '\t'.code) throw RequestFailure(400)
                text.append(value.toChar())
            }
        }
        val first = line().split(' ')
        if (first.size != 3 || first[2] !in setOf("HTTP/1.0", "HTTP/1.1") || first[0].isEmpty()) throw RequestFailure(400)
        val ranges = mutableListOf<String>()
        val lengths = mutableListOf<String>()
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            val split = header.indexOf(':')
            if (split <= 0 || header[0].isWhitespace()) throw RequestFailure(400)
            val name = header.substring(0, split)
            if (name.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it != '-' }) throw RequestFailure(400)
            val value = header.substring(split + 1).trim()
            when (name.lowercase()) {
                "range" -> ranges += value
                "content-length" -> lengths += value
                "transfer-encoding" -> throw RequestFailure(400)
            }
        }
        if (lengths.any { it != "0" } || lengths.distinct().size > 1) throw RequestFailure(400)
        if (ranges.distinct().size > 1) throw RequestFailure(416)
        return Request(first[0], first[1], ranges.firstOrNull())
    }

    private fun reply(socket: Socket, status: Int, headers: List<String> = emptyList(), empty: Boolean = true) {
        val reason = when (status) { 200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 416 -> "Range Not Satisfiable"; 431 -> "Request Header Fields Too Large"; else -> "Error" }
        val text = buildString {
            append("HTTP/1.1 $status $reason\r\nConnection: close\r\nCache-Control: no-store\r\n")
            if (empty) append("Content-Length: 0\r\n")
            headers.forEach { append(it).append("\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().write(text.toByteArray(Charsets.US_ASCII))
    }

    companion object {
        private const val MAX_CLIENTS = 2
        private const val MAX_HEADER_BYTES = 8192
        private const val MAX_LINE_BYTES = 2048
        private const val BUFFER_BYTES = 64 * 1024
        private const val HEADER_TIMEOUT_MS = 5000
        private const val SOURCE_TIMEOUT_MS = 30_000L
        private const val WRITE_TIMEOUT_MS = 15_000L
        private const val HEADER = 0
        private const val SOURCE = 1
        private const val WRITE = 2

        fun start(access: RecordingDocumentReadAccess): RecordingDocumentRangeServer = start(access) {
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        }

        internal fun start(access: RecordingDocumentReadAccess, bind: () -> ServerSocket): RecordingDocumentRangeServer {
            var socket: ServerSocket? = null
            var server: RecordingDocumentRangeServer? = null
            try {
                require(access.length >= 0 && access.sessionId.length in 1..128 && access.isCurrent())
                require(Regex("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+").matches(access.mime))
                val bound = bind()
                socket = bound
                require(bound.isBound && bound.inetAddress.hostAddress == "127.0.0.1")
                bound.soTimeout = 250
                val random = ByteArray(32).also(SecureRandom()::nextBytes)
                val hex = "0123456789abcdef"
                val token = buildString(64) { for (byte in random) { val value = byte.toInt() and 255; append(hex[value ushr 4]); append(hex[value and 15]) } }
                return RecordingDocumentRangeServer(access, bound, token).also {
                    server = it
                    it.acceptor.start()
                }
            } catch (failure: Throwable) {
                val owned = server
                if (owned != null) owned.close()
                else {
                    runCatching { socket?.close() }
                    runCatching { access.cancelReads() }
                    runCatching { access.close() }
                }
                throw failure
            }
        }
    }
}
