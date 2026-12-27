package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class WatchProgressCatalogIdentityTest {
    private val imdb = episode("tt2193021", position = 1_897_646L, updated = 100)
    private val tmdb = episode("tmdb:1412", position = 4_420L, updated = 200, imdbAlias = "tt2193021")

    @Test
    fun recentAliasStartupDoesNotReplaceTheEstablishedResumePosition() {
        val rows = listOf(tmdb, imdb)
        val displayed = rows.continueWatchingEntries().single()
        assertEquals("tt2193021:5:9", displayed.videoId)
        assertEquals(1_897_646L, displayed.lastPositionMs)
        assertEquals(200L, displayed.lastUpdatedEpochMs)
        assertEquals(imdb.resolvedProgressKey(), displayed.resolvedProgressKey())
        assertEquals(1_897_646L, rows.resumeEntryForSeries("tmdb:1412")?.lastPositionMs)
        assertEquals(1_897_646L, rows.resolveCatalogProgressForVideo("tmdb:1412:5:9", "tmdb:1412", 5, 9)?.lastPositionMs)
    }

    @Test
    fun recentMeaningfulProgressWinsWithoutChoosingTheFurthestPosition() {
        val newer = tmdb.copy(lastPositionMs = 45_000L)
        val displayed = listOf(imdb, newer).continueWatchingEntries().single()
        assertEquals(45_000L, displayed.lastPositionMs)
        assertEquals("tt2193021:5:9", displayed.videoId)
        assertEquals(tmdb.resolvedProgressKey(), displayed.resolvedProgressKey())
    }

    @Test
    fun unrelatedEpisodesAndUnverifiedTitleNamesAreNotMerged() {
        val different = tmdb.copy(episodeNumber = 8, videoId = "tmdb:1412:5:8")
        assertEquals(2, listOf(imdb, different).coalesceCatalogProgress().size)
        assertEquals(2, listOf(imdb, tmdb.copy(catalogImdbId = null)).coalesceCatalogProgress().size)
    }

    @Test
    fun futurePlaybackReusesTheExistingAliasesServerRow() {
        val saved = tmdb.copy(progressKey = "opaque-server-key")
        val update = listOf(saved).resolveIdentityForUpsert(imdb)
        assertEquals("opaque-server-key", update.resolvedProgressKey())
        assertEquals(saved.parentMetaId, update.parentMetaId)
        assertEquals(saved.videoId, update.videoId)
        assertEquals(imdb.lastPositionMs, update.lastPositionMs)
        assertNotNull(update.catalogImdbId)
        assertEquals(
            setOf(imdb.resolvedProgressKey(), saved.resolvedProgressKey()),
            listOf(imdb, saved).entriesForCatalogVideoRemoval(listOf(imdb.videoId), imdb.parentMetaId)
                .mapTo(mutableSetOf()) { it.resolvedProgressKey() },
        )
    }

    private fun episode(id: String, position: Long, updated: Long, imdbAlias: String? = null) = WatchProgressEntry(
        contentType = "series",
        parentMetaType = "series",
        parentMetaId = id,
        videoId = "$id:5:9",
        title = "Arrow",
        seasonNumber = 5,
        episodeNumber = 9,
        lastPositionMs = position,
        durationMs = 2_542_016L,
        lastUpdatedEpochMs = updated,
        catalogImdbId = imdbAlias,
    )
}
