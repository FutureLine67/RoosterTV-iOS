package com.nuvio.app.features.livetv.calendar

import kotlinx.serialization.json.*

/** Portable bell choices only. Reading/importing this payload never schedules anything. */
internal object CalendarFollows {
    private fun text(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun number(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun array(raw: String): JsonArray? = runCatching { Json.parseToJsonElement(raw.ifBlank { "[]" }) as? JsonArray }.getOrNull()

    private fun read(value: JsonElement): CalendarFollow? {
        val o = value as? JsonObject ?: return null
        val id = text(o, "id").takeIf { it.isNotBlank() } ?: return null
        val type = text(o, "type").ifBlank { "series" }
        if (type !in setOf("series", "movie", "airing")) return null
        val f = CalendarFollow(id, type, text(o, "name"), text(o, "poster").ifBlank { null }, text(o, "background").ifBlank { null },
            text(o, "imdb").ifBlank { null }, text(o, "addon").ifBlank { null }, number(o, "at"),
            text(o, "ch").ifBlank { null }, text(o, "chName").ifBlank { null }, number(o, "start"), number(o, "stop"))
        if (f.isAiring && (f.channelKey == null || f.startMs <= 0 || f.stopMs <= f.startMs || f.name.isBlank() ||
                f.id != CalendarFollow.airingId(f.channelKey, f.startMs))) return null
        return f
    }

    fun decode(raw: String): List<CalendarFollow> = array(raw)?.mapNotNull(::read).orEmpty()

    private fun write(f: CalendarFollow) = buildJsonObject {
        put("id", f.id); put("type", f.type); put("name", f.name); put("poster", f.poster.orEmpty())
        put("background", f.background.orEmpty()); put("imdb", f.imdbId.orEmpty()); put("addon", f.addonBaseUrl.orEmpty()); put("at", f.addedAt)
        if (f.isAiring) { put("ch", f.channelKey.orEmpty()); put("chName", f.channelName.orEmpty()); put("start", f.startMs); put("stop", f.stopMs) }
    }

    /** Existing object bytes/unknown members and invalid future entries survive unrelated edits. */
    fun merge(raw: String, mine: List<CalendarFollow>): String {
        val old = array(raw) ?: return raw // malformed whole payload is not safe to overwrite
        val wanted = mine.associateBy { it.id }
        val kept = old.filter { value -> read(value)?.id?.let { it in wanted } ?: true }
        val have = kept.mapNotNull { read(it)?.id }.toSet()
        return JsonArray(kept + mine.filter { it.id !in have }.map(::write)).toString()
    }

    fun toggle(raw: String, follow: CalendarFollow): String {
        if (array(raw) == null || read(write(follow)) == null) return raw
        val current = decode(raw)
        return merge(raw, if (current.any { it.id == follow.id }) current.filter { it.id != follow.id } else current + follow)
    }
}
