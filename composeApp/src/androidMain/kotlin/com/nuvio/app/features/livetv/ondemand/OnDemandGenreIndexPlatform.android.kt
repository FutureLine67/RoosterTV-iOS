package com.nuvio.app.features.livetv.ondemand

import android.content.Context
import android.util.AtomicFile
import android.os.Build
import android.database.sqlite.SQLiteDatabase
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.livetv.model.LiveTvClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.GZIPInputStream
import okhttp3.Call

internal actual object OnDemandGenreIndexPlatform {
    private var worker: OnDemandGenreIndexAndroid? = null
    fun initialize(context: Context) { if (worker == null) worker = OnDemandGenreIndexAndroid(context.applicationContext) }
    actual val available: Boolean get() = worker != null
    actual suspend fun ensure(scope: OnDemandTidyScope, current: () -> Boolean): Boolean = worker?.ensure(scope, current) ?: false
}

internal class OnDemandGenreIndexAndroid(
    private val context: Context,
    private val database: () -> SQLiteDatabase = OnDemandStore::genreIndexDb,
    private val calls: () -> Call.Factory = AddonHttpClientProvider::get,
    private val clock: () -> Long = LiveTvClock::nowMs,
) {
    private val mutex = Mutex()
    private var attemptedAt = 0L
    suspend fun ensure(scope: OnDemandTidyScope, current: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        withTimeoutOrNull(180_000) { mutex.withLock { update(scope, current) } } ?: false
    }

    private data class Saved(val made: Long, val checked: Long, val bytes: Long)
    private suspend fun update(scope: OnDemandTidyScope, allowed: () -> Boolean): Boolean {
        val job = currentCoroutineContext()[Job]
        val previousAttempt = attemptedAt
        fun current() = job?.isActive != false && allowed()
        if (!current()) return false
        val app = context
        val directory = File(app.filesDir, "livetv/genre-index").apply { mkdirs() }
        check(directory.isDirectory && directory.canonicalPath.startsWith(app.filesDir.canonicalPath + File.separator))
        val cache = File(directory, "tmdb-v1.tsv.gz")
        val metadata = AtomicFile(File(directory, "index-v1.json"))
        val now = clock()
        var saved = runCatching {
            val text = metadata.openRead().use { input ->
                val bytes = ByteArray(4097)
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                check(count <= 4096); bytes.copyOf(count).decodeToString(throwOnInvalidSequence = true)
            }
            val o = Json.parseToJsonElement(text).jsonObject
            Saved(o.getValue("made").jsonPrimitive.long, o.getValue("checked").jsonPrimitive.long,
                o.getValue("bytes").jsonPrimitive.long).takeIf {
                it.made > 0 && it.checked > 0 && it.checked <= now + 300_000 &&
                    it.bytes in 1..OnDemandGenreFeed.MAX_COMPRESSED && cache.isFile && cache.length() == it.bytes
            }
        }.getOrNull()
        val token = UUID.randomUUID().toString()
        val indexTemp = File(directory, "$token.index.tmp")
        val bodyTemp = File(directory, "$token.body.tmp")
        var freshBody = false
        try {
            val fetch = OnDemandGenreDownload(calls())
            val due = saved == null || now - saved.checked !in 0 until OnDemandGenreFeed.CHECK_MS
            if (due && (attemptedAt == 0L || now - attemptedAt !in 0 until OnDemandGenreFeed.RETRY_MS)) {
                attemptedAt = now
                try {
                    fetch.get(OnDemandGenreFeed.BASE + "index.json", indexTemp, 32 * 1024, 8_000, ::current)
                    val made = OnDemandGenreFeed.made(indexTemp.readText()) ?: error("Invalid genre index")
                    if (saved?.made != made || !cache.isFile) {
                        fetch.get(OnDemandGenreFeed.BASE + "tmdb.tsv.gz", bodyTemp, OnDemandGenreFeed.MAX_COMPRESSED, 120_000, ::current)
                        freshBody = true
                    }
                    saved = Saved(made, now, if (freshBody) bodyTemp.length() else cache.length())
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep the last verified file and provider genres offline. */ }
            }
            val chosen = if (freshBody) bodyTemp else cache
            val info = saved ?: return false
            if (!chosen.isFile || chosen.length() !in 1..OnDemandGenreFeed.MAX_COMPRESSED || !current()) return false
            val db = OnDemandGenreSql(database())
            val changed = if (!freshBody && db.applied(scope, info.made)) false else {
                try { OnDemandGenreReader.rows(chosen, ::current) { rows -> db.replace(scope, info.made, rows, ::current) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (invalid: IOException) { if (!freshBody) metadata.delete(); throw invalid }
                catch (invalid: IllegalArgumentException) { if (!freshBody) metadata.delete(); throw invalid }
                true
            }
            if (!current()) return false
            if (freshBody) {
                if (Build.VERSION.SDK_INT < 26 || System.getProperty("java.vm.name").orEmpty().equals("Dalvik",true))
                    android.system.Os.rename(bodyTemp.absolutePath,cache.absolutePath)
                else OnDemandGenreCacheNio.replace(bodyTemp,cache)
            }
            // Only a fully decoded/committed body (or an unchanged previously verified one)
            // gets a durable freshness timestamp. Failed metadata writes leave good genres usable.
            runCatching {
                var output: java.io.FileOutputStream? = null
                try {
                    if (!current()) return@runCatching
                    output = metadata.startWrite()
                    output.write(buildJsonObject { put("made", info.made); put("checked", info.checked); put("bytes", cache.length()) }.toString().encodeToByteArray())
                    output.fd.sync()
                    if (!current()) return@runCatching
                    metadata.finishWrite(output); output = null
                } finally { output?.let(metadata::failWrite) }
            }
            return changed
        } finally {
            // Leaving while a good transfer/parse is in progress is not a failed source.
            if (job?.isActive == false) attemptedAt = previousAttempt
            indexTemp.delete(); bodyTemp.delete()
        }
    }
}

@androidx.annotation.RequiresApi(26)
private object OnDemandGenreCacheNio {
    fun replace(from:File,to:File) {
        java.nio.file.Files.move(from.toPath(),to.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Byte, line and row limits apply while decoding; no readLine or whole-body allocation. */
internal object OnDemandGenreReader {
    fun <T> rows(file: File, current: () -> Boolean,
        maxDecoded: Long = OnDemandGenreFeed.MAX_DECODED, maxLines: Int = OnDemandGenreFeed.MAX_ROWS,
        read: (Sequence<OnDemandGenreRow>) -> T): T {
        require(maxDecoded in 1..OnDemandGenreFeed.MAX_DECODED && maxLines in 1..OnDemandGenreFeed.MAX_ROWS)
        return GZIPInputStream(file.inputStream().buffered(64 * 1024), 64 * 1024).use { gzip ->
            val bounded = object : FilterInputStream(gzip) {
                var total = 0L
                override fun read(): Int = super.read().also { if (it >= 0) admit(1) }
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                    `in`.read(bytes, offset, length).also { if (it > 0) admit(it) }
                fun admit(count: Int) { total += count; if (total > maxDecoded) throw IOException("Genre decode limit exceeded") }
            }
            val decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            InputStreamReader(bounded, decoder).use { reader ->
                val rows = sequence {
                    val buffer = CharArray(8192)
                    val line = StringBuilder()
                    var lines = 0
                    while (true) {
                        if (!current()) throw CancellationException("Genre owner retired")
                        val count = reader.read(buffer)
                        if (count < 0) break
                        for (i in 0 until count) {
                            val char = buffer[i]
                            if (char == '\n') {
                                require(++lines <= maxLines) { "Genre line limit exceeded" }
                                OnDemandGenreFeed.parse(line.toString())?.let { yield(it) }; line.setLength(0)
                            } else if (char != '\r') {
                                require(line.length < OnDemandGenreFeed.MAX_LINE) { "Genre line limit exceeded" }; line.append(char)
                            }
                        }
                    }
                    if (line.isNotEmpty()) {
                        require(++lines <= maxLines)
                        OnDemandGenreFeed.parse(line.toString())?.let { yield(it) }
                    }
                }
                read(rows)
            }
        }
    }
}
