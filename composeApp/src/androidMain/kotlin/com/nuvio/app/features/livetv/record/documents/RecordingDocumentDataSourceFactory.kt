package com.nuvio.app.features.livetv.record.documents

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Route only the captured recording capability locally; remote audio/subtitles keep their factory. */
@UnstableApi
internal class RecordingDocumentDataSourceFactory(
    private val url: String,
    private val current: () -> Boolean,
    private val remote: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : DataSource {
        private val state = Any()
        private val listeners = mutableListOf<TransferListener>()
        private var generation = 0L
        private var active: Entry? = null
        override fun addTransferListener(listener: TransferListener) {
            val source = synchronized(state) { listeners += listener; active?.source }
            source?.addTransferListener(listener)
        }
        override fun open(dataSpec: DataSpec): Long {
            val opening = synchronized(state) { check(active == null); generation }
            val alive = AtomicBoolean(true)
            val source = (if (dataSpec.uri.toString() == url)
                RecordingDocumentLocalDataSourceFactory(url) { alive.get() && current() }
            else remote).createDataSource()
            val entry = Entry(source, alive)
            try {
                val attached = synchronized(state) {
                    if (generation != opening || active != null) throw IOException("Recording loader was closed")
                    active = entry
                    listeners.toList()
                }
                attached.forEach(source::addTransferListener)
                return source.open(dataSpec)
            } catch (failure: Throwable) {
                synchronized(state) { if (active === entry) active = null }
                alive.set(false)
                runCatching { source.close() }
                throw failure
            }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(synchronized(state) { active?.source }).read(buffer, offset, length)
        override fun getUri(): Uri? = synchronized(state) { active?.source }?.uri
        override fun getResponseHeaders(): Map<String, List<String>> =
            synchronized(state) { active?.source }?.responseHeaders ?: emptyMap()
        override fun close() {
            val entry = synchronized(state) { generation++; active.also { active = null } }
            entry?.alive?.set(false)
            entry?.source?.close()
        }
    }
    private class Entry(val source: DataSource, val alive: AtomicBoolean)
}
