package com.nuvio.app.features.livetv.home

import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import com.nuvio.app.features.livetv.model.ChannelGroup
import com.nuvio.app.features.livetv.model.CustomGroup
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.ondemand.VodCategory
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.sports.SportsCatalog
import com.nuvio.app.features.livetv.sports.SportsSettings
import com.nuvio.app.features.livetv.ui.LiveTvViewState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HomeRowSourcesTest {
    private val names = mapOf("provider" to "Provider", "other" to "Other")
    private fun channel(id: String, group: String, provider: String = "provider") =
        LiveChannel(id, provider, names[provider].orEmpty(), id, null, null, null, group, group, 1, "https://fixture.invalid/$id.ts")

    @Test fun editChannelsIncludesSpecialProviderAndCustomSourcesButKeepsProfileLocks() {
        val channels = listOf(channel("news", "News"), channel("adult", "Adult"), channel("hidden", "Hidden"), channel("other", "Other", "other"))
        val user = LiveUserState(hiddenGroups = setOf("Hidden"), hiddenPlaylists = setOf("other"),
            customGroups = listOf(CustomGroup("custom:mine", "My group", listOf("news")), CustomGroup("custom:locked", "Private", listOf("news"))),
            lockedGroups = setOf("custom:locked"))
        val list = LiveTvViewState.build(channels, user, LiveTvSettings(parentalPin = "1234", lockAdultContent = true,
            showFavoritesGroup = false, showRecentGroup = false), hasSources = true)
        val choices = homeChannelSourceChoices(list, names, favoritesLabel = "Favorites", recentLabel = "Recent")
        assertEquals(listOf(ChannelGroup.FAVORITES, ChannelGroup.RECENT), choices.take(2).map { it.source })
        assertEquals(setOf(ChannelGroup.FAVORITES, ChannelGroup.RECENT, "News", "custom:mine"), choices.map { it.source }.toSet())
        assertEquals(listOf("custom:mine"), homeChannelSourceChoices(list, names, customOnly = true).map { it.source })
        assertEquals(listOf("News"), homeChannelSourceChoices(list, names, customOnly = false).map { it.source })
    }

    @Test fun editVodKeepsRawProviderLabelsAndExcludesHiddenOtherProfileAndLockedSources() {
        val movie = VodCategory("provider", VodKind.MOVIE, "movies", "Provider films", 12)
        val series = VodCategory("provider", VodKind.SERIES, "series", "Provider series", 6)
        val hidden = movie.copy(id = "hidden")
        val other = movie.copy(playlistId = "other")
        val locked = movie.copy(id = "locked")
        val adult = movie.copy(id = "adult", name = "Adult 18+")
        val user = LiveUserState(vodHiddenCategories = setOf(hidden.uid), hiddenPlaylists = setOf("other"),
            lockedGroups = setOf("vod:${locked.uid}"), vodGroupNames = mapOf(movie.uid to "My films"))
        val choices = homeVodSourceChoices(listOf(movie, hidden, other, locked, adult, series), user,
            LiveTvSettings(parentalPin = "1234", lockAdultContent = true), names, "Movies", "Series")
        assertEquals(listOf("group:${movie.uid}", "group:${series.uid}"), choices.map { it.source })
        assertEquals("My films", choices.first().title)
        assertEquals("Provider films", choices.first().label)
    }

    @Test fun sportsEditCanReturnToAllSportsAndStillHonorsHiddenLeagues() {
        val original = SportsSettings(region = "US")
        val league = SportsCatalog.ordered(original).first { SportsCatalog.shown(it, original) }
        val hidden = SportsCatalog.toggleShown(league, original)
        val addChoices = homeSportsSourceChoices(hidden, "Sports", "Leagues")
        assertFalse(addChoices.any { !it.heading && it.source.isBlank() })
        val editChoices = homeSportsSourceChoices(hidden, "Sports", "Leagues", allSportsLabel = "All Sports")
        assertEquals("All Sports", editChoices.first().title)
        assertFalse(editChoices.first().heading)
        assertFalse(editChoices.any { it.source == "league:${league.id}" })
        val row = HomeLiveRow("saved", HomeLiveRow.KIND_SPORTS, "league:${league.id}", title = "My games", after = "continue")
        val kept = keepUnavailableHomeSource(editChoices, row.source, "Unavailable", "Saved source kept")
        assertEquals(row.source, kept.first().source)
        assertFalse(kept.first().enabled)
        assertSame(row, withHomeRowSource(row, kept.first()))
        assertEquals(row.copy(source = ""), withHomeRowSource(row, editChoices.first()))
    }

    @Test fun changingSourceRetainsIdentityAnchorAndOptionsAndClearsAnObsoleteVodLabel() {
        val channelRow = HomeLiveRow("stable", HomeLiveRow.KIND_CHANNELS, ChannelGroup.FAVORITES,
            title = "Evening", sort = "number", showNext = true, hidePlaceholders = true, opensGuide = true,
            playsGame = true, startingSoon = false, shape = HomeLiveRow.SHAPE_PORTRAIT, after = "continue", label = "future metadata")
        var changed = channelRow
        for (source in listOf(ChannelGroup.RECENT, "custom:mine", "News", ChannelGroup.FAVORITES)) {
            changed = withHomeRowSource(changed, HomeRowSourceChoice(source, source))
            assertEquals(channelRow.copy(source = source), changed)
        }
        val vod = channelRow.copy(kind = HomeLiveRow.KIND_VOD, source = "group:movie:provider:movies", label = "Provider films")
        val recent = withHomeRowSource(vod, HomeRowSourceChoice(HomeLiveRow.VOD_RECENT_MOVIES, "Movies"))
        assertEquals("", recent.label)
        val continued = withHomeRowSource(recent, HomeRowSourceChoice(HomeLiveRow.VOD_CONTINUE, "Continue"))
        val group = withHomeRowSource(continued, HomeRowSourceChoice("group:series:provider:series", "My series", label = "Provider series"))
        assertEquals(vod.copy(source = "group:series:provider:series", label = "Provider series"), group)
        assertEquals(listOf(group), HomeLiveRow.decode(HomeLiveRow.encode(listOf(group))))
    }

    @Test fun unavailableSourcesStaySelectedWithoutExposingAHiddenGroupName() {
        val row = HomeLiveRow("row", HomeLiveRow.KIND_CHANNELS, "private:group", title = "Saved row")
        val choices = keepUnavailableHomeSource(listOf(HomeRowSourceChoice(ChannelGroup.FAVORITES, "Favorites")),
            row.source, "Saved source unavailable", "Your saved source is kept")
        assertEquals("Saved source unavailable", choices.first().title)
        assertFalse(choices.first().enabled)
        assertSame(row, withHomeRowSource(row, choices.first()))
        assertSame(row, withHomeRowSource(row, HomeRowSourceChoice("", "Heading", heading = true)))
        assertEquals(row.copy(source = ChannelGroup.FAVORITES), withHomeRowSource(row, choices.last()))
    }

    @Test fun anEditedRowRoundTripsWithoutChangingAnotherProfilesSourceOrItsNeighbors() = runTest {
        val store = LiveTvPreferencesStore().apply { installPersistence({ null }, {}) }
        val row = HomeLiveRow("stable", HomeLiveRow.KIND_CHANNELS, ChannelGroup.FAVORITES, after = "continue")
        val neighbor = row.copy(id = "neighbor", source = "News", after = row.key)
        store.editHomeRows { HomeLiveRow.encode(listOf(row, neighbor)) }
        store.onProfileChanged(2)
        store.editHomeRows { raw -> HomeLiveRow.encode(HomeLiveRow.decode(raw).map {
            if (it.id == row.id) withHomeRowSource(it, HomeRowSourceChoice(ChannelGroup.RECENT, "Recent")) else it
        }) }
        assertEquals(listOf(row.copy(source = ChannelGroup.RECENT), neighbor), HomeLiveRow.decode(store.homeRowsJson.first()))
        store.onProfileChanged(1)
        assertEquals(listOf(row, neighbor), HomeLiveRow.decode(store.homeRowsJson.first()))
        assertTrue(store.rawData.value.keys.any { it.endsWith("_p2") })
    }
}
