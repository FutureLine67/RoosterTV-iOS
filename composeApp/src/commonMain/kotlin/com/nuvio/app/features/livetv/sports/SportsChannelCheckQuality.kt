package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.sports.probe.SportsProbeResult
import com.nuvio.app.features.livetv.sports.probe.SportsProbeStatus

internal fun sportsQualityWithChannelChecks(
    playbackQuality: Map<String, String>,
    checks: Map<String, SportsProbeResult>,
): Map<String, String> {
    var merged: MutableMap<String, String>? = null
    checks.forEach { (key, result) ->
        if (result.status != SportsProbeStatus.WORKING) return@forEach
        val checked = measuredSportsQuality(result.width, result.height, result.frameRate) ?: return@forEach
        val playback = playbackQuality[key]?.takeIf { '×' in it }
        // Full playback is the stronger observation. A check can fill in a missing FPS at
        // the same dimensions, without overriding a known rate or a different rendition.
        if (playback != null && (playback != checked.label.substringBefore(" · ") || checked.frameRate == 0f)) {
            return@forEach
        }
        if (merged == null) merged = playbackQuality.toMutableMap()
        merged?.set(key, checked.label)
    }
    return merged ?: playbackQuality
}
