package com.nuvio.app.features.livetv.calendar

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.livetv.data.EpgStore
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvPreferencesStore
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.TitleMatchFixes
import com.nuvio.app.features.livetv.data.exportForSync
import com.nuvio.app.features.livetv.data.importFromSync
import com.nuvio.app.features.livetv.model.*
import com.nuvio.app.features.livetv.ui.*
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Actual touch chip + production menu state/action + isolated real preference edits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalendarLiveBellTouchTest {
    @get:Rule val compose = createComposeRule()
    private val preferences = LiveTvPreferencesStore().apply { installPersistence(load = { null }, save = {}) }
    private val profile = MutableStateFlow(1)
    private val generation = MutableStateFlow(1)
    private val user = MutableStateFlow(LiveUserState())
    private val settings = MutableStateFlow(LiveTvSettings())
    private val provider = PlaylistSource("provider", "Provider", "https://fixture.invalid")
    private val providers = MutableStateFlow(listOf(provider))
    private val channel = LiveChannel("channel", "provider", "Provider", "Film Channel", null, null, null,
        "films", "Films", 1, "https://fixture.invalid/movie.ts")
    private val channels = MutableStateFlow(listOf(channel))
    private val now = 2_000_000_000_000L
    private val program = EpgProgram(now + 60_000, now + 7_260_000, "Movie", category = "Movie", year = 2026)
    private val currentProgram = AtomicReference(program)
    private val lookups = AtomicInteger()
    private lateinit var follows: MutableStateFlow<List<CalendarFollow>>
    private var previousFollows = emptyList<CalendarFollow>()
    private var previousLoaded = false
    private val previousFlows = LinkedHashMap<String, Any?>()
    private var previousHits = emptyMap<String, List<CalendarGuideHit>>()
    private var previousAiringGeneration = 0L
    private val loadedField get() = CalendarRepository.javaClass.getDeclaredField("listsLoaded").apply { isAccessible = true }

    @Before fun setup() {
        mockkObject(LiveTvPreferences, LiveTvRepository, EpgStore, LiveTvClock)
        every { LiveTvPreferences.activeProfile } returns profile
        every { LiveTvPreferences.currentUserState() } answers { user.value }
        every { LiveTvPreferences.userState } returns user
        every { LiveTvPreferences.currentSettings() } answers { settings.value }
        every { LiveTvPreferences.settings } returns settings
        every { LiveTvPreferences.currentPlaylists() } answers { providers.value }
        every { LiveTvPreferences.playlists } returns providers
        every { LiveTvPreferences.calendarFollowsNow() } answers { preferences.calendarFollowsNow() }
        every { LiveTvPreferences.editCalendarFollows(any()) } answers { preferences.editCalendarFollows(firstArg()) }
        every { LiveTvPreferences.calendarHiddenShowsNow() } answers { preferences.calendarHiddenShowsNow() }
        every { LiveTvPreferences.editCalendarHiddenShows(any()) } answers { preferences.editCalendarHiddenShows(firstArg()) }
        every { LiveTvRepository.displayChannels } returns channels
        every { LiveTvRepository.guideGeneration } returns generation
        every { LiveTvRepository.programs } returns MutableStateFlow(emptyMap())
        every { EpgStore.program(channel.key, any()) } answers { currentProgram.get() }
        every { LiveTvClock.nowMs() } returns now
        mockkObject(CalendarRepository)
        every { CalendarRepository.refresh(any()) } just Runs
        @Suppress("UNCHECKED_CAST")
        follows = CalendarRepository.javaClass.getDeclaredField("_follows").apply { isAccessible = true }
            .get(CalendarRepository) as MutableStateFlow<List<CalendarFollow>>
        previousFollows = follows.value
        previousLoaded = loadedField.getBoolean(CalendarRepository)
        for (name in listOf("_state", "_airing", "_guideSources", "_hidden")) {
            @Suppress("UNCHECKED_CAST")
            val flow = CalendarRepository.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(CalendarRepository) as MutableStateFlow<Any?>
            previousFlows[name] = flow.value
        }
        previousHits = CalendarGuide.hits.value
        previousAiringGeneration = CalendarRepository.javaClass.getDeclaredField("airingGeneration").apply { isAccessible = true }.getLong(CalendarRepository)
        loadedField.setBoolean(CalendarRepository, true)
        follows.value = emptyList()
    }

    @After fun cleanup() {
        follows.value = previousFollows
        loadedField.setBoolean(CalendarRepository, previousLoaded)
        for ((name, value) in previousFlows) {
            @Suppress("UNCHECKED_CAST")
            val flow = CalendarRepository.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(CalendarRepository) as MutableStateFlow<Any?>
            flow.value = value
        }
        CalendarGuide.publish(previousHits)
        CalendarRepository.javaClass.getDeclaredField("airingGeneration").apply { isAccessible = true }.setLong(CalendarRepository, previousAiringGeneration)
        unmockkObject(CalendarRepository, LiveTvClock, EpgStore, LiveTvRepository, LiveTvPreferences)
    }

    private fun resolver() = CalendarLiveTitleResolver(lookup = {
        lookups.incrementAndGet()
        TitleMatchFixes.Candidate(42, false, "Movie", 2026, null, null, null, emptyList(), 100)
    }, show = { null }, now = { now })

    @Test fun touchingTheMovieBellWritesAndRemovesOnlyItsExactAiringAndRetainsOpaqueData() {
        val release = CalendarFollow("ttmovie", "movie", "Movie", imdbId = "ttmovie")
        preferences.editCalendarFollows { CalendarFollows.merge("""[{"id":"future","type":"future","data":{"keep":7}}]""", listOf(release)) }
        follows.value = CalendarFollows.decode(preferences.calendarFollowsNow())
        val source = resolver()
        compose.setContent { NuvioTheme { rememberCalendarLiveBell(program, channel, resolver = source)?.let { CalendarLiveBellChip(it) } } }
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Put this airing on Calendar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Put this airing on Calendar").performClick()
        compose.onNodeWithText("Remove this airing").assertExists()
        compose.runOnIdle {
            val choice = CalendarFollows.decode(preferences.calendarFollowsNow()).single { it.isAiring }
            assertEquals(CalendarFollow.airingId(channel.key, program.startMs), choice.id)
            assertEquals(program.startMs, choice.startMs)
            assertEquals(program.stopMs, choice.stopMs)
            assertEquals(channel.key, choice.channelKey)
            assertTrue(preferences.calendarFollowsNow().contains("\"keep\":7"))
            assertTrue(preferences.currentUserState().reminders.isEmpty())
        }
        compose.onNodeWithText("Remove this airing").performClick()
        compose.runOnIdle {
            assertEquals(listOf(release), CalendarFollows.decode(preferences.calendarFollowsNow()))
            assertTrue(preferences.calendarFollowsNow().contains("\"keep\":7"))
            assertEquals(1, lookups.get())
            verify(exactly = 0) { CalendarRepository.refresh(any()) }
        }
    }

    @Test fun hidePersistsItsExactFollowRemovalAcrossRealPortableExportAndReload() {
        val one = CalendarFollow(CalendarFollow.airingId(channel.key, program.startMs), "airing", "Movie", imdbId = "ttmovie",
            channelKey = channel.key, startMs = program.startMs, stopMs = program.stopMs)
        val two = one.copy(id = CalendarFollow.airingId(channel.key, program.startMs + 86_400_000),
            startMs = program.startMs + 86_400_000, stopMs = program.stopMs + 86_400_000)
        val series = CalendarFollow("ttseries", "series", "A series")
        preferences.editCalendarFollows { CalendarFollows.merge("""[{"id":"future","type":"unknown","keep":7}]""", listOf(one, two, series)) }
        follows.value = CalendarFollows.decode(preferences.calendarFollowsNow())
        CalendarRepository.hide(CalendarAirings.entries(listOf(one), now).single())
        val restored = LiveTvPreferencesStore().apply { installPersistence(load = { null }, save = {}) }
        restored.importFromSync(preferences.exportForSync())
        assertEquals(setOf(two.id, series.id), CalendarFollows.decode(restored.calendarFollowsNow()).map { it.id }.toSet())
        assertTrue(restored.calendarFollowsNow().contains("\"keep\":7"))
        assertTrue(restored.calendarHiddenShowsNow().contains(one.id))
        assertTrue(restored.currentUserState().reminders.isEmpty())
        verify(exactly = 0) { CalendarRepository.refresh(any()) }
    }

    @Test fun aNewAiringDayRejectsOldFetchAndGuideResultsIncludingAfterTheNewFetchFails() {
        val dayA = now
        val dayB = now + 86_400_000
        val oldEntry = CalendarEntry("day-a", CalendarKind.EPISODE, "ttshow", "series", "Show", null, null,
            airMs = dayA, listedAirMs = dayA, plainAirMs = dayA, dayMs = dayA)
        val a = requireNotNull(CalendarRepository.beginAiring(dayA, true))
        assertTrue(CalendarRepository.finishAiring(a, AiringToday(dayA, listOf(oldEntry))))
        val oldRequest = CalendarGuideRequest(CalendarRepository.guideSources.value, CalendarGuideSessions.access(), generation.value,
            channels.value, CalendarRepository.channelPicks.value)
        val b = requireNotNull(CalendarRepository.beginAiring(dayB, true))
        assertEquals(dayB, CalendarRepository.airing.value.dayMs)
        assertTrue(CalendarRepository.airing.value.entries.isEmpty())
        CalendarRepository.publishGuide(oldRequest, mapOf(oldEntry.key to listOf(CalendarGuideHit(channel.key, channel.name, null,
            EpgProgram(dayA, dayA + 60_000, oldEntry.title)))))
        assertTrue(CalendarRepository.airing.value.entries.isEmpty())
        assertFalse(CalendarRepository.finishAiring(a, AiringToday(dayA, listOf(oldEntry))))
        assertTrue(CalendarRepository.finishAiring(b, AiringToday(dayB, emptyList(), false, "offline")))
        val fresh = CalendarGuideRequest(CalendarRepository.guideSources.value, CalendarGuideSessions.access(), generation.value,
            channels.value, CalendarRepository.channelPicks.value)
        CalendarRepository.publishGuide(fresh, emptyMap())
        assertEquals(dayB, CalendarRepository.airing.value.dayMs)
        assertTrue(CalendarRepository.airing.value.entries.isEmpty())
        assertFalse(CalendarRepository.airing.value.loading)
        assertTrue(CalendarRepository.beginAiring(dayB, false) != null)
    }

    @Test fun anOldEntryCallbackCannotRemoveACopiedAiringChoiceFromAnotherProfile() {
        val choice = CalendarFollow(CalendarFollow.airingId(channel.key, program.startMs), "airing", "Movie", channelKey = channel.key,
            startMs = program.startMs, stopMs = program.stopMs)
        preferences.editCalendarFollows { CalendarFollows.merge("[]", listOf(choice)) }
        follows.value = CalendarFollows.decode(preferences.calendarFollowsNow())
        val oldEntry = CalendarAirings.entries(listOf(choice), now).single()
        val before = preferences.calendarFollowsNow()
        profile.value = 2
        assertFalse(CalendarRepository.toggleFollow(oldEntry, expectedProfile = 1))
        CalendarRepository.hide(oldEntry, expectedProfile = 1)
        assertEquals(before, preferences.calendarFollowsNow())
        assertEquals("", preferences.calendarHiddenShowsNow())
    }

    @Test fun aQueuedTouchCannotSaveForAChangedProfileGuideGenerationOrProvider() {
        val title = CalendarLiveTitle(null, "Movie", false)
        compose.setContent { NuvioTheme { CalendarLiveBellChip(CalendarLiveBellUi(false, true) {
            CalendarLiveBells.toggle(title, program, channel, profile = 1, generation = 1)
        }) } }
        compose.runOnIdle { profile.value = 2 }
        compose.onNodeWithText("Put this airing on Calendar").performClick()
        compose.runOnIdle { profile.value = 1; generation.value = 2 }
        compose.onNodeWithText("Put this airing on Calendar").performClick()
        compose.runOnIdle { generation.value = 1; providers.value = listOf(provider.copy(enabled = false)) }
        compose.onNodeWithText("Put this airing on Calendar").performClick()
        compose.runOnIdle { assertTrue(CalendarFollows.decode(preferences.calendarFollowsNow()).isEmpty()) }
    }

    @Test fun generatedPastLockedAndReplacedProgramsDoNotExposeAMovieBellOrStartMetadata() {
        val shown = mutableStateOf(program.copy(eventScheduleEstimatedEnd = true))
        val source = resolver()
        compose.setContent { NuvioTheme { rememberCalendarLiveBell(shown.value, channel, resolver = source)?.let { CalendarLiveBellChip(it) } } }
        compose.onNodeWithText("Put this airing on Calendar").assertDoesNotExist()
        compose.runOnIdle { shown.value = program.copy(startMs = now - 7_200_000, stopMs = now - 1) }
        compose.onNodeWithText("Put this airing on Calendar").assertDoesNotExist()
        compose.runOnIdle {
            settings.value = settings.value.copy(parentalPin = "1234")
            user.value = user.value.copy(lockedGroups = setOf(channel.groupId))
            shown.value = program
        }
        compose.onNodeWithText("Put this airing on Calendar").assertDoesNotExist()
        compose.runOnIdle {
            user.value = user.value.copy(lockedGroups = emptySet())
            currentProgram.set(program.copy(title = "A different listing"))
            generation.value = 2
        }
        compose.waitForIdle()
        compose.onNodeWithText("Put this airing on Calendar").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, lookups.get()); assertFalse(follows.value.any { it.isAiring }) }
    }
}
