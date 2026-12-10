package com.nuvio.app.features.livetv.calendar

import com.nuvio.app.features.livetv.data.CivilTime
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.sports.SportsDates
import kotlinx.serialization.json.*
import kotlin.test.*

class CalendarTimeAndFollowTest {
    private fun stamp(month: Int = 11, day: Int = 15, hour: Int = 20, zone: String = "America/New_York") =
        CivilTime.toEpochMs(2026, month, day, hour, 0, 0, zone)

    @Test fun easternScheduleKeepsTheLocalClockAcrossWinterSummerAndDstBoundaries() {
        for ((month, day) in listOf(1 to 15, 7 to 15, 3 to 8, 11 to 1)) {
            val listed = stamp(month, day)
            assertEquals(stamp(month, day, 20, "America/Los_Angeles"), CalendarAirTimes.local(listed, "America/New_York", "20:00", false, "America/Los_Angeles"))
            assertEquals(stamp(month, day, 19, "America/Denver"), CalendarAirTimes.local(listed, "America/New_York", "20:00", false, "America/Denver"))
            assertEquals(listed, CalendarAirTimes.local(listed, "America/New_York", "20:00", false, "America/Chicago"))
            assertEquals(listed, CalendarAirTimes.local(listed, "America/New_York", "20:00", false, "America/New_York"))
        }
    }

    @Test fun scheduleClockFallbackRequiresAnExactEasternClockAndNeverMovesStreamingOrDayOnlyRows() {
        val listed = stamp()
        val local = stamp(hour = 20, zone = "America/Los_Angeles")
        assertEquals(local, CalendarAirTimes.local(listed, null, "20:00", false, "America/Los_Angeles"))
        for (clock in listOf(null, "21:00", "not a time", "99:99"))
            assertEquals(listed, CalendarAirTimes.local(listed, null, clock, false, "America/Los_Angeles"))
        assertEquals(listed, CalendarAirTimes.local(listed, "America/Los_Angeles", "20:00", false, "America/Los_Angeles"))
        assertEquals(listed, CalendarAirTimes.local(listed, "Invalid/Zone", "20:00", false, "America/Los_Angeles"))
        assertEquals(listed, CalendarAirTimes.local(listed, null, "20:00", true, "America/Los_Angeles"))
        assertNull(CalendarAirTimes.local(null, null, "20:00", false, "America/Los_Angeles"))
    }

    @Test fun selectedGuideTimeChangesHomeReleaseAndRemovingTheHitRestoresPlainTimeWithoutMovingTheSource() {
        val listed = stamp()
        val plain = stamp(hour = 20, zone = "America/Los_Angeles")
        val source = CalendarEntry("episode", CalendarKind.EPISODE, "tt123", "series", "The show", null, null,
            season = 1, episode = 2, airMs = plain, listedAirMs = listed, plainAirMs = plain,
            dayMs = SportsDates.dayOf(plain), reasons = setOf(CalendarReason.BELL))
        val hit = CalendarGuideHit("east", "East", null, EpgProgram(listed, listed + 3_600_000, "The show"), mine = true)
        val projected = CalendarGuide.project(listOf(source), mapOf(source.key to listOf(hit))).single()
        assertEquals(listed, projected.airMs)
        assertEquals(listed, projected.sourceAirMs)
        assertEquals(plain, projected.noGuideAirMs)
        assertEquals(plain, source.airMs)
        val home = CalendarHomeFeed.items(listOf(projected), listed + 60_000, true, true, emptySet(), emptySet()).single()
        assertTrue(home.isReleaseAlert)
        val restored = CalendarGuide.project(listOf(projected), emptyMap()).single()
        assertEquals(plain, restored.airMs)
        assertEquals(listed, restored.sourceAirMs)
        assertEquals(SportsDates.dayOf(plain), restored.dayMs)
        assertFalse(CalendarHomeFeed.items(listOf(restored), listed + 60_000, true, true, emptySet(), emptySet()).single().isReleaseAlert)
    }

    private fun airing(channel: String, start: Long) = CalendarFollow(CalendarFollow.airingId(channel, start), "airing", "Movie",
        imdbId = "ttmovie", channelKey = channel, channelName = channel, startMs = start, stopMs = start + 7_200_000)

    @Test fun exactAiringToggleLeavesAnotherShowingAndReleaseFollowIndependent() {
        val first = airing("one", stamp())
        val second = airing("two", stamp() + 3_600_000)
        val release = CalendarFollow("ttmovie", "movie", "Movie", imdbId = "ttmovie")
        var raw = CalendarFollows.merge("[]", listOf(first, second, release))
        raw = CalendarFollows.toggle(raw, first)
        assertEquals(setOf(second.id, release.id), CalendarFollows.decode(raw).map { it.id }.toSet())
        raw = CalendarFollows.toggle(raw, first)
        assertEquals(setOf(first.id, second.id, release.id), CalendarFollows.decode(raw).map { it.id }.toSet())
    }

    @Test fun opaqueFutureAndMalformedEntriesAndExtraMetadataSurviveUnrelatedEdits() {
        val raw = """[{"id":"future","type":"future-kind","payload":{"secret":7}},
            {"id":"bad","type":"airing","ch":"x","start":5,"stop":3},
            {"id":"tt1","type":"series","name":"Show","future":{"color":"blue"}},17]"""
        val follow = airing("one", stamp())
        val changed = Json.parseToJsonElement(CalendarFollows.toggle(raw, follow)).jsonArray
        val original = Json.parseToJsonElement(raw).jsonArray
        assertEquals(original, JsonArray(changed.take(4)))
        assertEquals(setOf("tt1", follow.id), CalendarFollows.decode(changed.toString()).map { it.id }.toSet())
        assertEquals("{broken", CalendarFollows.toggle("{broken", follow))
        assertEquals(raw, CalendarFollows.toggle(raw, follow.copy(id = "wrong identity")))
    }

    @Test fun importedAiringProjectionCarriesExactMovieChoiceWithoutInventingAnAddonIdentity() {
        val follow = airing("a missing provider channel", stamp()).copy(imdbId = null)
        val entry = CalendarAirings.entries(CalendarFollows.decode(CalendarFollows.merge("[]", listOf(follow))), stamp() - 60_000).single()
        assertEquals(follow.id, entry.airingFollowId)
        assertEquals(follow.id, entry.contentId)
        assertEquals("movie", entry.type)
        assertEquals(CalendarKind.MOVIE, entry.kind)
        assertEquals(follow.startMs, entry.airMs)
        assertEquals(follow.stopMs, entry.airingStopMs)
        assertEquals(listOf(CalendarTag.ON_TV), entry.tags)
    }
}
