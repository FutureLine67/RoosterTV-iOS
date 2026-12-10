package com.nuvio.app.features.livetv.record

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Imported pending flags describe metadata; they never authorize a detector job on this phone. */
internal data class RecordingCommercialInfo(val scanPending: Boolean = false, val detectedEdl: String? = null,
    val breakCount: Int = -1, val scanFailed: Boolean = false)

/** Bounded readers only. Native/local/network IO and writes are deliberately outside C1. */
internal object RecordingCommercialMetadata {
    const val MAX_INFO_BYTES = 1024 * 1024
    private val mediaName = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*\\.(?:ts|mp4)", RegexOption.IGNORE_CASE)

    /** Mobile keeps one flat media file. A neighbouring EDL uses that same recording-relative clock. */
    fun sidecarName(media: String): String? = media.takeIf { mediaName.matches(it) && !it.contains("..") }
        ?.let { it.substringBeforeLast('.') + ".edl" }

    /** IO callers must cap the read itself and reject a body that grows beyond the advertised size. */
    fun sidecar(bytes: ByteArray, durationMs: Long): List<CommercialBreak>? {
        if (bytes.isEmpty() || bytes.size > RecordingCommercials.MAX_EDL_BYTES) return null
        val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull() ?: return null
        return RecordingCommercials.edl(text, durationMs).takeIf {
            it.isNotEmpty() && !RecordingCommercials.exceedsSkipLimit(it, durationMs)
        }
    }

    fun parseInfo(text: String): RecordingCommercialInfo? = objectFrom(text)?.let(::fromObject)

    fun fromObject(raw: JsonObject): RecordingCommercialInfo {
        fun boolean(name: String) = (raw[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
        val edl = (raw["detectedCommercials"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotEmpty() && commercialTextWithin(it, RecordingCommercials.MAX_EDL_BYTES) }
        val count = (raw["commercialBreakCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?.takeIf { it in 0..RecordingCommercials.MAX_BREAKS } ?: -1
        return RecordingCommercialInfo(boolean("commercialScanPending"), edl, count, boolean("commercialScanFailed"))
    }

    /** Reject another media identity, active capture, malformed duration and arbitrary media paths. */
    fun forRecording(expected: LiveTvRecording, infoText: String, externalEdl: String? = null,
        providerBreaks: List<CommercialBreak> = emptyList(), providerTimingVerified: Boolean = false): List<CommercialBreak> {
        if (expected.status != RecordingStatus.DONE || sidecarName(expected.fileName) == null) return emptyList()
        val raw = objectFrom(infoText) ?: return emptyList()
        fun number(name: String) = (raw[name] as? JsonPrimitive)?.takeUnless { it.isString }
        val file = raw["fileName"] ?: JsonPrimitive("recording.ts")
        if (raw["id"] != JsonPrimitive(expected.id) || number("startedAtMs")?.longOrNull != expected.startedAtMs ||
            raw["status"] != JsonPrimitive(RecordingStatus.DONE.name) || file != JsonPrimitive(expected.fileName)) return emptyList()
        val seconds = number("durationSec")?.doubleOrNull ?: return emptyList()
        if (!seconds.isFinite() || seconds <= 0 || seconds != expected.durationSec || seconds >= Long.MAX_VALUE / 1000.0) return emptyList()
        val duration = (seconds * 1000).toLong()
        return RecordingCommercials.playbackBreaks(if (providerTimingVerified) providerBreaks else emptyList(),
            fromObject(raw).detectedEdl, duration, externalEdl)
    }

    private fun objectFrom(text: String): JsonObject? = if (!commercialTextWithin(text, MAX_INFO_BYTES)) null else
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
}
