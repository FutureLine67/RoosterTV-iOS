package com.nuvio.app.features.livetv.record

import com.nuvio.app.features.livetv.data.LiveTvKeys
import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import com.nuvio.app.features.livetv.data.PrefValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Age cleanup is separately authorized on this device; receiving a policy is not authorization. */
internal object RecordingRetention {
    const val CONFIRMED_DAYS_KEY = "recording_retention_confirmed_days"
    const val PLAYBACK_FILE = "retention-playback.json"
    val DAYS: Set<Int> get() = LiveTvKeys.RECORDING_RETENTION_DAYS
    private const val DAY_MS = 86_400_000L

    fun normalizedDays(value: Int): Int = value.takeIf { it in DAYS } ?: 0

    fun effectiveDays(chosen: Int, confirmedHere: Int?): Int =
        normalizedDays(chosen).takeIf { it > 0 && it == confirmedHere } ?: 0

    /** Write only this local choice; the first edit must not materialize portable defaults. */
    fun configure(preferences: LiveTvPreferencesStore, days: Int) {
        val value = normalizedDays(days)
        preferences.editDevice { it[CONFIRMED_DAYS_KEY] = PrefValue.Int(value) }
        preferences.editImported { it[LiveTvKeys.recordingKeepDays] = PrefValue.Int(value) }
    }

    fun expired(recording: LiveTvRecording, days: Int, nowMs: Long): Boolean {
        if (normalizedDays(days) <= 0 || recording.isRecording || recording.keepForever) return false
        val ended = recording.endedAtMs ?: recording.startedAtMs
        return ended > 0 && nowMs > 0 && ended < nowMs - days * DAY_MS
    }

    /** Only the known current media identity may be removed or receive an explicit keep edit. */
    fun metadataMatches(text: String, expected: LiveTvRecording): Boolean = runCatching {
        if (text.length > 1_048_576) return@runCatching false
        val raw = Json.parseToJsonElement(text).jsonObject
        val kept = raw["keepForever"]
        ((kept == null && !expected.keepForever) || kept == JsonPrimitive(expected.keepForever)) &&
            raw["id"] == JsonPrimitive(expected.id) && raw["startedAtMs"] == JsonPrimitive(expected.startedAtMs) &&
            raw["status"] == JsonPrimitive(expected.status.name) && expected.status != RecordingStatus.RECORDING &&
            LiveTvRecording.fromJson(raw, expected.dir)?.let { current ->
                current.fileName == expected.fileName && current.title == expected.title
            } == true
    }.getOrDefault(false)

    /** Patch fresh metadata so TV-specific and future fields survive a phone's explicit choice. */
    fun keepInfo(text: String, expected: LiveTvRecording, keep: Boolean): String {
        check(metadataMatches(text, expected)) { RecordingRename.CHANGED }
        return JsonObject(Json.parseToJsonElement(text).jsonObject + ("keepForever" to JsonPrimitive(keep))).toString()
    }

    fun completed(positionMs: Long, durationMs: Long, ended: Boolean): Boolean = durationMs > 0 && positionMs >= 0 &&
        (ended || positionMs >= durationMs - minOf(60_000L, durationMs / 10))

    fun playback(recording: LiveTvRecording, positionMs: Long = 0, durationMs: Long = 0, ended: Boolean = false): String =
        buildJsonObject {
            put("id", recording.id); put("startedAtMs", recording.startedAtMs)
            put("positionMs", positionMs); put("durationMs", durationMs); put("ended", ended)
        }.toString()

    /** Missing means never opened here. Unknown or partly watched markers always preserve media. */
    fun protectsPlayback(recording: LiveTvRecording, text: String?): Boolean {
        if (text == null) return false
        if (text.length > 4096) return true
        return runCatching {
            val raw = Json.parseToJsonElement(text).jsonObject
            if (raw["id"] != JsonPrimitive(recording.id) || raw["startedAtMs"] != JsonPrimitive(recording.startedAtMs)) return true
            fun number(name: String): Long? = (raw[name] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val position = number("positionMs") ?: return true
            val duration = number("durationMs") ?: return true
            val ended = (raw["ended"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return true
            !completed(position, duration, ended)
        }.getOrDefault(true)
    }
}
