package com.nuvio.app.connect

/**
 * Local rules for turning the active phone stream into a scoped handoff media reference.
 *
 * URLs and headers only exist in memory for the registration request. They are never placed in
 * UI state, logs, storage or the prepared session body.
 */
object ConnectMediaRules {
    private val X_HEADER = Regex("^x-[a-z0-9-]{1,40}$")

    /** HTTP header names are case-insensitive; keep the approved canonical casing. */
    internal fun canonicalHeaderName(raw: String): String? {
        val lower = raw.trim().lowercase()
        return when {
            lower == "authorization" -> "Authorization"
            lower == "referer" -> "Referer"
            lower == "user-agent" -> "User-Agent"
            X_HEADER.matches(lower) -> "X-" + lower.removePrefix("x-")
                .split('-')
                .joinToString("-") { part -> part.replaceFirstChar { ch -> ch.uppercaseChar() } }
            else -> null
        }
    }

    fun descriptorFor(source: ConnectMediaSource?, isGuest: Boolean, allowHttp: Boolean = false): ConnectMediaDescriptor {
        val active = source ?: throw ConnectApiException(
            "INVALID_REQUEST",
            "Start a stream on the phone first, then send it to the TV.",
        )
        val url = active.url.trim()
        if (url.isBlank()) {
            throw ConnectApiException(
                "INVALID_REQUEST",
                "Start a stream on the phone first, then send it to the TV.",
            )
        }
        val cleartext = url.startsWith("http://", ignoreCase = true)
        if (cleartext && allowHttp && !isGuest) {
            validateHttpsUrl("https://" + url.substringAfter("://"))
            if (active.headers.any { (key, value) -> value.isNotBlank() && canonicalHeaderName(key) != "User-Agent" }) {
                throw ConnectApiException("UNSUPPORTED_MEDIA", "This HTTP stream requires private headers. Use Play using TV so the PC opens it from its own source.")
            }
        } else validateHttpsUrl(url)
        // Guests may send X-* headers and a generic User-Agent. Authorization and Referer stay blocked.
        val guestCredentialHeader = active.headers.any { (rawKey, value) ->
            if (value.isBlank()) return@any false
            val key = canonicalHeaderName(rawKey) ?: return@any false
            !key.startsWith("X-") && key != "User-Agent"
        }
        if (isGuest && guestCredentialHeader) {
            throw ConnectApiException(
                "UNSUPPORTED_MEDIA",
                "This stream needs sign-in. Use Play using TV or local playback.",
            )
        }
        val headers = linkedMapOf<String, String>()
        for ((rawKey, value) in active.headers) {
            val key = canonicalHeaderName(rawKey) ?: continue
            if (value.isBlank() || value.length > 2048 ||
                value.contains('\r') || value.contains('\n') ||
                (isGuest && !key.startsWith("X-") && key != "User-Agent")
            ) continue
            headers[key] = value
            if (headers.size == 8) break
        }
        return ConnectMediaDescriptor(kind = mediaKind(url), url = url, headers = headers)
    }

    fun castRequest(
        source: ConnectMediaSource?,
        title: String,
        isLive: Boolean,
        startPositionMs: Long,
    ): ConnectCastRequest {
        val active = source ?: throw ConnectApiException(
            "INVALID_REQUEST",
            "Start a stream on the phone first, then use Cast.",
        )
        val url = active.url.trim()
        if (url.isBlank()) {
            throw ConnectApiException(
                "INVALID_REQUEST",
                "Start a stream on the phone first, then use Cast.",
            )
        }
        validateHttpsUrl(url)
        if (active.headers.any { (_, value) -> value.isNotBlank() }) {
            throw ConnectApiException(
                "UNSUPPORTED_MEDIA",
                "Cast cannot play a stream that needs sign-in. Use Play on TV or local playback.",
            )
        }
        val cleanTitle = buildString {
            for (char in title.trim()) {
                if (char.code >= 0x20 && char.code != 0x7F) append(char)
            }
        }.take(256).ifBlank { "Rooster TV" }
        val kind = mediaKind(url)
        val mime = when {
            kind == "hls" || isLive -> "application/x-mpegurl"
            url.substringBefore('?').lowercase().endsWith(".webm") -> "video/webm"
            url.substringBefore('?').lowercase().endsWith(".mp3") -> "audio/mpeg"
            else -> "video/mp4"
        }
        return ConnectCastRequest(
            url = url,
            mimeType = mime,
            title = cleanTitle,
            isLive = isLive,
            startPositionMs = startPositionMs.coerceAtLeast(0L),
        )
    }

    fun mediaKind(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return if (path.endsWith(".m3u8") || path.contains(".m3u8") || path.contains("/hls/")) {
            "hls"
        } else {
            "file"
        }
    }

    private fun validateHttpsUrl(url: String) {
        if (url.length > 2048 || url.any { it.code < 0x20 || it.code == 0x7F || it.isWhitespace() }) {
            throw ConnectApiException(
                "UNSUPPORTED_MEDIA",
                "This stream address is not allowed. Use Play using TV or local playback.",
            )
        }
        if (!url.lowercase().startsWith("https://")) {
            throw ConnectApiException(
                "UNSUPPORTED_MEDIA",
                "Only HTTPS streams can be sent to the TV. Use Play using TV or local playback.",
            )
        }
        val authority = url.substringAfter("https://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if (authority.isBlank() || authority.contains('@') || authority.startsWith(":")) {
            throw ConnectApiException(
                "UNSUPPORTED_MEDIA",
                "This stream address is not allowed. Use Play using TV or local playback.",
            )
        }
    }
}

data class ConnectCastRequest(
    val url: String,
    val mimeType: String,
    val title: String,
    val isLive: Boolean,
    val startPositionMs: Long = 0L,
)
