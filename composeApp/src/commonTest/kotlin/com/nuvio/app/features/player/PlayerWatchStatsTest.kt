package com.nuvio.app.features.player

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.watchstats.WatchActivityKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerWatchStatsTest {
    @Test
    fun requiresActualPlayingFromTheActiveSource() {
        val key = PlaybackKey("source-a", "video", null, null)
        val playing = PlayerPlaybackSnapshot(isLoading = false, isPlaying = true, durationMs = 240_000L)

        assertTrue(watchStatsSnapshotIsPlaying(playing, key, key, hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing, null, key, hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing, key, key.copy(sourceIdentity = "backup"), hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing, key, key, hasError = true, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(isPlaying = false), key, key, hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(isLoading = true), key, key, hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(isOpening = true), key, key, hasError = false, live = false))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(isEnded = true), key, key, hasError = false, live = false))
    }

    @Test
    fun excludesShortVodPlaceholdersButAcceptsLivePlaybackWithoutDuration() {
        val key = PlaybackKey("source", "video", null, null)
        val playing = PlayerPlaybackSnapshot(isLoading = false, isPlaying = true)

        assertTrue(watchStatsSnapshotIsPlaying(playing, key, key, hasError = false, live = true))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(durationMs = 50_000L), key, key, hasError = false, live = false))
        assertTrue(watchStatsSnapshotIsPlaying(playing.copy(durationMs = 50_000L), key, key, hasError = false, live = false, downloaded = true))
        assertFalse(watchStatsSnapshotIsPlaying(playing.copy(isEnded = true), key, key, hasError = false, live = false, downloaded = true))
    }

    @Test
    fun downloadedIptvEpisodeCanCountWithoutACatalogLookup() {
        val item = DownloadItem(
            id = "local-episode",
            contentType = "series", parentMetaType = "series",
            parentMetaId = "tt9319668", videoId = "tt9319668:1:1",
            seasonNumber = 1, episodeNumber = 1, title = "Shared series",
            streamTitle = "Episode", providerName = "Playlist", providerAddonId = "livetv-ondemand",
            sourceUrl = "https://example.test/episode.mp4", localFileUri = "file:///episode.mp4",
            fileName = "episode.mp4", status = DownloadStatus.Completed,
            createdAtEpochMs = 0, updatedAtEpochMs = 0, vodCategory = "series:playlist:group",
        )
        val user = LiveUserState()
        val settings = LiveTvSettings(parentalPin = "1234")

        assertTrue(downloadWatchStatsAllowed(item, user, settings))
        assertFalse(downloadWatchStatsAllowed(item.copy(vodAdult = true), user, settings))
        assertFalse(downloadWatchStatsAllowed(item, user.copy(hiddenPlaylists = setOf("playlist")), settings))
        assertFalse(downloadWatchStatsAllowed(item, user.copy(lockedGroups = setOf("vod:series:playlist:group")), settings))
    }

    @Test
    fun vodIdentitySurvivesSourceRetriesAndChangesForTheNextEpisode() {
        val genres = listOf("Drama", "History")
        val first = assertNotNull(playerVodWatchActivity(1, "series", "show", "Show", "episode-one", 1, 1, genres))
        val retry = assertNotNull(playerVodWatchActivity(1, "tv", "show", "Show", "alternate-video-id", 1, 1, genres))
        val next = assertNotNull(playerVodWatchActivity(1, "series", "show", "Show", "episode-two", 1, 2, genres))

        assertEquals(WatchActivityKind.EPISODE, first.kind)
        assertEquals(first.key, retry.key)
        assertNotEquals(first.key, next.key)
        assertEquals(genres, next.genres)
        assertEquals(WatchActivityKind.MOVIE, playerVodWatchActivity(1, "movie", "movie", "Movie", null, null, null, emptyList())?.kind)
        assertNull(playerVodWatchActivity(1, "livetv", "channel", "Channel", "channel", null, null, emptyList()))
        assertNull(playerVodWatchActivity(1, "series", "show", "Show", "show", null, null, emptyList()))
    }

    @Test
    fun playlistIdentityKeepsProviderItemSeparatorsAndStripsTheEpisodeCoordinates() {
        val uid = "series:playlist:source:item"
        assertEquals(uid, playlistWatchStatsUid(null, "livetv-ondemand:$uid:2:5", 2, 5))
        assertEquals(uid, playlistWatchStatsUid(uid, "unrelated-addon-episode", 2, 5))
        assertEquals("movie:playlist:item", playlistWatchStatsUid(null, "livetv-ondemand:movie:playlist:item", null, null))
        assertNull(playlistWatchStatsUid(null, "unrelated-addon-episode", 2, 5))
    }

    @Test
    fun adultHiddenAndPinProtectedChannelsNeverBecomeAnalyticsRows() {
        val channel = LiveChannel("channel", "playlist", "Playlist", "News", null, null, null,
            "group", "HD", 1, "https://example.test/stream")
        val settings = LiveTvSettings(parentalPin = "1234")
        val user = LiveUserState(channelNames = mapOf(channel.key to "Local News"))

        val visible = assertNotNull(liveWatchStatsActivity(2, channel, user, settings))
        assertEquals(WatchActivityKind.LIVE, visible.kind)
        assertEquals(channel.key, visible.key)
        assertEquals("Local News", visible.label)
        assertEquals(2, visible.profileId)
        assertNull(liveWatchStatsActivity(2, channel.copy(group = "XXX"), user, settings))
        assertNull(liveWatchStatsActivity(2, channel, user.copy(hiddenChannels = setOf(channel.key)), settings))
        assertNull(liveWatchStatsActivity(2, channel, user.copy(hiddenPlaylists = setOf(channel.sourceId)), settings))
        assertNull(liveWatchStatsActivity(2, channel, user.copy(lockedGroups = setOf(channel.groupId)), settings))
    }
}
