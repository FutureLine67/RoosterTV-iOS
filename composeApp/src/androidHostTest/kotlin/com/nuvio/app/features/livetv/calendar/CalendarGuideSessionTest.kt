package com.nuvio.app.features.livetv.calendar

import android.app.Application
import com.nuvio.app.features.livetv.data.CivilTime
import com.nuvio.app.features.livetv.data.EpgStore
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.model.PlaylistSource
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarGuideSessionTest {
    private val minute = 60_000L
    private val listed = CivilTime.toEpochMs(2026, 11, 15, 20, 0, 0, "America/New_York")
    private val plain = CivilTime.toEpochMs(2026, 11, 15, 20, 0, 0, "America/Los_Angeles")
    private lateinit var previousZone: TimeZone
    private fun channel(id: String) = LiveChannel(id, "provider", "Provider", "ABC $id HD", null, null, null,
        "group", "Group", 1, "https://fixture.invalid/$id.ts")
    private val entry get() = CalendarEntry("entry", CalendarKind.EPISODE, "ttshow", "series", "The show", null, null,
        season = 1, episode = 2, episodeTitle = "A new beginning", airMs = plain, listedAirMs = listed, plainAirMs = plain,
        dayMs = plain, network = "ABC", reasons = setOf(CalendarReason.BELL))
    private fun access(offset: Int = 0) = CalendarGuideAccess(1, offset, emptySet(), emptySet(), emptySet(), emptySet(), emptySet(),
        "", false, emptySet(), listOf(PlaylistSource("provider", "Provider", "https://fixture.invalid")))
    private fun request(entries: List<CalendarEntry> = listOf(entry), channels: List<LiveChannel> = listOf(channel("East"), channel("West")),
        picks: Map<String, String> = emptyMap(), offset: Int = 0) = CalendarGuideRequest(CalendarGuideSources(1, 1, entries), access(offset), 1, channels, picks)

    @Before fun setup() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        mockkObject(EpgStore, LiveTvClock)
        every { LiveTvClock.nowMs() } returns listed - 30 * minute
        every { EpgStore.channelRange(any(), any(), any()) } returns emptyList()
    }
    @After fun cleanup() { unmockkObject(EpgStore, LiveTvClock); TimeZone.setDefault(previousZone) }

    @Test fun rawWindowFindsBothFeedsOnceForCalendarAndAiringTodayAndKeepsGuideOffsetOwnership() = runBlocking {
        val shift = 30 * minute
        val east = EpgProgram(listed - shift, listed + 30 * minute - shift, "The show", episode = "s1e2")
        val west = EpgProgram(plain - shift, plain + 30 * minute - shift, "NEW The show", episode = "s1e2")
        val rerun = west.copy(title = "The show", episode = "s0e9")
        val rows = listOf("East" to east, "West" to west, "Old" to rerun)
        every { EpgStore.findByWords(listed - 80 * minute - shift, listed + 205 * minute - shift,
            any(), listOf("The show"), false, 3_000) } returns rows
        every { EpgStore.program(any(), any()) } answers {
            rows.firstOrNull { it.first == firstArg<String>() && it.second.startMs == secondArg<Long>() }?.second
        }
        val source = request(listOf(entry), listOf(channel("East"), channel("West"), channel("Old")), offset = 30)
            .let { it.copy(source = it.source.copy(airing = listOf(entry.copy(key = "today")))) }
        val found = CalendarGuide.find(source)
        assertEquals(listOf("West", "East"), found["entry"].orEmpty().map { it.channelKey })
        assertEquals(found["entry"], found["today"])
        assertEquals(plain - shift, found["entry"]!!.first().guideStartMs)
        assertEquals(plain, found["entry"]!!.first().startMs)
        verify(exactly = 1) { EpgStore.findByWords(any(), any(), any(), any(), false, 3_000) }
        val picked = CalendarGuide.find(source.copy(picks = mapOf("show|ttshow" to "East")))
        assertEquals("East", picked["entry"]!!.first().channelKey)
        assertTrue(picked["entry"]!!.first().mine)
        assertEquals(listed, CalendarGuide.project(listOf(entry), picked).single().airMs)
    }

    @Test fun manualChannelFallbackUsesExpectedLocalTimeAndMissingMovieChannelsHaveNoActionHit() = runBlocking {
        every { EpgStore.findByWords(any(), any(), any(), any(), any(), any()) } returns emptyList()
        val missing = CalendarAirings.entries(listOf(CalendarFollow(CalendarFollow.airingId("removed", listed), "airing", "Movie",
            channelKey = "removed", startMs = listed, stopMs = listed + 2 * 3_600_000)), listed - minute).single()
        val found = CalendarGuide.find(request(listOf(entry, missing), picks = mapOf("show|ttshow" to "West")))
        assertEquals(plain, found[entry.key]!!.single().startMs)
        assertTrue(found[entry.key]!!.single().mine)
        assertFalse(missing.key in found)
    }

    @Test fun channelPolicyRejectsHiddenLockedAndDisabledProvidersBeforeMatching() {
        val channel = channel("East")
        val allowed = access()
        assertTrue(allowed.allows(channel))
        assertFalse(allowed.copy(hiddenChannels = setOf(channel.key)).allows(channel))
        assertFalse(allowed.copy(hiddenGroups = setOf(channel.groupId)).allows(channel))
        assertFalse(allowed.copy(hiddenPlaylists = setOf(channel.sourceId)).allows(channel))
        assertFalse(allowed.copy(providers = allowed.providers.map { it.copy(enabled = false) }).allows(channel))
        val locked = allowed.copy(parentalPin = "1234", lockedGroups = setOf(channel.groupId))
        assertFalse(locked.allows(channel))
        assertTrue(locked.copy(unlocked = setOf(channel.groupId)).allows(channel))
    }

    @Test fun scheduleClockSurvivesRealSourceCacheRoundTripAndOldCachesRemainReadable() {
        val parse = CalendarSources.javaClass.getDeclaredMethod("parseShow", JsonObject::class.java).apply { isAccessible = true }
        val show = parse.invoke(CalendarSources, Json.parseToJsonElement("""{"id":1,"name":"Show","schedule":{"time":"20:00"}}""") as JsonObject) as CalendarSources.Show
        assertEquals("20:00", show.airTime)
        val write = CalendarSources.javaClass.getDeclaredMethod("showDataJson", CalendarSources.ShowData::class.java).apply { isAccessible = true }
        val read = CalendarSources.javaClass.getDeclaredMethod("parseShowData", JsonObject::class.java).apply { isAccessible = true }
        val cached = write.invoke(CalendarSources, CalendarSources.ShowData(show, emptyList(), 1L)) as JsonObject
        assertEquals("20:00", (read.invoke(CalendarSources, cached) as CalendarSources.ShowData).show.airTime)
        val old = Json.parseToJsonElement("""{"show":{"id":1,"name":"Show"},"episodes":[]}""") as JsonObject
        assertNull((read.invoke(CalendarSources, old) as CalendarSources.ShowData).show.airTime)
    }

    @Test fun guideWorkRequiresAConsumerPausesForPlaybackAndStopsAtTheLastRelease() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val requests = MutableStateFlow(request())
        val playback = MutableStateFlow(1)
        var queries = 0
        val published = ArrayList<CalendarGuideRequest>()
        val work = CalendarVisibleGuideWork(scope, { requests }, playback, { queries++; emptyMap() },
            { it == requests.value }, { r, _ -> published += r }, debounceMs = 0)
        try {
            runCurrent(); assertEquals(0, queries)
            val first = work.acquire(); val second = work.acquire()
            runCurrent(); assertEquals(0, queries)
            playback.value = 0; runCurrent(); assertEquals(1, queries)
            first.close(); requests.value = requests.value.copy(guideGeneration = 2)
            runCurrent(); assertEquals(2, queries)
            playback.value = 1; requests.value = requests.value.copy(guideGeneration = 3)
            runCurrent(); assertEquals(2, queries)
            playback.value = 0; runCurrent(); assertEquals(3, queries)
            second.close(); second.close()
            requests.value = requests.value.copy(guideGeneration = 4)
            runCurrent(); assertEquals(3, queries)
            assertEquals(listOf(1, 2, 3), published.map { it.guideGeneration })
        } finally { scope.cancel() }
    }

    @Test fun changedProfileCancelsOldPassAndNeverPublishesItsLateResult() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val requests = MutableStateFlow(request())
        val playback = MutableStateFlow(0)
        val oldStarted = CompletableDeferred<Unit>(); var cancelled = false
        val published = ArrayList<Int>()
        val work = CalendarVisibleGuideWork(scope, { requests }, playback, { request ->
            if (request.access.profile == 1) {
                oldStarted.complete(Unit)
                try { awaitCancellation() } finally { cancelled = true }
            }
            emptyMap()
        }, { it == requests.value }, { r, _ -> published += r.access.profile }, debounceMs = 0)
        val lease = work.acquire()
        try {
            runCurrent(); oldStarted.await()
            requests.value = requests.value.copy(source = requests.value.source.copy(profile = 2), access = access().copy(profile = 2))
            runCurrent()
            assertTrue(cancelled)
            assertEquals(listOf(2), published)
        } finally { lease.close(); scope.cancel() }
    }
}
