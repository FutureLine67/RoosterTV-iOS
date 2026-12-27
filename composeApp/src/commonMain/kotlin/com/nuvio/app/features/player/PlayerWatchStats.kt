package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.model.LiveTvSettings
import com.nuvio.app.features.livetv.model.LiveUserState
import com.nuvio.app.features.livetv.ondemand.OnDemandPlayback
import com.nuvio.app.features.livetv.ondemand.OnDemandRepository
import com.nuvio.app.features.livetv.ondemand.VodItem
import com.nuvio.app.features.livetv.ondemand.downloadShownTo
import com.nuvio.app.features.livetv.parental.ParentalControls
import com.nuvio.app.features.livetv.player.LiveTvPlayback
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watchstats.WatchActivity
import com.nuvio.app.features.watchstats.WatchActivityKind
import com.nuvio.app.features.watchstats.WatchStatsRepository
import com.nuvio.app.features.watchstats.WatchStatsSession

@Composable
internal fun PlayerScreenRuntime.BindPlayerWatchStats() {
    val enabled by WatchStatsRepository.trackingEnabled.collectAsState()
    if (!enabled) return
    val profiles by ProfileRepository.state.collectAsState()
    val selectedProfile = profiles.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    if (profileId != selectedProfile || profileId != ProfileRepository.activeProfileId) return

    val scope = rememberCoroutineScope()
    val session = remember(this, profileId) { WatchStatsSession(scope) }
    DisposableEffect(session) { onDispose { session.close() } }

    val visibility by remember { AppForegroundMonitor.events() }.collectAsState(initial = null)
    val inPictureInPicture = rememberIsInPictureInPicture()
    val user by LiveTvPreferences.userState.collectAsState()
    val settings by LiveTvPreferences.settings.collectAsState()
    val playbackIsLive = isLiveTv
    val downloads by DownloadsRepository.uiState.collectAsState()
    val download = downloads.completedItems.firstOrNull { it.localFileUri == activeSourceUrl }
    val isDownloaded = download != null
    val snapshotIsPlaying by remember(this, playbackIsLive, isDownloaded) {
        derivedStateOf {
            watchStatsSnapshotIsPlaying(
                snapshot = playbackSnapshot,
                snapshotKey = playbackSnapshotKey,
                activeKey = activePlaybackKey,
                hasError = errorMessage != null,
                live = playbackIsLive,
                downloaded = isDownloaded,
            )
        }
    }
    val target = if (playbackIsLive) {
        val channel = LiveTvPlayback.watchStatsChannel(activeProviderAddonId, activeSourceUrl)
            ?.takeIf { it.key == activeVideoId }
        PlayerWatchStatsTarget(channel?.let { liveWatchStatsActivity(profileId, it, user, settings) })
    } else {
        PlayerVodWatchStatsTarget(user, settings, download)
    }
    val playing = target.allowed && snapshotIsPlaying && (visibility == AppVisibility.Foreground || inPictureInPicture)
    LaunchedEffect(session, target.activity, playing) { session.update(target.activity, playing) }
}

private data class PlayerWatchStatsTarget(val activity: WatchActivity?, val allowed: Boolean = true)

private data class PlaylistWatchStatsItem(val item: VodItem, val adult: Boolean)

@Composable
private fun PlayerScreenRuntime.PlayerVodWatchStatsTarget(
    user: LiveUserState,
    settings: LiveTvSettings,
    download: DownloadItem?,
): PlayerWatchStatsTarget {
    val uid = playlistWatchStatsUid(activeStream?.playlistDownloadUid, activeVideoId, activeSeasonNumber, activeEpisodeNumber)
    val fromPlaylist = uid != null || activeProviderAddonId == OnDemandPlayback.PROVIDER_ID
    val catalogItem by produceState<PlaylistWatchStatsItem?>(null, uid) {
        value = uid?.let { OnDemandRepository.itemByUid(it) }
            ?.let { PlaylistWatchStatsItem(it, OnDemandRepository.isAdult(it)) }
    }
    // produceState retains its last value until a new request completes.
    val catalog = catalogItem?.takeIf { it.item.uid == uid }
    val sourceAllowed = when {
        download != null -> downloadWatchStatsAllowed(download, user, settings) && catalog?.adult != true
        !fromPlaylist -> true
        else -> catalog?.let { source ->
            val category = "${source.item.kind.key}:${source.item.playlistId}:${source.item.categoryId}"
            !source.adult && !user.hidesVodCategory(category) &&
                (!ParentalControls.enabled(settings) || "vod:$category" !in user.lockedGroups)
        } == true
    }
    val allowed = !OnDemandPlayback.neverSaves(activeVideoId) && sourceAllowed
    val metadata = playerMeta?.takeIf { it.id == parentMetaId }
        ?: metaUiState.meta?.takeIf { it.id == parentMetaId }
    val genres = metadata?.genres.orEmpty().ifEmpty {
        catalog?.item?.genre?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    }
    // Keep the media identity while awaiting the catalog check, just as during source buffering.
    val activity = playerVodWatchActivity(
        profileId = profileId,
        type = contentType ?: parentMetaType,
        parentId = parentMetaId,
        label = title,
        videoId = activeVideoId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        genres = if (allowed) genres else emptyList(),
    )
    return PlayerWatchStatsTarget(activity, allowed)
}

internal fun downloadWatchStatsAllowed(item: DownloadItem, user: LiveUserState, settings: LiveTvSettings): Boolean =
    item.isPlayable && !item.vodAdult && item.playlistSource?.adult != true &&
        downloadShownTo(item, user, ParentalControls.enabled(settings))

internal fun playlistWatchStatsUid(
    streamUid: String?,
    videoId: String?,
    season: Int?,
    episode: Int?,
): String? {
    if (!streamUid.isNullOrBlank()) return streamUid
    val prefix = "${OnDemandPlayback.PROVIDER_ID}:"
    if (videoId?.startsWith(prefix) != true) return null
    val uid = videoId.removePrefix(prefix)
    return if (uid.startsWith("series:") && season != null && episode != null) uid.removeSuffix(":$season:$episode") else uid
}

internal fun watchStatsSnapshotIsPlaying(
    snapshot: PlayerPlaybackSnapshot,
    snapshotKey: PlaybackKey?,
    activeKey: PlaybackKey,
    hasError: Boolean,
    live: Boolean,
    downloaded: Boolean = false,
): Boolean = snapshotKey == activeKey && !hasError && snapshot.isPlaying && !snapshot.isLoading &&
    !snapshot.isOpening && !snapshot.isEnded && (live || downloaded || !isShortPlaceholderDuration(snapshot.durationMs))

internal fun liveWatchStatsActivity(
    profileId: Int,
    channel: LiveChannel,
    user: LiveUserState,
    settings: LiveTvSettings,
): WatchActivity? {
    val label = user.channelNames[channel.key]?.takeIf { it.isNotBlank() } ?: channel.name
    if (label.isBlank() || channel.key in user.hiddenChannels || channel.groupId in user.hiddenGroups || user.hidesPlaylistOf(channel)) return null
    if (ParentalControls.isAdultChannel(channel) || ParentalControls.isAdult(label)) return null
    // The stats screen is outside the PIN gate, even after the channel was unlocked for playback.
    if (ParentalControls.enabled(settings) && channel.groupId in user.lockedGroups) return null
    return WatchActivity(profileId, WatchActivityKind.LIVE, channel.key, label)
}

internal fun playerVodWatchActivity(
    profileId: Int,
    type: String,
    parentId: String,
    label: String,
    videoId: String?,
    season: Int?,
    episode: Int?,
    genres: List<String>,
): WatchActivity? {
    if (parentId.isBlank() || label.isBlank()) return null
    return when (type.trim().lowercase()) {
        "movie" -> WatchActivity(profileId, WatchActivityKind.MOVIE, parentId, label, genres)
        "series", "show", "tv", "tvshow" -> {
            val key = if (season != null && episode != null) "$parentId:$season:$episode" else {
                val id = videoId?.takeIf { it.isNotBlank() && it != parentId } ?: return null
                "$parentId:video:$id"
            }
            WatchActivity(profileId, WatchActivityKind.EPISODE, key, label, genres)
        }
        else -> null
    }
}
