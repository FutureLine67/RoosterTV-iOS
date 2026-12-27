package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodEpisode
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.VodKind
import com.nuvio.app.features.livetv.ondemand.VodMatch
import com.nuvio.app.features.livetv.stalker.StalkerGateway
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OnDemandSelectionTest {
    private val profile = MutableStateFlow(1)
    private var source = PlaylistSource("provider", "Provider", "https://example.invalid/list", importVod = true)
    private var user = LiveUserState()
    private var settings = LiveTvSettings()
    private val item = VodItem("provider", VodKind.SERIES, "show", "Provider show", "poster", "series", null, "42", 2020, null, 0)

    @Before fun setup() {
        mockkObject(LiveTvPreferences, OnDemandRepository, ProfileRepository, WatchProgressRepository, StalkerGateway)
        every { ProfileRepository.activeProfileId } answers { profile.value }
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.currentUserState() } answers { user }
        every { LiveTvPreferences.currentSettings() } answers { settings }
        every { OnDemandRepository.playlist(item.playlistId) } answers { source }
        every { WatchProgressRepository.progressForVideo(any()) } returns null
    }

    @After fun cleanup() { unmockkObject(StalkerGateway, WatchProgressRepository, ProfileRepository, OnDemandRepository, LiveTvPreferences) }

    @Test fun selectedEpisodeOpensManualSourceSelectionWithoutResolvingTheProvider() = runBlocking {
        val episode = VodEpisode(2, 3, "episode", "mkv", "Episode title", null, null, "stalker://not-opened")
        val launch = requireNotNull(OnDemandPlayback.streamSelection(item, episode, VodMatch("poster", "Matched show", "42", 1), 1))
        assertEquals("series", launch.type)
        assertEquals("tmdb:42", launch.parentMetaId)
        assertEquals("tmdb:42:2:3", launch.videoId)
        assertEquals(2, launch.seasonNumber)
        assertEquals(3, launch.episodeNumber)
        assertEquals("Episode title", launch.episodeTitle)
        assertTrue(launch.manualSelection)
        coVerify(exactly = 0) { StalkerGateway.resolve(any(), any(), any()) }
    }

    @Test fun staleProfilesDisabledProvidersAndHiddenOrLockedTitlesDoNotOpenSelection() = runBlocking {
        profile.value = 2
        assertNull(OnDemandPlayback.streamSelection(item, null, null, 1))
        profile.value = 1
        source = source.copy(enabled = false)
        assertNull(OnDemandPlayback.streamSelection(item, null, null, 1))
        source = source.copy(enabled = true)
        user = user.copy(vodHiddenCategories = setOf("series:provider:series"))
        assertNull(OnDemandPlayback.streamSelection(item, null, null, 1))
        user = user.copy(vodHiddenCategories = emptySet(), lockedGroups = setOf("vod:series:provider:series"))
        settings = settings.copy(parentalPin = "1234")
        assertNull(OnDemandPlayback.streamSelection(item, null, null, 1))
    }
}
