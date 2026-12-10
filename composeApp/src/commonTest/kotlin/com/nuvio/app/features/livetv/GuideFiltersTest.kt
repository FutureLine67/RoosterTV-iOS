package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.data.M3uParser
import com.nuvio.app.features.livetv.data.SavedChannels
import com.nuvio.app.features.livetv.model.EpgProgram
import com.nuvio.app.features.livetv.model.GuideCoverage
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.guideChannelLanguages
import com.nuvio.app.features.livetv.model.guideCoverage
import kotlin.test.Test
import kotlin.test.assertEquals
import com.nuvio.app.features.livetv.model.isGuidePlaceholder
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuideFiltersTest {
    private val event = LiveChannel(
        key = "slot", sourceId = "provider", sourceName = "Provider",
        name = "US (ESPN+ 023) | En Español_RCD Mallorca vs. Castellón",
        tvgId = "1949889", tvgName = "ESPN+ 023", logo = null, groupId = "us", group = "US | Events",
        number = 23, url = "https://example.test/live",
    )

    @Test
    fun declaredLanguagesWinAndCountryAloneSuppliesNoLanguage() {
        assertEquals(setOf("es"), guideChannelLanguages(event))
        assertEquals(setOf("en", "fr"), guideChannelLanguages(event.copy(guideLanguage = "eng,en-US;French")))
        assertEquals(emptySet(), guideChannelLanguages(event.copy(name = "US | ESPN 2")))
        assertEquals(emptySet(), guideChannelLanguages(event.copy(name = "US | ESPN 2", guideLanguage = "US")))
        assertEquals(emptySet(), guideChannelLanguages(event.copy(name = "English Football League: Swansea vs. Cardiff")))
        assertEquals(emptySet(), guideChannelLanguages(event.copy(name = "[PT] SPORT TV 1")))
        assertEquals(setOf("fr"), guideChannelLanguages(event.copy(name = "Canal 2 (Français)")))
        assertEquals(setOf("en"), guideChannelLanguages(event.copy(name = "UFC Fight Night: English (2026-12-05 10:00:00)")))
        assertEquals(setOf("pt"), guideChannelLanguages(event.copy(name = "Feed 2", group = "Sports | Portuguese")))
    }

    @Test
    fun m3uDeclarationSurvivesSavedChannelReadAndOriginalRowsStillLoad() {
        val entry = M3uParser.parse(
            "#EXTM3U\n#EXTINF:-1 tvg-language=\"eng\" audio-language=\"es,fr\",Channel\nhttps://example.test/1\n",
        ).entries.single()
        val stored = buildString {
            SavedChannels.write(mapOf(event.sourceId to "v"), emptyMap(), listOf(event.copy(guideLanguage = entry.guideLanguage))) { append(it) }
        }
        val cached = requireNotNull(SavedChannels.read(stored.lineSequence())).channels.single()
        assertEquals(setOf("es", "fr"), guideChannelLanguages(cached))
        val old = stored.lineSequence().map { if (it.startsWith("C\t")) it.substringBeforeLast('\t') else it }
        assertNull(requireNotNull(SavedChannels.read(old)).channels.single().guideLanguage)
    }

    @Test
    fun guideCoverageUsesWindowAndPreservesRealShows() {
        val hour = 60 * 60 * 1000L
        val from = 12 * hour
        val to = from + 24 * hour
        val block = EpgProgram(from, to, "Schedule unavailable!")
        val repeatedChannel = block.copy(title = "ESPN+ 023")
        val shortChannelTitle = repeatedChannel.copy(stopMs = from + hour)
        val longRealShow = repeatedChannel.copy(description = "A live programme with interviews")
        assertEquals(GuideCoverage.MISSING, guideCoverage(event, listOf(block.copy(startMs = 0, stopMs = from)), from, to))
        assertEquals(GuideCoverage.PLACEHOLDER, guideCoverage(event, listOf(block, repeatedChannel), from, to))
        assertEquals(GuideCoverage.PLACEHOLDER, guideCoverage(event, listOf(block, shortChannelTitle), from, to))
        assertFalse(isGuidePlaceholder(shortChannelTitle, event))
        assertTrue(isGuidePlaceholder(repeatedChannel, event))
        assertEquals(GuideCoverage.LISTINGS, guideCoverage(event, listOf(longRealShow), from, to))
        val shortRealShow = shortChannelTitle.copy(episode = "S1E5")
        assertEquals(GuideCoverage.LISTINGS, guideCoverage(event, listOf(shortRealShow), from, to))
        assertEquals(GuideCoverage.LISTINGS, guideCoverage(event, listOf(block.copy(title = "Programming Today")), from, to))
    }
}
