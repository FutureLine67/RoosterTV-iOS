package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.model.BackupOrder
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.sports.probe.SportsProbeResult
import com.nuvio.app.features.livetv.sports.probe.SportsProbeStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class SportsChannelCheckQualityTest {
    private fun channel(key: String, name: String = "Sports $key", source: String = "provider") = ChannelMatch(
        LiveChannel(key, source, "Playlist", name, null, null, null, "group", "Sports", 1, ""),
        80, "Guide", null, null, false,
    )

    @Test
    fun successfulChecksRankExistingSuggestionsByResolutionAndFrameRate() {
        val matches = listOf(channel("a"), channel("b"), channel("c"))
        val results = mapOf(
            "a" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1280, height = 720, frameRate = 60f),
            "b" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1920, height = 1080, frameRate = 50f),
            "c" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1920, height = 1080, frameRate = 59.94f),
        )
        val quality = sportsQualityWithChannelChecks(emptyMap(), results)
        assertEquals("1920×1080 · 59.94 fps", quality["c"])
        assertEquals(listOf("c", "b", "a"), sportsGameChannelRows(matches, quality, true, checks = results).map { it.match.channel.key })
    }

    @Test
    fun checksPreserveActualPlaybackAndCanCompleteMissingRate() {
        val playback = mapOf("a" to "1920×1080 · 60 fps", "b" to "1280×720", "c" to "4K", "d" to "1920×1080")
        val results = mapOf(
            "a" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1920, height = 1080),
            "b" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1280, height = 720, frameRate = 50f),
            "c" to SportsProbeResult(SportsProbeStatus.UNVERIFIED, width = 1280, height = 720, frameRate = 50f),
            "d" to SportsProbeResult(SportsProbeStatus.WORKING, width = 1280, height = 720, frameRate = 50f),
        )
        assertEquals(playback + ("b" to "1280×720 · 50 fps"), sportsQualityWithChannelChecks(playback, results))
    }

    @Test
    fun checkingShowsEveryCopyEvenWithBestChannelFirstOff() {
        val copies = listOf(channel("a", "TNT FHD"), channel("b", "TNT HD"))
        assertEquals(2, sportsGameChannelRows(copies, emptyMap(), false).single().copies)
        assertEquals(
            listOf("a", "b"),
            sportsGameChannelRows(copies, emptyMap(), false, checks = emptyMap()).map { it.match.channel.key },
        )
    }

    @Test
    fun healthOrdersWorkingAndUnavailableWithinPreferredSourceAndKeepsUnknownsStable() {
        val matches = listOf(
            channel("other", source = "backup"),
            channel("unavailable", name = "TNT 4K", source = "main"),
            channel("unknown1", source = "main"),
            channel("unknown2", source = "main"),
            channel("working", name = "TNT HD", source = "main"),
        )
        val checks = mapOf(
            "other" to SportsProbeResult(SportsProbeStatus.WORKING),
            "working" to SportsProbeResult(SportsProbeStatus.WORKING),
            "unavailable" to SportsProbeResult(SportsProbeStatus.UNAVAILABLE),
            "unknown1" to SportsProbeResult(SportsProbeStatus.CHECKING),
        )
        val ids = sportsGameChannelRows(matches, emptyMap(), true,
            BackupOrder.ranking(BackupOrder.withSources(LiveTvSettings(), listOf("main", "backup"))), checks)
            .map { it.match.channel.key }
        assertEquals(listOf("working", "unknown1", "unknown2", "unavailable", "other"), ids)
    }
}
