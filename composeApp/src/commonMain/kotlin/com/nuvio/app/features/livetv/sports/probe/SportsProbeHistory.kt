package com.nuvio.app.features.livetv.sports.probe

import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.profiles.ProfilePinCrypto

/** Accessed only on the app's main dispatcher. Nothing from a check is written to disk. */
internal class SportsProbeHistory {
    private data class Entry(val result: SportsProbeResult, val savedAt: Long)
    private val entries = LinkedHashMap<String, Entry>()

    fun find(key: String, now: Long): SportsProbeResult? {
        val entry = entries.remove(key) ?: return null
        if (now - entry.savedAt !in 0 until RETENTION_MS) return null
        entries[key] = entry
        return entry.result
    }

    fun remember(key: String, result: SportsProbeResult, now: Long): SportsProbeResult {
        if (result.status !in completed) return result
        val old = find(key, now)
        val saved = result.copy(
            checkedAtMs = now,
            frameRate = result.frameRate.takeIf { it > 0f }
                ?: old?.takeIf { it.width == result.width && it.height == result.height }?.frameRate ?: 0f,
        )
        if (old?.playbackVerified == true && !result.playbackVerified) return old
        entries[key] = Entry(saved, now)
        if (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        return saved
    }

    fun clear() = entries.clear()

    companion object {
        const val RETENTION_MS = 60 * 60_000L
        private const val MAX_ENTRIES = 128
        private val completed = setOf(SportsProbeStatus.WORKING, SportsProbeStatus.UNAVAILABLE,
            SportsProbeStatus.UNVERIFIED, SportsProbeStatus.PROTECTED)

        /** Store a fixed-size fingerprint of the configured feed, independent of guide metadata. */
        fun key(profileId: Int, channel: LiveChannel): String = ProfilePinCrypto.sha256Hex(buildString {
            fun field(value: String) { append(value.length).append(':').append(value) }
            field(profileId.toString())
            field(channel.key)
            field(channel.sourceId)
            field(channel.url)
            // Stalker supplies scoped headers after resolving the command. They vary per session.
            if (channel.stalker == null) {
                field(channel.headers.size.toString())
                channel.headers.entries.sortedBy { it.key }.forEach { (key, value) ->
                    field(key)
                    field(value)
                }
            }
            field(channel.stalker?.encode().orEmpty())
            val drm = channel.drm
            field(drm?.scheme.orEmpty())
            if (drm != null) {
                field(drm.license)
                field(drm.manifestType.orEmpty())
                drm.licenseHeaders.entries.sortedBy { it.key }.forEach { (key, value) ->
                    field(key)
                    field(value)
                }
            }
        })
    }
}
