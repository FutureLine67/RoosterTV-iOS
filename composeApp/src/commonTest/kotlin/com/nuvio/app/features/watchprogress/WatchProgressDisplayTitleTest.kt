package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WatchProgressDisplayTitleTest {
    @Test
    fun displayTitleRejectsSeriesAndEpisodeIdsButKeepsRealTitles() {
        assertNull("tt9319668".watchProgressTitleOrNull("tt9319668", "tt9319668:1:2"))
        assertNull("tt9319668:1:1".watchProgressTitleOrNull("tt9319668", "tt9319668:1:2"))
        assertNull("native-episode-81".watchProgressTitleOrNull("tt9319668", "native-episode-81"))
        assertEquals("1899", " 1899 ".watchProgressTitleOrNull("tt9319668", "tt9319668:1:2"))
    }

    @Test
    fun metadataRestoresTitleWithoutChangingProgressIdentity() {
        val stored = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "tt9319668",
            parentMetaType = "series",
            videoId = "tt9319668:1:2",
            title = "tt9319668",
            lastPositionMs = 15_000,
            durationMs = 60_000,
            lastUpdatedEpochMs = 42,
        )
        val enriched = enrichWatchProgressEntry(stored, MetaDetails("tt9319668", "series", "1899"))
        assertEquals(stored.copy(title = "1899"), enriched)
    }
}
