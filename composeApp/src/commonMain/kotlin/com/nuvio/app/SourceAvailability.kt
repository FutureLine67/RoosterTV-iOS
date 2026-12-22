package com.nuvio.app

// Stock metadata and subtitles cannot play media. Count configured providers even
// if an individual provider is temporarily offline or its manifest is loading.
internal fun hasMediaAddon(url: String, resourceNames: List<String>? = null): Boolean {
    val host = url.substringAfter("://").substringBefore('/').lowercase()
    return host !in setOf(
        "v3-cinemeta.strem.io", "cinemeta-v3.strem.io", "cinemeta.strem.io",
        "opensubtitles-v3.strem.io", "opensubtitles.strem.io",
    ) && url.isNotBlank() && (resourceNames == null || "stream" in resourceNames)
}

// Loading is not permission to reveal Home or a restored/deep-linked screen.
internal fun sourceSetupNeeded(hasSources: Boolean?): Boolean = hasSources != true
