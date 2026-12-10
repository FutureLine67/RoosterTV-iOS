package com.nuvio.app.features.livetv.ui

import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.model.PlaylistSource
import com.nuvio.app.features.livetv.parental.ParentalControls
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

/** Actual station index and current preference/source admission, without a Sports event. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class GuideStationCurrentAdmissionTest {
    private fun feed(index: Int, name: String = "ESPN HD") = LiveChannel("feed$index", "p$index", "Provider $index", name,
        null, null, null, "group$index", "USA Sports", index, "https://example.invalid/$index.ts")
    private val original = listOf(feed(1), feed(2, "ESPN FHD"), feed(3, "ESPN West HD"))
    private val display = MutableStateFlow(original)
    private val raw = MutableStateFlow(original)
    private var settings = LiveTvSettings(groupDuplicateChannels = true)
    private var user = LiveUserState()
    private var providers = (1..3).map { PlaylistSource("p$it", "Provider $it", "https://example.invalid/list$it") }
    private val state = MutableStateFlow(LiveTvListState())

    @Before fun setup() {
        mockkObject(LiveTvPreferences, LiveTvRepository, LiveTvViewState)
        every { LiveTvPreferences.currentSettings() } answers { settings }
        every { LiveTvPreferences.currentUserState() } answers { user }
        every { LiveTvPreferences.currentPlaylists() } answers { providers }
        every { LiveTvRepository.displayChannels } returns display
        every { LiveTvRepository.channels } returns raw
        every { LiveTvViewState.list } returns state
        ParentalControls.relock()
        rebuild()
    }
    @After fun cleanup() { ParentalControls.relock(); unmockkObject(LiveTvViewState, LiveTvRepository, LiveTvPreferences) }

    private fun rebuild() {
        state.value = LiveTvListState(visible = display.value, guideStations = GuideStations.build(display.value, raw.value, settings,
            providers.associate { it.id to it.name }), backupEligible = display.value.mapTo(HashSet()) { it.key },
            stationDisplay = display.value, stationRaw = raw.value)
    }

    @Test fun actualStationMembershipPreservesTimeFeedBoundariesAndCurrentSourceEpoch() {
        val host = CurrentGuideStationProbeHost("feed1")
        assertEquals(setOf("feed1", "feed2"), host.channels().map { it.key }.toSet())
        display.value = display.value.map { if (it.key == "feed2") it.copy(url = "https://new.example.invalid/feed.ts") else it }
        assertTrue(host.channels().isEmpty(), "An old derived list cannot authorize a replaced source")
        rebuild()
        assertEquals("https://new.example.invalid/feed.ts", host.channels().single { it.key == "feed2" }.url)
    }

    @Test fun newlyHiddenDisabledOrLockedSourcesAreDeniedBeforeDerivedListRecomposition() {
        val host = CurrentGuideStationProbeHost("feed1")
        user = user.copy(hiddenPlaylists = setOf("p2")); assertEquals(listOf("feed1"), host.channels().map { it.key })
        user = LiveUserState(hiddenChannels = setOf("feed1")); assertTrue(host.channels().isEmpty())
        user = LiveUserState(); providers = providers.map { if (it.id == "p2") it.copy(enabled = false) else it }
        assertEquals(listOf("feed1"), host.channels().map { it.key })
        providers = providers.map { it.copy(enabled = true) }; settings = settings.copy(parentalPin = "1234")
        user = LiveUserState(lockedGroups = setOf("group2")); assertEquals(listOf("feed1"), host.channels().map { it.key })
    }

    @Test fun groupingAndLiveFeatureOffDoNotExposeAnAlternativesCheck() {
        val host = CurrentGuideStationProbeHost("feed1")
        settings = settings.copy(groupDuplicateChannels = false); assertTrue(host.channels().isEmpty())
        settings = settings.copy(groupDuplicateChannels = true, showInSidebar = false); assertTrue(host.channels().isEmpty())
    }
}
