package com.nuvio.app.features.livetv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class LiveBufferOpen(val generation: Long, val spec: DataSpec) {
    val token = Any()
    var position = spec.position
    var attached = false
    var started = false
    var ended = false
    var closed = false
    var source: DataSource? = null
}

/** One decoder cursor over one capture's bounded byte feed. The protected capture owns HTTP. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferTsFeed(private val sourceUrl: String, private val current: () -> Boolean) : DataSource.Factory {
    val bytes = LiveTsBuffer()
    val firstReader = CompletableDeferred<Unit>()
    @Volatile var receivedBytes = false
    @Volatile private var retired = false
    fun retire() { retired = true; bytes.stop(); firstReader.cancel() }
    private fun checkCurrent() { if (retired || !current()) throw IOException("Live feed retired") }

    override fun createDataSource(): DataSource = createDataSource { true }

    /** The exact route attempt also owns admission when this feed is behind a wrapper. */
    internal fun createDataSource(routeCurrent: () -> Boolean): DataSource = object : DataSource {
        private val lock = Any()
        private val listeners = CopyOnWriteArrayList<TransferListener>()
        private var generation = 0L
        private var active: LiveBufferOpen? = null
        private fun checkOwned(attempt: LiveBufferOpen) {
            checkCurrent()
            if (!routeCurrent() || active !== attempt || attempt.closed || generation != attempt.generation)
                throw IOException("Live feed open retired")
        }
        private fun notify(attempt: LiveBufferOpen, call: (TransferListener) -> Unit) {
            for (listener in listeners) {
                synchronized(lock) { checkOwned(attempt) }
                call(listener)
                synchronized(lock) { checkOwned(attempt) }
            }
        }
        private fun retire(attempt: LiveBufferOpen) {
            val end = synchronized(lock) {
                if (active === attempt) active = null
                if (attempt.closed) return
                attempt.closed = true
                if (attempt.attached) { bytes.detach(attempt.token); attempt.attached = false }
                (attempt.started && !attempt.ended).also { if (it) attempt.ended = true }
            }
            if (end) for (listener in listeners) listener.onTransferEnd(this, attempt.spec, false)
        }
        override fun open(dataSpec: DataSpec): Long {
            if (dataSpec.uri.toString() != sourceUrl || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) throw IOException("Not this live feed")
            val attempt = synchronized(lock) {
                checkCurrent()
                if (!routeCurrent() || active != null) throw IOException("Live feed already open or retired")
                LiveBufferOpen(generation, dataSpec).also { active = it }
            }
            try {
                notify(attempt) { it.onTransferInitializing(this, dataSpec, false) }
                synchronized(lock) {
                    checkOwned(attempt)
                    bytes.attach(attempt.token, dataSpec.position)
                    attempt.attached = true
                    attempt.started = true
                }
                notify(attempt) { it.onTransferStart(this, dataSpec, false) }
                synchronized(lock) {
                    checkOwned(attempt)
                    // Both callback phases survived this exact attempt. No closed or
                    // replaced reader may authorize the protected provider producer.
                    firstReader.complete(Unit)
                }
                return C.LENGTH_UNSET.toLong()
            } catch (failure: Throwable) {
                runCatching { retire(attempt) }.onFailure(failure::addSuppressed)
                throw failure
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val attempt = synchronized(lock) { (active ?: throw IOException("Live feed not open")).also { checkOwned(it) } }
            val count = bytes.readLive(attempt.token, attempt.position, buffer, offset, length)
            synchronized(lock) { checkOwned(attempt); if (count > 0) attempt.position += count }
            if (count > 0) notify(attempt) { it.onBytesTransferred(this, attempt.spec, false, count) }
            return count
        }
        override fun getUri(): Uri? = synchronized(lock) { active?.spec?.uri }
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun addTransferListener(transferListener: TransferListener) { listeners.addIfAbsent(transferListener) }
        override fun close() {
            val previous = synchronized(lock) { generation++; active.also { active = null } }
            previous?.let(::retire)
        }
    }
}

/** Resolve each request separately; subtitles and every other URL keep their original transport. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferTsRoute(
    private val sourceUrl: String,
    private val feed: () -> LiveBufferTsFeed?,
    private val fallback: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private val lock = Any()
        private val listeners = CopyOnWriteArrayList<TransferListener>()
        private var generation = 0L
        private var active: LiveBufferOpen? = null
        private fun current(attempt: LiveBufferOpen): Boolean = synchronized(lock) {
            active === attempt && !attempt.closed && generation == attempt.generation
        }
        private fun checkOwned(attempt: LiveBufferOpen) { if (!current(attempt)) throw IOException("Live route open retired") }
        private fun retire(attempt: LiveBufferOpen) {
            val source = synchronized(lock) {
                if (active === attempt) active = null
                if (attempt.closed) return
                attempt.closed = true
                attempt.source.also { attempt.source = null }
            }
            source?.close()
        }
        private fun guard(attempt: LiveBufferOpen): TransferListener {
            val owner = this
            fun dispatch(call: (TransferListener) -> Unit) {
                checkOwned(attempt)
                for (listener in listeners) { checkOwned(attempt); call(listener); checkOwned(attempt) }
                checkOwned(attempt)
            }
            return object : TransferListener {
                override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) =
                    dispatch { it.onTransferInitializing(owner, spec, network) }
                override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) =
                    dispatch { it.onTransferStart(owner, spec, network) }
                override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) =
                    dispatch { it.onBytesTransferred(owner, spec, network, count) }
                override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) {
                    val deliver = synchronized(lock) { (!attempt.ended).also { attempt.ended = true } }
                    if (deliver) for (listener in listeners) listener.onTransferEnd(owner, spec, network)
                }
            }
        }
        override fun open(dataSpec: DataSpec): Long {
            val attempt = synchronized(lock) {
                if (active != null) throw IOException("Live route already open")
                LiveBufferOpen(generation, dataSpec).also { active = it }
            }
            var selected: DataSource? = null
            var installed = false
            try {
                val ownedFeed = feed()?.takeIf { dataSpec.uri.toString() == sourceUrl }
                val opened = ownedFeed?.createDataSource { current(attempt) } ?: fallback.createDataSource()
                selected = opened
                synchronized(lock) { checkOwned(attempt); attempt.source = opened; installed = true }
                opened.addTransferListener(guard(attempt))
                checkOwned(attempt)
                val length = opened.open(dataSpec)
                checkOwned(attempt)
                return length
            } catch (failure: Throwable) {
                if (installed) runCatching { retire(attempt) }.onFailure(failure::addSuppressed)
                else {
                    runCatching { selected?.close() }.onFailure(failure::addSuppressed)
                    runCatching { retire(attempt) }.onFailure(failure::addSuppressed)
                }
                throw failure
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val (attempt, source) = synchronized(lock) {
                val owned = active ?: throw IOException("Live route not open")
                checkOwned(owned)
                owned to (owned.source ?: throw IOException("Live route not open"))
            }
            val count = source.read(buffer, offset, length)
            checkOwned(attempt)
            return count
        }
        override fun getUri(): Uri? = synchronized(lock) { active?.source }?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = synchronized(lock) { active?.source }?.responseHeaders.orEmpty()
        override fun addTransferListener(transferListener: TransferListener) { listeners.addIfAbsent(transferListener) }
        override fun close() {
            val previous = synchronized(lock) { generation++; active.also { active = null } }
            previous?.let(::retire)
        }
    }
}
