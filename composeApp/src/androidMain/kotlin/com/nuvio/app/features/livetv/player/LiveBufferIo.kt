package com.nuvio.app.features.livetv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One buffer owns the provider while native playback reads its files. Native HLS may still
 * load audio/video concurrently when no buffer owns it. Leases may close on another thread. */
internal object LiveBufferProviderGate {
    private val monitor = Object()
    private var readers = 0
    private var writer = false
    fun acquire(exclusive: Boolean, valid: () -> Boolean): () -> Unit {
        synchronized(monitor) {
            while (writer || (exclusive && readers != 0)) {
                if (!valid()) throw IOException("Live buffer cancelled")
                monitor.wait(100)
            }
            if (!valid()) throw IOException("Live buffer cancelled")
            if (exclusive) writer = true else readers++
        }
        val closed = AtomicBoolean()
        return {
            if (closed.compareAndSet(false, true)) synchronized(monitor) {
                if (exclusive) writer = false else readers--
                monitor.notifyAll()
            }
        }
    }
}

/** Tracks the direct player loaders, so pause transfers its connection before capture opens. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferNativeReads(private val upstream: DataSource.Factory) : DataSource.Factory {
    private val sources = LinkedHashSet<Tracked>()
    private val epoch = AtomicInteger()
    override fun createDataSource(): DataSource = Tracked(upstream.createDataSource(), epoch.get())
    fun closeAll() {
        epoch.incrementAndGet() // A loader created before handoff must not open after it.
        val active = synchronized(sources) { sources.toList() }
        active.forEach { runCatching { it.close() } }
    }

    private inner class Tracked(private val source: DataSource, private val generation: Int) : DataSource {
        @Volatile private var closed = false
        private var release: (() -> Unit)? = null
        private var operations = 0
        private val lock = Any()
        private fun <T> operation(block: () -> T): T {
            synchronized(lock) { if (closed || generation != epoch.get()) throw IOException("Player read cancelled"); operations++ }
            try { return block() } finally {
                synchronized(lock) { operations--; if (closed && operations == 0) releaseLease() }
            }
        }
        private fun releaseLease() { release?.invoke(); release = null }
        override fun open(dataSpec: DataSpec): Long {
            synchronized(lock) {
                if (operations != 0) throw IOException("Player loader still closing")
                closed = false
            }
            return operation {
                synchronized(sources) { sources += this }
                try {
                    if (dataSpec.uri.scheme in setOf("http", "https")) {
                        val lease = LiveBufferProviderGate.acquire(false) { !closed && generation == epoch.get() }
                        synchronized(lock) { release = lease; if (closed) releaseLease() }
                    }
                    if (closed || generation != epoch.get()) throw IOException("Player read cancelled")
                    source.open(dataSpec)
                } catch (failure: Throwable) { close(); throw failure }
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = operation { source.read(buffer, offset, length) }
        override fun close() {
            closed = true
            try { source.close() } finally {
                synchronized(sources) { sources -= this }
                synchronized(lock) { if (operations == 0) releaseLease() }
            }
        }
        override fun getUri(): Uri? = source.uri
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
        override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)
    }
}

/** GET-only adapter over the same protected Media3 transport as playback, including portal
 * validation and VPN policy. Register before open so cancellation also closes a blocked open. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferConnections(
    private val factory: DataSource.Factory,
    private val valid: () -> Boolean,
) {
    private val sources = LinkedHashSet<DataSource>()
    fun open(url: String, headers: Map<String, String>): LiveBufferResponse {
        if (!valid() || Uri.parse(url).scheme !in setOf("http", "https")) throw IOException("Invalid live buffer source")
        val source = factory.createDataSource()
        synchronized(sources) { if (!valid()) throw IOException("Live buffer cancelled"); sources += source }
        try {
            val length = source.open(DataSpec.Builder().setUri(url).setHttpRequestHeaders(headers).build())
            if (!valid()) throw IOException("Live buffer cancelled")
            val response = LiveBufferResponse(source, length, valid) { synchronized(sources) { sources -= source } }
            return response
        } catch (failure: Throwable) {
            runCatching { source.close() }
            synchronized(sources) { sources -= source }
            throw failure
        }
    }
    fun closeAll() {
        synchronized(sources) { sources.toList() }.forEach { runCatching { it.close() } }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferResponse(
    private val source: DataSource,
    val contentLengthLong: Long,
    private val valid: () -> Boolean,
    private val onClose: () -> Unit,
) {
    private val closed = AtomicBoolean()
    // Media3 clears its URI on close; relative HLS links still need the resolved response URL.
    val url: Uri? = source.uri
    val inputStream: InputStream = object : InputStream() {
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!valid() || closed.get()) throw IOException("Live buffer cancelled")
            if (len == 0) return 0
            return source.read(b, off, len).let { if (it == C.RESULT_END_OF_INPUT) -1 else it }
        }
        override fun close() = disconnect()
    }
    fun disconnect() { if (closed.compareAndSet(false, true)) try { source.close() } finally { onClose() } }
}
