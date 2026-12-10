package com.nuvio.app.features.livetv.record.documents

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private local state, never portable preferences or a cloud/manual backup payload. */
internal object RecordingDocumentStateCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    fun decode(text: String): RecordingDocumentState? = runCatching {
        if (text.length > MAX_BYTES || text.encodeToByteArray().size > MAX_BYTES) return@runCatching null
        json.decodeFromString<RecordingDocumentState>(text).takeIf { it.valid() }
    }.getOrNull()
    fun encode(state: RecordingDocumentState): String {
        require(state.valid())
        return json.encodeToString(state).also { require(it.length <= MAX_BYTES && it.encodeToByteArray().size <= MAX_BYTES) }
    }
}
