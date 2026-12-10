package com.nuvio.app.features.livetv.record.documents

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Only a core-owned recording capability may bypass the ordinary remote/VPN HTTP factory.
 * This is never a general localhost exemption or an Internet-capable proxy. */
@UnstableApi
internal class RecordingDocumentLocalDataSourceFactory(
    private val url: String,
    private val current: () -> Boolean,
) : DataSource.Factory {
    private val calls = ActiveCalls(current)

    init {
        val parsed = requireNotNull(url.toHttpUrlOrNull()) { "Invalid local recording capability" }
        require(Regex("http://127\\.0\\.0\\.1:[0-9]{1,5}/[a-f0-9]{64}").matches(url) &&
            parsed.scheme == "http" && parsed.host == "127.0.0.1" && parsed.port in 1..65535 &&
            parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null && parsed.fragment == null &&
            Regex("/[a-f0-9]{64}").matches(parsed.encodedPath)) { "Invalid local recording capability" }
    }

    override fun createDataSource(): DataSource = LocalSource()

    private fun admitted() = runCatching(current).getOrDefault(false)

    // Logical local storage must not inflate the Internet bandwidth estimator.
    private inner class LocalSource : BaseDataSource(false) {
        private val state = Any()
        @Volatile private var owner: OwnedCall? = null
        @Volatile private var stream: InputStream? = null
        @Volatile private var uri: Uri? = null
        @Volatile private var headers: Map<String, List<String>> = emptyMap()
        private var remaining = 0L
        private var started = false
        private var generation = 0L

        override fun open(dataSpec: DataSpec): Long {
            val opening = synchronized(state) {
                check(owner == null) { "Close the local recording source before reopening it" }
                generation
            }
            if (dataSpec.uri.toString() != url || !admitted()) throw IOException("Local recording capability expired")
            if (dataSpec.httpMethod !in setOf(DataSpec.HTTP_METHOD_GET, DataSpec.HTTP_METHOD_HEAD) ||
                dataSpec.httpBody?.isNotEmpty() == true) throw IOException("Unsupported local recording request")
            if (dataSpec.position < 0 || (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length <= 0))
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            transferInitializing(dataSpec)
            val range = dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else {
                if (dataSpec.position > Long.MAX_VALUE - (dataSpec.length - 1))
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                (dataSpec.position + dataSpec.length - 1).toString()
            }
            // No inherited Authorization/Cookie/Proxy/User-Agent or caller Range header.
            val request = Request.Builder().url(url)
                .method(if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD) "HEAD" else "GET", null)
                .header("Accept-Encoding", "identity")
                .apply { if (range) header("Range", "bytes=${dataSpec.position}-$end") }.build()
            val owned = OwnedCall(client.newCall(request))
            try {
                synchronized(state) {
                    if (generation != opening || owner != null || !admitted()) throw IOException("Local recording loader was closed")
                    owner = owned
                    // Registration cannot arrive after a close already removed this call.
                    calls.add(owned)
                }
                ensureCurrent(owned)
                val response = owned.call.execute()
                owned.attach(response)
                ensureCurrent(owned)
                val bytes = if (response.code == 416) {
                    val total = Regex("bytes \\*/([0-9]{1,19})").matchEntire(response.header("Content-Range").orEmpty())
                        ?.groupValues?.get(1)?.toLongOrNull()
                    if (total == null || dataSpec.position != total)
                        throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                    0L // A legal open exactly at EOF must succeed, then read END_OF_INPUT.
                } else {
                    if (response.code !in setOf(200, 206)) throw IOException("Local recording request was refused")
                    val declared = response.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
                        ?: throw IOException("Local recording length could not be verified")
                    if (response.code == 206) {
                        val parsed = Regex("bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19})")
                            .matchEntire(response.header("Content-Range").orEmpty())
                            ?: throw IOException("Local recording range could not be verified")
                        val first = parsed.groupValues[1].toLongOrNull()
                        val last = parsed.groupValues[2].toLongOrNull()
                        val total = parsed.groupValues[3].toLongOrNull()
                        if (!range || first != dataSpec.position || last == null || total == null ||
                            last < dataSpec.position || last >= total || declared != last - dataSpec.position + 1)
                            throw IOException("Local recording range changed")
                        val expected = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total - dataSpec.position
                            else minOf(dataSpec.length, total - dataSpec.position)
                        if (declared != expected) throw IOException("Local recording range changed")
                    } else if (range) throw IOException("Local recording range was ignored")
                    if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD) 0L else declared
                }
                ensureCurrent(owned)
                synchronized(state) {
                    ensureCurrent(owned)
                    stream = response.body?.byteStream()
                    if (bytes > 0 && stream == null) throw IOException("Local recording returned no body")
                    remaining = bytes
                    headers = response.headers.toMultimap()
                    uri = dataSpec.uri
                    started = true
                    transferStarted(dataSpec)
                }
                return bytes
            } catch (failure: Exception) { retire(owned); throw failure }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val owned = owner ?: throw IOException("Local recording source is closed")
            try {
                val reading = synchronized(state) {
                    ensureCurrent(owned)
                    if (remaining == 0L) return C.RESULT_END_OF_INPUT
                    val count = minOf(length.toLong(), remaining).toInt()
                    (stream ?: throw IOException("Local recording returned no body")) to count
                }
                val (input, count) = reading
                val read = input.read(buffer, offset, count)
                if (read <= 0) throw EOFException("Local recording ended before its declared range")
                synchronized(state) {
                    ensureCurrent(owned)
                    remaining -= read
                    bytesTransferred(read)
                }
                return read
            } catch (failure: Exception) { retire(owned); throw failure }
        }

        private fun ensureCurrent(call: OwnedCall) {
            if (owner !== call || call.cancelled.get() || !admitted()) {
                call.cancel()
                throw IOException("Local recording capability expired")
            }
        }
        override fun getUri(): Uri? = uri
        override fun getResponseHeaders(): Map<String, List<String>> = headers
        private fun clearLocked(): Pair<OwnedCall?, Boolean> {
            val previous = owner to started
            owner = null; stream = null; uri = null; headers = emptyMap(); remaining = 0
            started = false
            return previous
        }
        private fun retire(owned: OwnedCall) {
            val end = synchronized(state) {
                if (owner === owned) { generation++; clearLocked().second } else false
            }
            owned.cancel(); calls.remove(owned)
            if (end) transferEnded()
        }
        override fun close() {
            val retired = synchronized(state) { generation++; clearLocked() }
            retired.first?.let { it.cancel(); calls.remove(it) }
            if (retired.second) transferEnded()
        }
    }

    private class OwnedCall(val call: Call) {
        val cancelled = AtomicBoolean()
        private val response = AtomicReference<Response?>(null)
        fun attach(value: Response) {
            response.set(value)
            if (cancelled.get()) { response.getAndSet(null)?.close(); throw IOException("Local recording capability expired") }
        }
        fun cancel() {
            cancelled.set(true)
            call.cancel()
            runCatching { response.getAndSet(null)?.close() }
        }
    }

    /** One watcher only while this exact factory owns calls; never an idle/background sweep. */
    private class ActiveCalls(private val current: () -> Boolean) {
        private val lock = Any()
        private val active = mutableSetOf<OwnedCall>()
        private var watcher: Thread? = null
        fun add(call: OwnedCall) = synchronized(lock) {
            active += call
            if (watcher == null) {
                watcher = Thread({ watch() }, "recording-local-http-owner").apply { isDaemon = true; start() }
            }
        }
        fun remove(call: OwnedCall) { synchronized(lock) { active -= call } }
        private fun watch() {
            while (true) {
                val snapshot = synchronized(lock) {
                    if (active.isEmpty()) { watcher = null; return }
                    active.toList()
                }
                if (!runCatching(current).getOrDefault(false)) {
                    snapshot.forEach { it.cancel() }
                    synchronized(lock) { active.removeAll(snapshot.toSet()) }
                }
                try { Thread.sleep(100) } catch (_: InterruptedException) { }
            }
        }
    }

    companion object {
        private val client by lazy {
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY).proxyAuthenticator(Authenticator.NONE).authenticator(Authenticator.NONE)
                .cookieJar(CookieJar.NO_COOKIES).cache(null).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).protocols(listOf(Protocol.HTTP_1_1))
                .connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).writeTimeout(3, TimeUnit.SECONDS)
                .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (hostname != "127.0.0.1") throw UnknownHostException("Local recording host required")
                        return listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    }
                }).build()
        }
    }
}
