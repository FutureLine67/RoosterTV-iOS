package com.nuvio.app.features.livetv.stalker

import com.nuvio.stalker.StalkerError
import com.nuvio.stalker.StalkerException
import com.nuvio.stalker.StalkerGuideRow
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

internal object IosStalkerGuideReader {
    private class ProtocolError(val value: StalkerError) : Exception()

    private val authMessages = setOf(
        "authorization failed", "authentication failed", "not authorized", "unauthorized",
        "invalid token", "token expired", "access denied",
    )
    private val numberPattern = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    suspend fun read(channel: ByteReadChannel, onRow: (String?, StalkerGuideRow) -> Unit): StalkerError? =
        try {
            GuideParser(channel, onRow).read()
            null
        } catch (failure: ProtocolError) {
            failure.value
        }

    private class GuideParser(
        channel: ByteReadChannel,
        private val onRow: (String?, StalkerGuideRow) -> Unit,
    ) {
        private val input = GuideBytes(channel)

        suspend fun read() {
            var whitespace = 0
            while (input.peek() in WHITESPACE) {
                if (++whitespace > 4096) fail()
                input.take()
            }
            val first = input.peek()
            if (first < 0) fail()
            if (first != '{'.code) {
                classifyPlainResponse()
                fail()
            }

            input.take()
            var seenJs = false
            skipWhitespace()
            if (input.peek() == '}'.code) {
                input.take()
                fail()
            }
            while (true) {
                val name = readName()
                when (name) {
                    "js" -> {
                        if (seenJs) fail()
                        seenJs = true
                        readContainer(null, 0)
                    }
                    "error", "message" -> classifyError(readScalar())
                    else -> skipValue()
                }
                skipWhitespace()
                when (input.take()) {
                    ','.code -> {
                        skipWhitespace()
                        if (input.peek() == '}'.code) fail()
                    }
                    '}'.code -> break
                    else -> fail()
                }
            }
            skipWhitespace()
            if (!seenJs || input.peek() >= 0) fail()
        }

        private suspend fun readContainer(channelId: String?, depth: Int) {
            if (depth > 16) fail()
            skipWhitespace()
            when (input.peek()) {
                '['.code -> {
                    input.take()
                    skipWhitespace()
                    if (input.peek() == ']'.code) {
                        input.take()
                        return
                    }
                    while (true) {
                        onRow(channelId, readRow())
                        skipWhitespace()
                        when (input.take()) {
                            ','.code -> {
                                skipWhitespace()
                                if (input.peek() == ']'.code) fail()
                            }
                            ']'.code -> return
                            else -> fail()
                        }
                    }
                }
                '{'.code -> {
                    input.take()
                    skipWhitespace()
                    var members = 0
                    var containers = 0
                    if (input.peek() == '}'.code) {
                        input.take()
                        return
                    }
                    while (true) {
                        val name = readName()
                        members++
                        when (name) {
                            "data", "epg", "items" -> {
                                containers++
                                readContainer(channelId, depth + 1)
                            }
                            "error", "message" -> classifyError(readScalar())
                            "total_items", "max_page_items", "selected_item", "cur_page", "name", "ch_id", "channel_id" -> skipValue()
                            else -> {
                                if (channelId != null) {
                                    skipValue()
                                } else {
                                    skipWhitespace()
                                    if (input.peek() != '['.code && input.peek() != '{'.code) fail()
                                    containers++
                                    readContainer(name, depth + 1)
                                }
                            }
                        }
                        skipWhitespace()
                        when (input.take()) {
                            ','.code -> {
                                skipWhitespace()
                                if (input.peek() == '}'.code) fail()
                            }
                            '}'.code -> break
                            else -> fail()
                        }
                    }
                    if (members != 0 && containers == 0) fail()
                }
                '"'.code -> {
                    val message = readScalar()
                    if (message != null && isAuth(message)) throw ProtocolError(StalkerError.AUTHENTICATION_FAILED)
                    fail()
                }
                else -> fail()
            }
        }

        private suspend fun readRow(): StalkerGuideRow {
            skipWhitespace()
            expect('{'.code)
            skipWhitespace()
            var channel: String? = null
            var alternateChannel: String? = null
            var id: String? = null
            var alternateId: String? = null
            var name: String? = null
            var title: String? = null
            var startTimestamp: String? = null
            var stopTimestamp: String? = null
            var endTimestamp: String? = null
            var start: String? = null
            var time: String? = null
            var stop: String? = null
            var timeTo: String? = null
            var descr: String? = null
            var description: String? = null
            var plot: String? = null
            var category: String? = null
            var markArchive: Boolean? = null
            var isArchive: Boolean? = null
            var archive: Boolean? = null
            if (input.peek() != '}'.code) {
                while (true) {
                    when (readName()) {
                        "ch_id" -> channel = readText()
                        "channel_id" -> alternateChannel = readText()
                        "id" -> id = readText()
                        "program_id" -> alternateId = readText()
                        "name" -> name = readText()
                        "title" -> title = readText()
                        "start_timestamp" -> startTimestamp = readText()
                        "stop_timestamp" -> stopTimestamp = readText()
                        "end_timestamp" -> endTimestamp = readText()
                        "start" -> start = readText()
                        "time" -> time = readText()
                        "stop" -> stop = readText()
                        "time_to" -> timeTo = readText()
                        "descr" -> descr = readText()
                        "description" -> description = readText()
                        "plot" -> plot = readText()
                        "category" -> category = readText()
                        "mark_archive" -> markArchive = readFlag()
                        "is_archive" -> isArchive = readFlag()
                        "archive" -> archive = readFlag()
                        else -> skipValue()
                    }
                    skipWhitespace()
                    when (input.take()) {
                        ','.code -> {
                            skipWhitespace()
                            if (input.peek() == '}'.code) fail()
                        }
                        '}'.code -> break
                        else -> fail()
                    }
                }
            } else {
                input.take()
            }
            return StalkerGuideRow(
                channelId = channel ?: alternateChannel,
                id = id ?: alternateId,
                title = name ?: title,
                startTimestamp = startTimestamp,
                stopTimestamp = stopTimestamp ?: endTimestamp,
                start = start ?: time,
                stop = stop ?: timeTo,
                description = descr ?: description ?: plot,
                category = category,
                archive = markArchive ?: isArchive ?: archive,
            )
        }

        private suspend fun readText(): String? = readScalar()?.takeIf(String::isNotBlank)

        private suspend fun readFlag(): Boolean? = when (readScalar()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }

        private suspend fun readScalar(): String? {
            skipWhitespace()
            val value = when (input.peek()) {
                '"'.code -> readString()
                'n'.code -> { readLiteral("null"); null }
                't'.code -> { readLiteral("true"); "true" }
                'f'.code -> { readLiteral("false"); "false" }
                '-'.code, in '0'.code..'9'.code -> readNumber()
                else -> {
                    skipValue()
                    null
                }
            }
            if (value != null && value.length > MAX_SCALAR_CHARS) throw ProtocolError(StalkerError.TOO_LARGE)
            return value
        }

        private suspend fun skipValue(depth: Int = 0) {
            if (depth > 64) fail()
            skipWhitespace()
            when (input.peek()) {
                '"'.code -> skipString()
                '{'.code -> {
                    input.take()
                    skipWhitespace()
                    if (input.peek() == '}'.code) {
                        input.take()
                        return
                    }
                    while (true) {
                        skipWhitespace()
                        skipString()
                        skipWhitespace()
                        expect(':'.code)
                        skipValue(depth + 1)
                        skipWhitespace()
                        when (input.take()) {
                            ','.code -> {
                                skipWhitespace()
                                if (input.peek() == '}'.code) fail()
                            }
                            '}'.code -> return
                            else -> fail()
                        }
                    }
                }
                '['.code -> {
                    input.take()
                    skipWhitespace()
                    if (input.peek() == ']'.code) {
                        input.take()
                        return
                    }
                    while (true) {
                        skipValue(depth + 1)
                        skipWhitespace()
                        when (input.take()) {
                            ','.code -> {
                                skipWhitespace()
                                if (input.peek() == ']'.code) fail()
                            }
                            ']'.code -> return
                            else -> fail()
                        }
                    }
                }
                'n'.code -> readLiteral("null")
                't'.code -> readLiteral("true")
                'f'.code -> readLiteral("false")
                '-'.code, in '0'.code..'9'.code -> readNumber()
                else -> fail()
            }
        }

        private suspend fun readName(): String {
            skipWhitespace()
            val name = readString() ?: fail()
            skipWhitespace()
            expect(':'.code)
            return name
        }

        private suspend fun readString(): String? {
            val raw = ByteAccumulator(MAX_STRING_BYTES)
            readJsonString(raw)
            return try {
                Json.decodeFromString<String>(raw.toByteArray().decodeToString())
            } catch (_: Exception) {
                fail()
            }
        }

        private suspend fun skipString() = readJsonString(null)

        private suspend fun readJsonString(raw: ByteAccumulator?) {
            expect('"'.code)
            raw?.append('"'.code)
            var escaped = false
            var unicodeDigits = 0
            while (true) {
                val next = input.take()
                if (next < 0 || next < 0x20) fail()
                raw?.append(next)
                when {
                    unicodeDigits > 0 -> {
                        if (next.toChar() !in HEX_DIGITS) fail()
                        unicodeDigits--
                    }
                    escaped -> {
                        when (next.toChar()) {
                            'u' -> unicodeDigits = 4
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                            else -> fail()
                        }
                        escaped = false
                    }
                    next == '\\'.code -> escaped = true
                    next == '"'.code -> return
                }
            }
        }

        private suspend fun readNumber(): String {
            val raw = ByteAccumulator(MAX_STRING_BYTES)
            while (true) {
                val next = input.peek()
                if (next < 0 || next.toChar() in NUMBER_END) break
                raw.append(input.take())
            }
            val value = raw.toByteArray().decodeToString()
            if (!numberPattern.matches(value)) fail()
            return value
        }

        private suspend fun readLiteral(value: String) {
            value.forEach { expected -> expect(expected.code) }
        }

        private suspend fun classifyPlainResponse() {
            val bytes = ByteAccumulator(129)
            while (bytes.size < 129) {
                val next = input.take()
                if (next < 0) {
                    val text = bytes.toByteArray().decodeToString()
                    if (isAuth(text)) throw ProtocolError(StalkerError.AUTHENTICATION_FAILED)
                    fail()
                }
                bytes.append(next)
            }
            fail()
        }

        private suspend fun classifyError(value: String?) {
            if (value.isNullOrBlank() || value == "0") return
            when (value.trim().trimEnd('.').lowercase()) {
                in authMessages -> throw ProtocolError(StalkerError.AUTHENTICATION_FAILED)
                "unknown action", "unsupported action", "not implemented" -> throw ProtocolError(StalkerError.UNSUPPORTED)
                else -> fail()
            }
        }

        private suspend fun skipWhitespace() {
            while (input.peek() in WHITESPACE) input.take()
        }

        private suspend fun expect(expected: Int) {
            if (input.take() != expected) fail()
        }

        private fun isAuth(value: String): Boolean = value.trim().trimEnd('.').lowercase() in authMessages

        private fun fail(): Nothing = throw ProtocolError(StalkerError.INVALID_RESPONSE)
    }

    private class GuideBytes(private val channel: ByteReadChannel) {
        private val buffer = ByteArray(16 * 1024)
        private var offset = 0
        private var limit = 0
        private var lookahead = NO_BYTE

        suspend fun peek(): Int {
            if (lookahead == NO_BYTE) lookahead = readRaw()
            return lookahead
        }

        suspend fun take(): Int {
            val next = peek()
            lookahead = NO_BYTE
            return next
        }

        private suspend fun readRaw(): Int {
            while (offset == limit) {
                val count = channel.readAvailable(buffer, 0, buffer.size)
                if (count < 0) return -1
                if (count == 0) continue
                offset = 0
                limit = count
            }
            return buffer[offset++].toInt() and 0xff
        }
    }

    private class ByteAccumulator(private val limit: Int) {
        private var bytes = ByteArray(minOf(128, limit))
        var size: Int = 0
            private set

        fun append(value: Int) {
            if (size >= limit) throw ProtocolError(StalkerError.TOO_LARGE)
            if (size == bytes.size) bytes = bytes.copyOf(minOf(limit, maxOf(1, bytes.size * 2)))
            bytes[size++] = value.toByte()
        }

        fun toByteArray(): ByteArray = bytes.copyOf(size)
    }

    private fun isAuth(value: String): Boolean = value.trim().trimEnd('.').lowercase() in authMessages

    private const val NO_BYTE = -2
    private const val MAX_STRING_BYTES = 6 * 1024 * 1024
    private const val MAX_SCALAR_CHARS = 1024 * 1024
    private val WHITESPACE = setOf(' '.code, '\t'.code, '\r'.code, '\n'.code)
    private val NUMBER_END = setOf(',', '}', ']', ' ', '\t', '\r', '\n')
    private val HEX_DIGITS = "0123456789abcdefABCDEF"
}
