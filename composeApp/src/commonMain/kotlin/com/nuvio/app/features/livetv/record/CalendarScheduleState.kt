package com.nuvio.app.features.livetv.record

import kotlinx.serialization.json.*

/** Ordinary legacy loading is tolerant. New acknowledged writes must not erase unreadable state. */
internal object CalendarScheduleState {
    private fun preserves(raw: JsonElement, encoded: JsonElement?): Boolean = when (raw) {
        is JsonObject -> encoded is JsonObject && raw.all { (key, value) -> preserves(value, encoded[key]) }
        is JsonArray -> encoded is JsonArray && raw.size == encoded.size && raw.indices.all { preserves(raw[it], encoded[it]) }
        else -> raw == encoded
    }

    fun readable(state: JsonObject): Boolean {
        if (state.keys.any { it !in setOf("schedules", "series", "repeats", "phoneCalendarReceipts") }) return false
        fun entries(key: String, decode: (JsonObject) -> JsonObject): Boolean {
            val raw = state[key] ?: return true
            val array = raw as? JsonArray ?: return false
            if (array.size > 4096) return false
            return array.all { value -> value is JsonObject && runCatching { preserves(value, decode(value)) }.getOrDefault(false) }
        }
        if (!entries("schedules") { raw -> RecordingSchedule.fromJson(raw).also {
                require(it.id.isNotBlank() && it.channel.key.isNotBlank() && it.startMs > 0 && it.stopMs > it.startMs)
            }.toJson() }) return false
        if (!entries("series") { raw -> SeriesRule.fromJson(raw).also {
                require(it.id.isNotBlank() && it.channel.key.isNotBlank() && it.title.isNotBlank())
            }.toJson() }) return false
        if (!entries("repeats") { raw -> RepeatRule.fromJson(raw).also {
                require(it.id.isNotBlank() && it.channel.key.isNotBlank() && it.minuteOfDay in 0..1439 && it.days.isNotEmpty())
            }.toJson() }) return false
        val receipts = state["phoneCalendarReceipts"] ?: return true
        val array = receipts as? JsonArray ?: return false
        if (array.size > 100) return false
        return array.all { value ->
            val o = value as? JsonObject ?: return@all false
            o.keys == setOf("tag", "id") && listOf("tag" to 512, "id" to 160).all { (key, limit) ->
                (o[key] as? JsonPrimitive)?.let { it.isString && it.content.length in 1..limit } == true
            }
        }
    }
}
