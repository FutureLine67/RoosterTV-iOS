package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.data.XtreamClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile
import platform.UIKit.UIDevice
import platform.posix.rename

private val liveTvHttp by lazy {
    HttpClient(Darwin) {
        followRedirects = true
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 90_000
            requestTimeoutMillis = 10 * 60 * 1000
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal actual object LiveTvFiles {
    private val files = NSFileManager.defaultManager
    private val atomicSmallLock = NSRecursiveLock()
    private val baseFiles = setOf("cloud_base.json", "drive_base.json")
    private val atomicSmallNames = setOf(
        "recording_schedules.json",
        "calendar_phone_plans_v1.json",
        "live_tv_preferences_v1.json",
        "live_tv_device_preferences_v1.json",
        "cloud_base.json",
        "drive_base.json",
    )
    private val maxAtomicSmallBytes = 16 * 1024 * 1024

    actual fun exists(dir: String, name: String): Boolean =
        files.fileExistsAtPath(IosLiveTvPaths.file(dir, name))

    actual fun lastModified(dir: String, name: String): Long {
        val attrs = files.attributesOfItemAtPath(IosLiveTvPaths.file(dir, name), error = null) ?: return 0L
        val date = attrs["NSFileModificationDate"] as? NSDate ?: return 0L
        return (date.timeIntervalSince1970 * 1000).toLong()
    }

    actual fun size(dir: String, name: String): Long {
        val attrs = files.attributesOfItemAtPath(IosLiveTvPaths.file(dir, name), error = null) ?: return 0L
        return (attrs["NSFileSize"] as? Number)?.toLong() ?: 0L
    }

    // Cache identity only, not a security digest. Hash decoded bytes incrementally so
    // gzip headers and download timestamps never change a guide's fingerprint.
    actual fun contentStamp(dir: String, name: String): String {
        val path = IosLiveTvPaths.file(dir, name)
        if (!files.fileExistsAtPath(path)) return "missing"
        val input = IosDecodedFileInput(path)
        try {
            val buffer = ByteArray(IO_CHUNK)
            var hash = 14695981039346656037uL
            var length = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                for (index in 0 until count) {
                    hash = (hash xor (buffer[index].toInt() and 0xff).toULong()) * 1099511628211uL
                }
                length += count
            }
            return "fnv64:${length}:${hash.toString(16).padStart(16, '0')}"
        } finally {
            input.close()
        }
    }

    actual fun delete(dir: String, name: String) {
        runCatching { files.removeItemAtPath(IosLiveTvPaths.file(dir, name), error = null) }
    }

    actual fun list(dir: String): List<String> {
        val directory = IosLiveTvPaths.directory(dir)
        return (files.contentsOfDirectoryAtPath(directory, error = null) as? List<*>)
            .orEmpty()
            .mapNotNull { it as? String }
            .filter { files.fileExistsAtPath("$directory/$it") }
    }

    actual fun replace(dir: String, from: String, to: String): Boolean {
        val source = IosLiveTvPaths.file(dir, from)
        val target = IosLiveTvPaths.file(dir, to)
        if (!files.fileExistsAtPath(source)) return false
        return rename(source, target) == 0
    }

    actual suspend fun download(
        url: String,
        dir: String,
        name: String,
        userAgent: String,
        checkPlaylist: Boolean,
        onProgress: ((bytes: Long) -> Unit)?,
    ): Boolean = withContext(Dispatchers.Default) {
        val target = IosLiveTvPaths.file(dir, name)
        val raw = "$target.download.tmp"
        val staged = "$target.tmp"
        deletePath(raw)
        deletePath(staged)
        try {
            val received = liveTvHttp.prepareGet(PlaylistSource.tidyLink(url)) {
                header(HttpHeaders.UserAgent, userAgent.ifBlank { XtreamClient.DEFAULT_UA })
                header(HttpHeaders.Accept, "*/*")
                header(HttpHeaders.AcceptEncoding, "gzip")
            }.execute { response ->
                if (checkPlaylist && (response.status.value == 403 || response.status.value == 406)) {
                    throw NotAPlaylistException("an error (${XtreamClient.httpError(response.status.value)})")
                }
                if (response.status.value !in 200..299) {
                    throw HttpStatusException(response.status.value, XtreamClient.httpError(response.status.value))
                }
                val output = IosFileOutput(raw)
                var total = 0L
                try {
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(IO_CHUNK)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = channel.readAvailable(buffer, 0, buffer.size)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, count)
                        total += count
                        onProgress?.invoke(total)
                    }
                    output.flush()
                } finally {
                    output.close()
                }
                total
            }
            if (received == 0L) error("Empty response")

            val plain = IosDecodedFileInput(raw)
            val output = IosFileOutput(staged)
            val gzip = IosGzipWriter(output::write)
            val sample = ByteArray(16 * 1024)
            var sampleSize = 0
            var plainBytes = 0L
            val buffer = ByteArray(IO_CHUNK)
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = plain.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    if (sampleSize < sample.size) {
                        val copied = minOf(count, sample.size - sampleSize)
                        buffer.copyInto(sample, sampleSize, 0, copied)
                        sampleSize += copied
                    }
                    gzip.write(buffer.copyOf(count))
                    plainBytes += count
                }
                if (plainBytes == 0L) error("Empty response")
                if (checkPlaylist) notAPlaylist(sample, sampleSize)?.let { throw NotAPlaylistException(it) }
                gzip.finish()
                output.flush()
            } finally {
                plain.close()
                gzip.close()
                output.close()
            }

            val changed = !files.fileExistsAtPath(target) || !sameDecoded(target, staged)
            publishFile(staged, target)
            touch(target)
            changed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NotAPlaylistException) {
            throw error
        } catch (error: HttpStatusException) {
            throw error
        } catch (error: Throwable) {
            throw IllegalStateException(error.message ?: "Couldn't download the Live TV file", error)
        } finally {
            deletePath(raw)
            deletePath(staged)
        }
    }

    actual fun writeText(dir: String, name: String, text: String): Boolean {
        val target = IosLiveTvPaths.file(dir, name)
        val staged = "$target.tmp"
        deletePath(staged)
        val output = IosFileOutput(staged)
        val gzip = IosGzipWriter(output::write)
        try {
            val bytes = text.encodeToByteArray()
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + IO_CHUNK, bytes.size)
                gzip.write(bytes.copyOfRange(offset, end))
                offset = end
            }
            gzip.finish()
            output.flush()
        } finally {
            gzip.close()
            output.close()
        }
        val changed = !files.fileExistsAtPath(target) || !sameDecoded(target, staged)
        publishFile(staged, target)
        touch(target)
        return changed
    }

    actual suspend fun writeTextStream(
        dir: String,
        name: String,
        publish: (() -> Unit) -> Unit,
        producer: suspend ((String) -> Unit) -> Unit,
    ): Boolean = withContext(Dispatchers.Default) {
        val target = IosLiveTvPaths.file(dir, name)
        val staged = "$target.stalker.tmp"
        deletePath(staged)
        val output = IosFileOutput(staged)
        val gzip = IosGzipWriter(output::write)
        val context = currentCoroutineContext()
        try {
            producer { chunk ->
                context.ensureActive()
                gzip.write(chunk.encodeToByteArray())
            }
            gzip.finish()
            output.flush()
            val changed = !files.fileExistsAtPath(target) || !sameDecoded(target, staged)
            publish {
                publishFile(staged, target)
                touch(target)
            }
            changed
        } finally {
            gzip.close()
            output.close()
            deletePath(staged)
        }
    }

    actual fun <T> readChunks(dir: String, name: String, block: (Sequence<String>) -> T): T? {
        val path = IosLiveTvPaths.file(dir, name)
        if (!files.fileExistsAtPath(path)) return null
        val input = IosDecodedFileInput(path)
        return try {
            block(utf8Chunks(input))
        } finally {
            input.close()
        }
    }

    actual fun readSmall(dir: String, name: String): String? {
        val path = IosLiveTvPaths.file(dir, name)
        if (!files.fileExistsAtPath(path)) return null
        return runCatching { NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) }.getOrNull()
    }

    actual fun writeSmall(dir: String, name: String, text: String) {
        if (dir == LiveTvDirs.STATE && name in baseFiles) {
            check(writeSmallAtomic(dir, name, text)) { "Couldn't save Live TV sync data" }
            return
        }
        val target = IosLiveTvPaths.file(dir, name)
        runCatching {
            val written = NSString.create(string = text).writeToFile(target, true, NSUTF8StringEncoding, null)
            check(written) { "Couldn't save Live TV file" }
            IosLiveTvPaths.protectFile(target)
        }
    }

    actual fun readSmallAtomic(dir: String, name: String, maxBytes: Int): String? = atomicSmallLock.withLock {
        if (!atomicSmallAdmitted(dir, name) || maxBytes !in 1..maxAtomicSmallBytes) return@withLock null
        val path = IosLiveTvPaths.file(dir, name)
        if (!files.fileExistsAtPath(path) || size(dir, name) > maxBytes) return@withLock null
        runCatching {
            val input = IosFileInput(path)
            val output = ByteArray(maxBytes + 1)
            var total = 0
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count == 0) break
                    if (total + count > maxBytes) return@runCatching null
                    buffer.copyInto(output, total, 0, count)
                    total += count
                }
            } finally {
                input.close()
            }
            output.decodeToString(0, total, throwOnInvalidSequence = true)
        }.getOrNull()
    }

    actual fun writeSmallAtomic(dir: String, name: String, text: String, canCommit: () -> Boolean): Boolean = atomicSmallLock.withLock {
        if (!atomicSmallAdmitted(dir, name)) return@withLock false
        val bytes = runCatching { text.encodeToByteArray() }.getOrNull()
            ?.takeIf { it.size <= maxAtomicSmallBytes } ?: return@withLock false
        val target = IosLiveTvPaths.file(dir, name)
        val staged = "$target.atomic.tmp"
        deletePath(staged)
        var output: IosFileOutput? = null
        try {
            if (!canCommit()) return@withLock false
            output = IosFileOutput(staged)
            output.write(bytes)
            output.sync()
            output.close()
            output = null
            IosLiveTvPaths.protectFile(staged)
            if (!canCommit() || rename(staged, target) != 0) return@withLock false
            size(dir, name) == bytes.size.toLong() && readSmallAtomic(dir, name, maxAtomicSmallBytes) == text
        } catch (_: Throwable) {
            false
        } finally {
            output?.let { runCatching { it.close() } }
            deletePath(staged)
        }
    }

    actual val deviceName: String
        get() = UIDevice.currentDevice.model.takeIf { it.isNotBlank() } ?: "iPhone"

    private fun sameDecoded(leftPath: String, rightPath: String): Boolean = runCatching {
        val left = IosDecodedFileInput(leftPath)
        val right = IosDecodedFileInput(rightPath)
        try {
            val a = ByteArray(IO_CHUNK)
            val b = ByteArray(IO_CHUNK)
            while (true) {
                val an = left.read(a)
                val bn = right.read(b)
                if (an != bn) return@runCatching false
                if (an < 0) return@runCatching true
                for (index in 0 until an) if (a[index] != b[index]) return@runCatching false
            }
            false
        } finally {
            left.close()
            right.close()
        }
    }.getOrDefault(false)

    private fun notAPlaylist(bytes: ByteArray, count: Int): String? {
        if (count == 0) return null
        val text = bytes.decodeToString(0, count)
        if (text.contains("#EXTM3U", ignoreCase = true) || text.contains("#EXTINF", ignoreCase = true)) return null
        val binary = (0 until minOf(count, 1024)).any {
            val value = bytes[it].toInt() and 0xff
            value == 0 || value < 0x09
        }
        if (binary) return "a video or other file"
        if (text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<")) return "a web page"
        return null
    }

    private fun utf8Chunks(input: IosDecodedFileInput): Sequence<String> = sequence {
        val readBuffer = ByteArray(256 * 1024)
        var carry = ByteArray(0)
        while (true) {
            val count = input.read(readBuffer)
            if (count < 0) break
            if (count == 0) continue
            val bytes = ByteArray(carry.size + count)
            carry.copyInto(bytes)
            readBuffer.copyInto(bytes, carry.size, 0, count)
            val complete = completeUtf8Length(bytes)
            if (complete > 0) yield(bytes.decodeToString(0, complete))
            carry = bytes.copyOfRange(complete, bytes.size)
        }
        if (carry.isNotEmpty()) yield(carry.decodeToString())
    }

    private fun completeUtf8Length(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        var lead = bytes.lastIndex
        while (lead >= 0 && (bytes[lead].toInt() and 0xc0) == 0x80) lead--
        if (lead < 0) return bytes.size
        val first = bytes[lead].toInt() and 0xff
        val expected = when {
            first < 0x80 -> 1
            first in 0xc2..0xdf -> 2
            first in 0xe0..0xef -> 3
            first in 0xf0..0xf4 -> 4
            else -> 1
        }
        return if (bytes.size - lead < expected) lead else bytes.size
    }

    private fun publishFile(staged: String, target: String) {
        val result = rename(staged, target)
        check(result == 0) { "Couldn't publish Live TV file" }
    }

    private fun touch(path: String) {
        files.setAttributes(mapOf("NSFileModificationDate" to NSDate()), ofItemAtPath = path, error = null)
    }

    private fun deletePath(path: String) {
        runCatching { files.removeItemAtPath(path, error = null) }
    }

    private fun atomicSmallAdmitted(dir: String, name: String): Boolean =
        dir == LiveTvDirs.STATE && name in atomicSmallNames
}

private inline fun <T> NSRecursiveLock.withLock(block: () -> T): T {
    lock()
    return try {
        block()
    } finally {
        unlock()
    }
}
