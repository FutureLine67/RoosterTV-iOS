package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.model.ChannelPlacement
import com.nuvio.app.features.livetv.model.ChannelSort
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LiveTvViewStateMemoryTest {
    @Test
    fun visibleListReusesChannelsWhenNoFilterApplies() {
        val channels = listOf(channel("one"), channel("two"))
        val state = LiveTvViewState.build(
            channels = channels,
            user = LiveUserState(),
            s = LiveTvSettings(channelSort = ChannelSort.PLAYLIST),
            hasSources = true,
        )

        assertSame(channels, state.visible)
    }

    @Test
    fun hiddenChannelsRemainFiltered() {
        val channels = listOf(channel("one"), channel("two"))
        val state = LiveTvViewState.build(
            channels = channels,
            user = LiveUserState(hiddenChannels = setOf("one")),
            s = LiveTvSettings(channelSort = ChannelSort.PLAYLIST),
            hasSources = true,
        )

        assertEquals(listOf("two"), state.visible.map { it.key })
    }

    @Test
    fun lockedGroupsRemainHiddenUntilUnlocked() {
        val state = LiveTvViewState.build(
            channels = listOf(channel("one")),
            user = LiveUserState(lockedGroups = setOf("group")),
            s = LiveTvSettings(parentalPin = "1234", channelSort = ChannelSort.PLAYLIST),
            hasSources = true,
        )

        assertTrue(state.visible.isEmpty())
        assertTrue("group" in state.lockedGroupIds)
        assertTrue(state.sections.any { it.group.id == "group" && it.channels.isEmpty() })
    }

    @Test
    fun favoriteCopiesRemainAvailableWhenTheirHomeGroupIsHidden() {
        val base = channel("one")
        val favoriteSpot = ChannelPlacement.keyFor(base.key, "group")
        val state = LiveTvViewState.build(
            channels = listOf(base),
            user = LiveUserState(
                hiddenGroups = setOf("group"),
                favorites = listOf(favoriteSpot),
                channelNames = mapOf(favoriteSpot to "Favorite copy"),
            ),
            s = LiveTvSettings(channelSort = ChannelSort.PLAYLIST),
            hasSources = true,
        )

        assertEquals(listOf(favoriteSpot), state.favorites.map { it.key })
        assertEquals("Favorite copy", state.favorites.single().name)
    }

    private fun channel(key: String) = LiveChannel(
        key = key,
        sourceId = "playlist",
        sourceName = "Playlist",
        name = key,
        tvgId = null,
        tvgName = null,
        logo = null,
        groupId = "group",
        group = "Group",
        number = 1,
        url = "",
    )
}
