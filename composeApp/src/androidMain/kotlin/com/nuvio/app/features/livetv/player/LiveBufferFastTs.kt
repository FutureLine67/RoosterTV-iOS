package com.nuvio.app.features.livetv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import java.io.File
import java.io.IOException

/** TV's forward-live/history split, using Mobile's existing authorized transport and disk limits. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveBufferFastTs(
    private val disk: LiveBufferDisk,
    private val connections: LiveBufferConnections,
    private val sourceUrl: String,
    private val headers: Map<String, String>,
    private val options: LiveBufferOptions,
    private val current: () -> Boolean,
    private val progress: (trimmedMs: Long, savedMs: Long) -> Unit,
    private val onLive: suspend (LiveBufferTsFeed) -> Unit,
    private val onHistory: suspend (File) -> Unit,
) {
    val feed = LiveBufferTsFeed(sourceUrl, current)
    @Volatile var historyAvailable = true
        private set

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun run(): Unit = coroutineScope {
        // Disk setup and a slow archive never delay the forward decoder's first bytes.
        val archive = launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) { saveHistory() }
        try {
            onLive(feed)
            try { withTimeout(5_000) { feed.firstReader.await() } }
            catch (timeout: TimeoutCancellationException) { throw IOException("Live decoder did not attach", timeout) }
            currentCoroutineContext().ensureActive()
            if (!current()) throw IOException("Live capture retired")
            val response = connections.open(sourceUrl, headers)
            try {
                val input = response.inputStream
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (!current()) throw IOException("Live capture retired")
                    val count = input.read(buffer)
                    if (!current()) throw IOException("Live capture retired")
                    if (count < 0) throw IOException("Live transport ended")
                    if (count == 0) continue
                    feed.receivedBytes = true
                    feed.bytes.append(buffer, count)
                }
            } finally { response.disconnect() }
        } finally {
            feed.retire()
            archive.join()
        }
    }

    private suspend fun saveHistory() {
        var writer: TsSegmenter? = null
        try {
            disk.create()
            writer = TsSegmenter(disk.dir, keepSec = options.windowSeconds, sharedLive = true,
                maxBytes = disk.limit * 3 / 4,
                beforeWrite = { if (!current()) throw IOException("Live capture retired"); disk.beforeWrite(it) },
                onSegment = { disk.refresh() })
            val buffer = ByteArray(64 * 1024)
            var position = 0L
            var lastBoundary = -1L
            var published = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!current()) throw IOException("Live capture retired")
                val count = feed.bytes.readHistory(position, buffer, lastBoundary)
                if (!current()) throw IOException("Live capture retired")
                when (count) {
                    -1 -> return
                    LiveTsBuffer.DISCONTINUITY -> { writer.reconnected(); lastBoundary = position }
                    else -> { writer.write(buffer, 0, count); position += count }
                }
                progress((writer.trimmedSec * 1000).toLong(), (writer.totalSec * 1000).toLong())
                if (!published && writer.playlist.isFile) { published = true; onHistory(writer.playlist) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { historyAvailable = false; progress(0, 0) }
        finally { feed.bytes.releaseHistory(); runCatching { writer?.discard() } }
    }
}
