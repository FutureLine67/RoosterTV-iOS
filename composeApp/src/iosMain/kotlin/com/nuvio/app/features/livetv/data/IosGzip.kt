package com.nuvio.app.features.livetv.data

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.pointed
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fsync
import platform.posix.fwrite
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream

@OptIn(ExperimentalForeignApi::class)
internal class IosFileInput(path: String) {
    private val file: CPointer<FILE> = memScoped {
        fopen(path, "rb")
    } ?: error("Couldn't read stored Live TV file")

    fun read(buffer: ByteArray): Int = buffer.usePinned { pinned ->
        val count = fread(pinned.addressOf(0), 1u, buffer.size.convert(), file).toInt()
        if (count == 0 && ferror(file) != 0) error("Couldn't read stored Live TV file")
        count
    }

    fun close() {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosFileOutput(path: String) {
    private val file: CPointer<FILE> = memScoped {
        fopen(path, "wb")
    } ?: error("Couldn't write Live TV file")

    fun write(bytes: ByteArray, length: Int = bytes.size) {
        if (length == 0) return
        val written = bytes.usePinned { pinned ->
            fwrite(pinned.addressOf(0), 1u, length.convert(), file).toInt()
        }
        check(written == length) { "Couldn't write Live TV file" }
    }

    fun flush() {
        check(fflush(file) == 0) { "Couldn't finish Live TV file" }
    }

    fun sync() {
        flush()
        check(fsync(fileno(file)) == 0) { "Couldn't sync Live TV file" }
    }

    fun close() {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosGzipWriter(private val sink: (ByteArray, Int) -> Unit) {
    private val stream = nativeHeap.alloc<z_stream>()
    private var finished = false
    private var closed = false

    init {
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        stream.next_in = null
        stream.avail_in = 0u
        stream.next_out = null
        stream.avail_out = 0u
        check(deflateInit2(stream.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, 31, 8, Z_DEFAULT_STRATEGY) == Z_OK) {
            "Couldn't start Live TV compression"
        }
    }

    fun write(bytes: ByteArray) {
        check(!finished && !closed) { "Live TV compression is closed" }
        if (bytes.isEmpty()) return
        bytes.usePinned { pinned ->
            stream.next_in = pinned.addressOf(0).reinterpret()
            stream.avail_in = bytes.size.convert()
            while (stream.avail_in > 0u) pump(Z_NO_FLUSH)
        }
    }

    fun finish() {
        if (finished || closed) return
        stream.next_in = null
        stream.avail_in = 0u
        while (!finished) pump(Z_FINISH)
    }

    fun close() {
        if (closed) return
        closed = true
        deflateEnd(stream.ptr)
        nativeHeap.free(stream.ptr.rawValue)
    }

    private fun pump(flush: Int) {
        val buffer = ByteArray(IO_CHUNK)
        var code = Z_OK
        val produced = buffer.usePinned { pinned ->
            stream.next_out = pinned.addressOf(0).reinterpret()
            stream.avail_out = buffer.size.convert()
            code = deflate(stream.ptr, flush)
            buffer.size - stream.avail_out.toInt()
        }
        check(code == Z_OK || code == Z_STREAM_END) { "Live TV compression failed ($code)" }
        if (produced > 0) sink(buffer, produced)
        if (code == Z_STREAM_END) finished = true
    }
}

@OptIn(ExperimentalForeignApi::class)
internal class IosDecodedFileInput(path: String) {
    private val input = IosFileInput(path)
    private val compressed = ByteArray(IO_CHUNK)
    private val prefix = ByteArray(2)
    private var prefixCount = 0
    private var prefixOffset = 0
    private var compressedCount = 0
    private var compressedOffset = 0
    private var sourceEnded = false
    private var needsDrain = false
    private var ended = false
    private var closed = false
    private val gzip: Boolean
    private val stream: kotlinx.cinterop.CPointer<z_stream>?

    init {
        prefixCount = input.read(prefix)
        if (prefixCount < prefix.size) {
            val tail = ByteArray(prefix.size - prefixCount)
            val count = input.read(tail)
            if (count > 0) {
                tail.copyInto(prefix, prefixCount, 0, count)
                prefixCount += count
            }
        }
        gzip = prefixCount >= 2 && prefix[0] == 0x1f.toByte() && prefix[1] == 0x8b.toByte()
        if (gzip) {
            prefix.copyInto(compressed, 0, 0, prefixCount)
            compressedCount = prefixCount
            stream = nativeHeap.alloc<z_stream>().apply {
                zalloc = null
                zfree = null
                opaque = null
                next_in = null
                avail_in = 0u
                next_out = null
                avail_out = 0u
            }.ptr
            check(inflateInit2(stream, 15 + 32) == Z_OK) { "Couldn't start Live TV decompression" }
        } else {
            stream = null
        }
    }

    fun read(output: ByteArray): Int {
        if (closed) return -1
        if (!gzip) return readPlain(output)
        if (ended) return -1
        val inflater = requireNotNull(stream)
        var written = 0

        while (written < output.size && !ended) {
            val hasInput = compressedOffset < compressedCount
            if (!hasInput && !needsDrain) {
                if (sourceEnded) error("Stored Live TV guide is incomplete")
                compressedCount = input.read(compressed)
                compressedOffset = 0
                if (compressedCount <= 0) {
                    sourceEnded = true
                    error("Stored Live TV guide is incomplete")
                }
            }

            val available = (compressedCount - compressedOffset).coerceAtLeast(0)
            var code = Z_OK
            var consumed = 0
            var produced = 0
            compressed.usePinned { inPinned ->
                inflater.pointed.next_in = if (available > 0) inPinned.addressOf(compressedOffset).reinterpret() else null
                inflater.pointed.avail_in = available.convert()
                output.usePinned { outPinned ->
                    inflater.pointed.next_out = outPinned.addressOf(written).reinterpret()
                    inflater.pointed.avail_out = (output.size - written).convert()
                    code = inflate(inflater, 0)
                    consumed = available - inflater.pointed.avail_in.toInt()
                    produced = output.size - written - inflater.pointed.avail_out.toInt()
                }
            }
            compressedOffset += consumed
            written += produced
            needsDrain = produced > 0 && written == output.size

            when (code) {
                Z_STREAM_END -> ended = true
                Z_OK, Z_BUF_ERROR -> {
                    if (produced == 0 && consumed == 0) {
                        needsDrain = false
                        if (sourceEnded) error("Stored Live TV guide is incomplete")
                        if (available > 0) error("Live TV decompression stopped")
                    }
                }
                else -> error("Live TV decompression failed ($code)")
            }
        }
        return if (written > 0) written else -1
    }

    fun close() {
        if (closed) return
        closed = true
        stream?.let {
            inflateEnd(it)
            nativeHeap.free(it.rawValue)
        }
        input.close()
    }

    private fun readPlain(output: ByteArray): Int {
        var written = 0
        while (prefixOffset < prefixCount && written < output.size) {
            output[written++] = prefix[prefixOffset++]
        }
        if (written == output.size) return written
        val remainder = ByteArray(output.size - written)
        val count = input.read(remainder)
        if (count <= 0) return if (written == 0) -1 else written
        remainder.copyInto(output, written, 0, count)
        return written + count
    }
}

internal const val IO_CHUNK = 64 * 1024
