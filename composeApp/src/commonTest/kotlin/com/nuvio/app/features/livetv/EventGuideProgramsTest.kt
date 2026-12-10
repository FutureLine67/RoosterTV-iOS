package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.CivilTime
import com.nuvio.app.features.livetv.model.CatchupInfo
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.player.LiveTvCatchup
import com.nuvio.app.features.livetv.sports.ChannelMatch
import com.nuvio.app.features.livetv.sports.GameState
import com.nuvio.app.features.livetv.sports.Side
import com.nuvio.app.features.livetv.sports.SportsEvent
import com.nuvio.app.features.livetv.sports.TeamInfo
import com.nuvio.app.features.livetv.ui.EventGuidePrograms
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventGuideProgramsTest {
    private val now = CivilTime.toEpochMs(2026, 11, 29, 18, 30, 0, "America/New_York")
    private val start = now + 30 * 60_000
    private val slot = LiveChannel(
        key = "slot", sourceId = "provider", sourceName = "Provider",
        name = "US (ESPN+ 177) | Washington vs. Indiana Nov 29 7:00PM ET (2026-11-29 19:01:05)",
        tvgId = "177", tvgName = "ESPN+ 177", logo = null, groupId = "events", group = "Events",
        number = 177, url = "https://example.test/live",
        catchup = CatchupInfo("default", null, 1),
    )

    private fun derive(channel: LiveChannel, assigned: Set<String> = emptySet(), time: Long = now): EpgProgram? =
        EventGuidePrograms.forGuide(listOf(channel), emptyList(), emptyMap(), assigned, time)[channel.key]

    @Test fun readableZonedStartWinsOverProviderSortTimestamp() {
        val decoded = requireNotNull(derive(slot))
        assertEquals(start, decoded.startMs)
        assertEquals("Washington vs. Indiana", decoded.title)
        assertEquals(true, decoded.eventScheduleEstimatedEnd)
        assertFalse(LiveTvCatchup.isReplayable(slot, decoded, start + 60_000))
    }

    @Test fun weekdayFirstPpvSlotsUseTheirNamedEventAndEasternStart() {
        val liveName = "LIVE | #16 NORTHEASTERN VS. #5 DARTMOUTH | Sun 29 Nov 14:00 EST (US) | 8K EXCLUSIVE | US: ESPN+ PPV 49"
        val liveStart = CivilTime.toEpochMs(2026, 11, 29, 19, 0, 0, "UTC")
        val live = requireNotNull(derive(slot.copy(name = liveName), time = liveStart + 30 * 60_000))
        assertEquals(liveStart, live.startMs)
        assertEquals("#16 NORTHEASTERN VS. #5 DARTMOUTH", live.title)
        assertEquals(true, live.eventScheduleEstimatedEnd)

        val nextName = "NEXT | WILLIAM & MARY VS. JAMES MADISON | Sun 29 Nov 16:00 EST (US) | 8K EXCLUSIVE | US: ESPN+ PPV 90"
        val next = requireNotNull(derive(slot.copy(name = nextName), time = liveStart + 30 * 60_000))
        assertEquals(CivilTime.toEpochMs(2026, 11, 29, 21, 0, 0, "UTC"), next.startMs)
        assertEquals("WILLIAM & MARY VS. JAMES MADISON", next.title)
    }

    @Test fun weekdayFirstPpvSlotsRejectConflictingDateOrTimezoneAndInactiveSlots() {
        val ppv = slot.copy(name = "LIVE | WASHINGTON VS. INDIANA | Sun 29 Nov 18:00 EST (US) | 8K EXCLUSIVE | US: ESPN+ PPV 95")
        assertNull(derive(ppv.copy(name = ppv.name.replace("Sun", "Mon"))))
        assertNull(derive(ppv.copy(name = ppv.name.replace("29 Nov", "31 Nov"))))
        assertNull(derive(ppv.copy(name = ppv.name.replace("EST", "EDT"))))
        assertNull(derive(ppv.copy(name = ppv.name.replace("EST", "CST"))))
        assertNull(derive(ppv.copy(name = ppv.name.replace("LIVE", "ENDED"))))
        assertNull(derive(ppv.copy(name = ppv.name.replace("WASHINGTON VS. INDIANA", "NO EVENT STREAMING"))))
    }

    @Test fun unnamedUnzonedExpiredAndManuallyAssignedChannelsStayUnfilled() {
        assertNull(derive(slot.copy(name = "US (ESPN+ 177) | No event streaming")))
        assertNull(derive(slot.copy(name = slot.name.replace(" ET", ""))))
        assertNull(derive(slot.copy(name = slot.name.replace("2026-11-29", "2098-12-31"))))
        assertNull(derive(slot, time = start + 3 * 3_600_000))
        assertNull(derive(slot, assigned = setOf(slot.key)))
        assertNull(derive(slot.copy(name = "ESPN HD · " + slot.name)))
    }

    @Test fun matchedFixtureNeedsAnUnchangedSlotAndAnUnambiguousTime() {
        val named = slot.copy(name = "NFL 12 - Washington at Indiana")
        val away = Side(TeamInfo("nfl", "a", "Washington", "Washington", "WAS", null, null, null, null), null, null, false, false)
        val home = Side(TeamInfo("nfl", "b", "Indiana", "Indiana", "IND", null, null, null, null), null, null, false, true)
        val fixture = SportsEvent(
            "first", "nfl", start, true, GameState.PRE, "Washington at Indiana",
            null, null, away, home, endMs = start + 3 * 3_600_000,
        )
        val match = ChannelMatch(named, 95, "Channel name", null, null, false)
        val first = mapOf(fixture.id to listOf(match))
        val fresh = mapOf(named.sourceId to now)
        val result = EventGuidePrograms.forGuide(listOf(named), listOf(fixture), first, emptySet(), now, fresh)
        assertEquals(false, result[named.key]?.eventScheduleEstimatedEnd)
        assertEquals(fixture.endMs, result[named.key]?.stopMs)
        assertTrue(EventGuidePrograms.forGuide(
            listOf(named.copy(name = "NFL 12 - Philadelphia at Dallas")), listOf(fixture), first, emptySet(), now, fresh,
        ).isEmpty())
        assertTrue(EventGuidePrograms.forGuide(
            listOf(named), listOf(fixture), first, emptySet(), now, mapOf(named.sourceId to now - 13 * 3_600_000),
        ).isEmpty())
        val second = fixture.copy(id = "second", startMs = fixture.startMs + 5 * 3_600_000)
        assertTrue(EventGuidePrograms.forGuide(
            listOf(named), listOf(fixture, second), first + (second.id to listOf(match)), emptySet(), now, fresh,
        ).isEmpty())
        assertTrue(EventGuidePrograms.forGuide(
            listOf(named), listOf(fixture.copy(hasTime = false)), first, emptySet(), now, fresh,
        ).isEmpty())
    }

    @Test fun providerListingsWinAndPlaceholdersGiveWay() {
        val generated = requireNotNull(derive(slot))
        val provider = EpgProgram(start, start + 3_600_000, "NCAA Men's Soccer")
        assertEquals(listOf(provider), EventGuidePrograms.merge(slot, listOf(provider), generated))
        val briefChannelLabel = provider.copy(title = "ESPN+ 177")
        assertEquals(listOf(briefChannelLabel), EventGuidePrograms.merge(slot, listOf(briefChannelLabel), generated))
        val placeholder = EpgProgram(start - 3_600_000, start + 6 * 3_600_000, "Schedule unavailable")
        assertEquals(listOf(generated), EventGuidePrograms.merge(slot, listOf(placeholder), generated))
        assertTrue(EventGuidePrograms.merge(slot, emptyList(), null).isEmpty())
    }
}
