package com.nuvio.app.connect

/**
 * A resolved phone stream that can be registered as a scoped handoff reference.
 * It stays in memory only. [toString] never shows the URL or provider headers.
 */
data class ConnectMediaSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val kind: String? = null,
) {
    override fun toString(): String = "ConnectMediaSource(kind=${kind ?: "auto"}, headers=${headers.size})"
}

data class ConnectMediaReference(
    val mediaRef: String,
    val expiresAtMs: Long? = null,
) {
    override fun toString(): String = "ConnectMediaReference($mediaRef)"
}

private val CONNECT_MEDIA_HEADER = Regex("^(authorization|x-[a-z0-9-]{1,40}|referer|user-agent)$", RegexOption.IGNORE_CASE)
private const val CONNECT_MEDIA_UNSUPPORTED = "This stream cannot be sent to the TV. Use Play using TV or local playback."

/** HTTP header names are case-insensitive. Return the canonical name the service expects. */
private fun canonicalConnectHeaderName(rawKey: String): String? {
    val key = rawKey.trim()
    if (!CONNECT_MEDIA_HEADER.matches(key)) return null
    return when {
        key.equals("authorization", ignoreCase = true) -> "Authorization"
        key.equals("referer", ignoreCase = true) -> "Referer"
        key.equals("user-agent", ignoreCase = true) -> "User-Agent"
        else -> "X-" + key.substring(2)
    }
}

internal fun connectMediaSourceOrNull(
    url: String?,
    headers: Map<String, String> = emptyMap(),
    streamType: String? = null,
): ConnectMediaSource? {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty() || !trimmed.startsWith("https://", ignoreCase = true)) return null
    return ConnectMediaSource(trimmed, headers.toMap(), streamType)
}

/**
 * Validates and trims a phone source before it is sent to /media/reference.
 * Guest sessions never send credential headers.
 */
internal fun sanitizeConnectMediaSource(source: ConnectMediaSource, isGuest: Boolean): ConnectMediaSource {
    val raw = source.url.trim()
    if (
        raw.isEmpty() ||
        raw.length > 2048 ||
        raw.any { it.code < 0x20 || it.code == 0x7f } ||
        !raw.startsWith("https://", ignoreCase = true)
    ) {
        throw ConnectException("UNSUPPORTED_MEDIA", CONNECT_MEDIA_UNSUPPORTED)
    }
    val afterScheme = raw.substring(8)
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isBlank() || authority.contains('@')) {
        throw ConnectException("UNSUPPORTED_MEDIA", CONNECT_MEDIA_UNSUPPORTED)
    }
    val streamType = source.kind?.lowercase().orEmpty()
    val path = raw.substringBefore('?').substringBefore('#').lowercase()
    if (streamType.contains("dash") || path.endsWith(".mpd")) {
        throw ConnectException("UNSUPPORTED_MEDIA", CONNECT_MEDIA_UNSUPPORTED)
    }
    val kind = when {
        streamType == "file" -> "file"
        streamType.contains("hls") || streamType.contains("m3u8") || path.endsWith(".m3u8") -> "hls"
        else -> "file"
    }
    val headers = linkedMapOf<String, String>()
    for ((key, value) in source.headers) {
        if (value.isBlank()) continue
        val canonical = canonicalConnectHeaderName(key) ?: continue
        if (value.length > 2048 || value.contains('\n') || value.contains('\r')) {
            throw ConnectException("UNSUPPORTED_MEDIA", CONNECT_MEDIA_UNSUPPORTED)
        }
        if (isGuest && !canonical.lowercase().startsWith("x-")) {
            throw ConnectException(
                "UNSUPPORTED_MEDIA",
                "This stream needs a sign-in header. Use Play using TV or local playback.",
            )
        }
        headers[canonical] = value
    }
    return ConnectMediaSource(url = raw, headers = headers, kind = kind)
}
