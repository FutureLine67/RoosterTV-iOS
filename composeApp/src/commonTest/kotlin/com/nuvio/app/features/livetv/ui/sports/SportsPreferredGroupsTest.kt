package com.nuvio.app.features.livetv.ui.sports

import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.sports.EventSource
import com.nuvio.app.features.livetv.sports.GameState
import com.nuvio.app.features.livetv.sports.GuideSearch
import com.nuvio.app.features.livetv.sports.SportsEvent
import com.nuvio.app.features.livetv.sports.SportsMatcher
import com.nuvio.app.features.livetv.sports.SportsSettings
import com.nuvio.app.features.livetv.sports.editSportsSettingsJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsPreferredGroupsTest {
    private fun channel(key: String, group: String) =
        LiveChannel(key, "provider", "Provider", key, null, null, null, "provider:$group", group, 1, "https://example.invalid/$key")

    @Test
    fun sharedGroupIdentityMatchesAcrossProvidersAndCaseWithoutBlankChoices() {
        val groups = preferredSportsGroups(listOf(
            channel("one", " Sports "), channel("two", "SPORTS").copy(sourceId = "other"),
            channel("three", "News"), channel("four", " "),
        ), emptySet())
        assertEquals(listOf(PreferredSportsGroup("sports", "Sports", 2), PreferredSportsGroup("news", "News", 1)), groups)
    }

    @Test
    fun temporarilyUnavailableSavedGroupsRemainVisibleAndRemovable() {
        val groups = preferredSportsGroups(listOf(channel("one", "News")), setOf("Old Sports", " OLD SPORTS ", "News", ""))
        assertEquals(listOf(PreferredSportsGroup("old sports", "Old Sports", 0), PreferredSportsGroup("news", "News", 1)), groups)
    }

    @Test
    fun savedGroupSelectionGetsAMatchingChannelPastTheFortyResultCapWithoutFilteringOtherGroups() {
        val now = 1_800_000_000_000L
        val program = EpgProgram(now - 60_000, now + 60_000, "Game")
        val ordinary = (1..40).map { channel("$it", "Other").copy(name = "Sports 4K") }
        val preferred = channel("preferred", " ESPN+ ").copy(name = "Sports 720p60")
        val channels = ordinary + preferred
        val event = SportsEvent("guide:game", "motogp", program.startMs, true, GameState.LIVE, program.title,
            null, null, null, null, source = EventSource.GUIDE, guideHits = channels.map { it.key to program })
        val selected = preferredSportsGroups(channels, emptySet()).single { it.key == "espn+" }.key
        val settings = SportsSettings.fromJson(editSportsSettingsJson(null) { it.copy(preferredGroups = setOf(selected)) })
        val matches = SportsMatcher(GuideSearch.InMemory(emptyMap())).match(SportsMatcher.Input(
            listOf(event), channels, emptyMap(), 0L, settings, now, readGuide = false,
        )).matches.getValue(event.id)
        assertEquals(40, matches.size)
        assertEquals(preferred.key, matches.first().channel.key)
        assertTrue(matches.any { it.channel.group == "Other" })
    }
}
