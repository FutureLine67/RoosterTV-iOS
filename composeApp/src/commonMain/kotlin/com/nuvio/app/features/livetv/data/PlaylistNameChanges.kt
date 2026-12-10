package com.nuvio.app.features.livetv.data

import com.nuvio.app.features.livetv.model.PlaylistSource

/** A display-name edit preserves the current provider setup and learned runtime fields. */
internal object PlaylistNameChanges {
    fun onlyNameChanged(before: PlaylistSource, edited: PlaylistSource): Boolean =
        before.name != edited.name && setup(before) == setup(edited)

    /** A stale dialog cannot redirect a renamed/replaced source that changed after capture. */
    fun rename(current: PlaylistSource, expected: PlaylistSource, name: String): PlaylistSource {
        val clean = name.trim()
        if (clean.isEmpty() || clean == current.name || current.name != expected.name || setup(current) != setup(expected)) return current
        return current.copy(name = clean)
    }

    private fun setup(value: PlaylistSource) = value.copy(
        name = "", lastUpdatedMs = 0, lastError = null, channelCount = 0,
        fallbackUserAgent = "", serverTimezone = "", catchupNoHlsSince = 0,
        linkServer = "", linkUsername = "", linkPassword = "", vodInPlaylist = false,
    )
}
