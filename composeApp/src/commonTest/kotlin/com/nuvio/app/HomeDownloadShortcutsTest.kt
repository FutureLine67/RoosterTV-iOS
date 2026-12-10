package com.nuvio.app

import com.nuvio.app.features.cloud.CloudLibraryContentType
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeDownloadShortcutsTest {
    private val episode = ContinueWatchingItem(
        parentMetaId = "show",
        parentMetaType = "series",
        videoId = "episode-21",
        title = "Show",
        subtitle = "",
        imageUrl = null,
        seasonNumber = 2,
        episodeNumber = 1,
        resumePositionMs = 0L,
        durationMs = 0L,
        progressFraction = 0f,
    )

    @Test
    fun downloadRequiresMovieOrIdentifiableEpisode() {
        assertTrue(episode.canDownloadFromContinueWatching())
        assertTrue(episode.copy(parentMetaType = "movie", seasonNumber = null, episodeNumber = null)
            .canDownloadFromContinueWatching())
        assertFalse(episode.copy(episodeNumber = null).canDownloadFromContinueWatching())
        assertFalse(episode.copy(videoId = "").canDownloadFromContinueWatching())
        assertFalse(episode.copy(parentMetaType = CloudLibraryContentType).canDownloadFromContinueWatching())
    }

    @Test
    fun shuffleAndFutureEpisodesDoNotOfferDownload() {
        assertFalse(episode.copy(shufflePlayback = true).canDownloadFromContinueWatching())
        assertFalse(episode.copy(isNextUp = true, released = "2999-01-01").canDownloadFromContinueWatching())
        assertTrue(episode.copy(isNextUp = true, released = "2020-01-01").canDownloadFromContinueWatching())
    }
}
