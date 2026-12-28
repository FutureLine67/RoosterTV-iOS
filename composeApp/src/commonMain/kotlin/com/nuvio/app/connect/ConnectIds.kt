package com.nuvio.app.connect

/**
 * Deterministic mappings for values the Connect v1 service validates strictly.
 *
 * Wire ids must match `^[A-Za-z0-9][A-Za-z0-9._:-]{0,95}$`, but app ids such as live channel keys
 * (`playlistId|tvgId|name`) contain separators, spaces and non-ASCII text. [ConnectIds.safe] is
 * pure and deterministic so the TV can compute the same value from its own channel key and match a
 * "Play using TV" request. Language tags use `^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,2}$` and
 * profile names are capped at 48 characters.
 */
internal object ConnectIds {
    private const val MAX_ID_LENGTH = 96
    private const val MAX_PROFILE_NAME = 48

    /** Maps any raw id to the wire id pattern, or null when nothing usable is left. */
    fun safe(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val mapped = buildString {
            var previousReplaced = false
            for (char in value) {
                if (isIdChar(char)) {
                    append(char)
                    previousReplaced = false
                } else if (!previousReplaced) {
                    append('_')
                    previousReplaced = true
                }
            }
        }.trimStart('_').take(MAX_ID_LENGTH)
        if (mapped.isEmpty()) return null
        val prefixed = if (isIdStart(mapped.first())) mapped else "x$mapped"
        return prefixed.take(MAX_ID_LENGTH)
    }

    /** Clean single-line display text capped to [max] characters, or null when empty. */
    fun text(raw: String?, max: Int = MAX_PROFILE_NAME): String? {
        val cleaned = buildString {
            for (char in raw.orEmpty()) {
                if (char.code >= 0x20 && char.code != 0x7F) append(char)
            }
        }.trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.length <= max) return cleaned
        var end = max
        if (end > 0 && cleaned[end - 1].isHighSurrogate()) end -= 1
        return cleaned.substring(0, end).trim().ifEmpty { null }
    }

    /** Only public HTTPS artwork without URL credentials or token-bearing query data is shared. */
    fun artworkUrl(raw: String?): String? {
        val value = raw?.trim() ?: return null
        if (value.length > 2048 || !value.startsWith("https://")) return null
        if (value.any { it.code < 0x20 || it.code == 0x7f } || value.any { it == '@' || it == '?' || it == '#' }) return null
        val host = value.substringAfter("https://").substringBefore('/').substringBefore(':')
        if (host.isBlank() || host.equals("localhost", ignoreCase = true) || host.endsWith(".local", ignoreCase = true)) return null
        if (host.startsWith('[') || host.all { it.isDigit() || it == '.' }) return null
        return value
    }

    /** Maps a track language to the BCP-47 shape the service accepts, or null when unusable. */
    fun language(raw: String?): String? {
        val value = raw?.trim()?.lowercase()?.replace('_', '-').orEmpty()
        if (value.isEmpty()) return null
        val parts = value.split('-').filter { it.isNotEmpty() }
        val head = parts.firstOrNull() ?: return null
        val primary = LANGUAGE_NAMES[head]
            ?: head.takeIf { it.length in 2..3 && it.all { char -> char in 'a'..'z' } }
            ?: return null
        val out = StringBuilder(primary)
        var appended = 0
        for (part in parts.drop(1)) {
            if (appended >= 2) break
            val clean = part.take(8)
            if (clean.length in 2..8 && clean.all { char -> char in 'a'..'z' || char in '0'..'9' }) {
                out.append('-').append(clean)
                appended += 1
            }
        }
        return out.toString()
    }

    private fun isIdChar(char: Char): Boolean =
        char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
            char == '.' || char == '_' || char == ':' || char == '-'

    private fun isIdStart(char: Char): Boolean =
        char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9'

    private val LANGUAGE_NAMES = mapOf(
        "english" to "en", "spanish" to "es", "french" to "fr", "german" to "de",
        "italian" to "it", "portuguese" to "pt", "russian" to "ru", "arabic" to "ar",
        "hindi" to "hi", "turkish" to "tr", "polish" to "pl", "dutch" to "nl",
        "japanese" to "ja", "korean" to "ko", "chinese" to "zh", "swedish" to "sv",
        "norwegian" to "no", "danish" to "da", "finnish" to "fi", "greek" to "el",
        "hebrew" to "he", "czech" to "cs", "romanian" to "ro", "ukrainian" to "uk",
    )
}

/** Copy with every wire id mapped to the safe pattern. Ids that are already valid stay unchanged. */
internal fun ConnectContent.sanitized(): ConnectContent = copy(
    catalogId = ConnectIds.safe(catalogId),
    videoId = ConnectIds.safe(videoId),
    stationId = ConnectIds.safe(stationId),
    region = ConnectIds.safe(region),
    feed = ConnectIds.safe(feed),
    programRef = ConnectIds.safe(programRef),
)
