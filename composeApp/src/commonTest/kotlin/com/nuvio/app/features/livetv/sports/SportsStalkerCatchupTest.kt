package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.model.CatchupInfo
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.stalker.StalkerContentKind
import com.nuvio.stalker.StalkerStreamRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SportsStalkerCatchupTest {
    private val now = 1_800_000_000_000L
    private val sourceIdentity = "test-portal-identity"
    private val channel = LiveChannel("channel", "portal", "Portal", "Sports", null, null, null,
        "portal:sports", "Sports", 1, "stalker:opaque", catchup = CatchupInfo("stalker", null, 7),
        stalker = StalkerStreamRef(StalkerContentKind.LIVE, "channel", "ffmpeg opaque", sourceIdentity = sourceIdentity))
    private val program = EpgProgram(now - 90 * 60_000L, now + 60 * 60_000L, "Portugal Sprint Race",
        stalkerProgramId = "archive-123", stalkerArchiveAvailable = true, stalkerSourceIdentity = sourceIdentity)

    private fun event(program: EpgProgram? = this.program) = SportsEvent(
        "guide:race", "motogp", now - 90 * 60_000L, true, GameState.LIVE, "Portugal Sprint Race", null, null, null, null,
        source = EventSource.GUIDE, guideHits = listOfNotNull(program?.let { channel.key to it }))

    private fun match(program: EpgProgram, channel: LiveChannel = this.channel): ChannelMatch {
        val event = event(program)
        return SportsMatcher(GuideSearch.InMemory(emptyMap())).match(SportsMatcher.Input(
            listOf(event), listOf(channel), emptyMap(), 0L, SportsSettings(), now, readGuide = false,
        )).matches.getValue(event.id).single()
    }

    @Test
    fun sportsOffersStalkerReplayOnlyForAPlayableArchiveProgram() {
        val valid = match(program)
        assertTrue(valid.catchup)
        assertEquals(program, valid.program)
        for (invalid in listOf(
            program.copy(stalkerArchiveAvailable = false),
            program.copy(stalkerProgramId = null),
            program.copy(stalkerProgramId = " "),
            program.copy(stalkerSourceIdentity = null),
            program.copy(stalkerSourceIdentity = "different-portal"),
            program.copy(eventScheduleEstimatedEnd = true),
            program.copy(startMs = now - 10 * 60_000L),
        )) {
            assertFalse(match(invalid).catchup, invalid.toString())
        }
    }

    @Test
    fun manualChannelPickWithoutArchiveProgramDoesNotAdvertiseStalkerReplay() {
        val event = event(null)
        val settings = SportsSettings(eventChannels = mapOf(event.id to "${channel.key}|${event.startMs}"))
        val picked = SportsMatcher(GuideSearch.InMemory(emptyMap())).match(SportsMatcher.Input(
            listOf(event), listOf(channel), emptyMap(), 0L, settings, now, readGuide = false,
        )).matches.getValue(event.id).single()
        assertFalse(picked.catchup)
        assertEquals(200, picked.score)
    }

    @Test
    fun ordinaryPlaylistCatchupKeepsItsExistingAvailabilityRules() {
        val ordinary = channel.copy(stalker = null, url = "https://example.invalid/live/u/p/1.ts", catchup = CatchupInfo("xtream", null, 7))
        assertTrue(match(program.copy(stalkerArchiveAvailable = false, stalkerProgramId = null), ordinary).catchup)
        assertFalse(match(program, ordinary.copy(catchup = null)).catchup)
    }
}
