package com.nuvio.app.features.player

import com.nuvio.app.connect.ConnectContent
import com.nuvio.app.connect.ConnectIds
import com.nuvio.app.connect.ConnectLocalPlayback
import com.nuvio.app.connect.ConnectMediaRules
import com.nuvio.app.connect.ConnectMediaSource
import com.nuvio.app.connect.ConnectNext
import com.nuvio.app.connect.ConnectPlaybackBridge
import com.nuvio.app.connect.ConnectPreview
import com.nuvio.app.connect.ConnectTrack
import com.nuvio.app.connect.ConnectTracks
import com.nuvio.app.connect.ConnectTransferIntent
import com.nuvio.app.connect.sanitized
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * Adapter between the local player and the Rooster TV Connect controller. The local player is
 * the single source of truth for content identity, position, track selection and the moment a
 * transfer starts. Only safe metadata crosses into [ConnectPlaybackBridge]; URLs, headers and
 * provider credentials never do.
 */
internal data class ConnectPublishSignal(
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isEnded: Boolean,
    val positionSeconds: Long,
    val durationMs: Long,
    val shouldPlay: Boolean,
    val audioTracks: List<AudioTrack>,
    val subtitleTracks: List<SubtitleTrack>,
    val selectedAudioIndex: Int,
    val selectedSubtitleIndex: Int,
    val sourceUrl: String,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
)

internal fun PlayerScreenRuntime.connectPublishSignal(): ConnectPublishSignal = ConnectPublishSignal(
    isPlaying = playbackSnapshot.isPlaying,
    isLoading = playbackSnapshot.isLoading,
    isEnded = playbackSnapshot.isEnded,
    positionSeconds = playbackSnapshot.positionMs / 1_000L,
    durationMs = playbackSnapshot.durationMs,
    shouldPlay = shouldPlay,
    audioTracks = audioTracks,
    subtitleTracks = subtitleTracks,
    selectedAudioIndex = selectedAudioIndex,
    selectedSubtitleIndex = selectedSubtitleIndex,
    sourceUrl = activeSourceUrl,
    videoId = activeVideoId,
    season = activeSeasonNumber,
    episode = activeEpisodeNumber,
)

internal fun PlayerScreenRuntime.connectContent(): ConnectContent {
    val catchupStart = catchupStartUtcMs
    val catchupEnd = catchupEndUtcMs
    val isCatchup = !catchupProgramRef.isNullOrBlank() && catchupStart != null &&
        catchupEnd != null && catchupStart > 0L && catchupEnd > catchupStart
    val kind = when {
        isCatchup -> "catchup"
        isLiveTv || contentType == "live" || contentType == "livetv" -> "live"
        activeSeasonNumber != null && activeEpisodeNumber != null -> "episode"
        parentMetaType == "series" -> "episode"
        else -> "movie"
    }
    return when (kind) {
        "catchup" -> ConnectContent(
            kind = "catchup",
            stationId = activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            programRef = catchupProgramRef,
            startUtcMs = catchupStartUtcMs,
            endUtcMs = catchupEndUtcMs,
        ).sanitized()
        "live" -> ConnectContent(
            kind = "live",
            stationId = activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            feed = "main",
        ).sanitized()
        "episode" -> ConnectContent(
            kind = "episode",
            catalogId = parentMetaId,
            videoId = activeVideoId ?: "$parentMetaId:${activeSeasonNumber}:${activeEpisodeNumber}",
            season = activeSeasonNumber,
            episode = activeEpisodeNumber,
        ).sanitized()
        else -> ConnectContent(
            kind = "movie",
            catalogId = parentMetaId,
            videoId = activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
        ).sanitized()
    }
}

/**
 * Turns a freshly selected phone launch into the handoff request used by full handoff mode.
 * The stream address and headers stay in memory and go only to the TV media reference call.
 */
internal fun PlayerLaunch.toConnectTransferIntent(): ConnectTransferIntent {
    val isCatchup = !catchupProgramRef.isNullOrBlank() && catchupStartUtcMs != null &&
        catchupEndUtcMs != null && catchupStartUtcMs > 0L && catchupEndUtcMs > catchupStartUtcMs
    val isLive = contentType.orEmpty() in setOf("live", "livetv")
    val isEpisode = seasonNumber != null && episodeNumber != null
    val content = when {
        isCatchup -> ConnectContent(
            kind = "catchup",
            stationId = videoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            programRef = catchupProgramRef,
            startUtcMs = catchupStartUtcMs,
            endUtcMs = catchupEndUtcMs,
        ).sanitized()
        isLive -> ConnectContent(
            kind = "live",
            stationId = videoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            feed = "main",
        ).sanitized()
        isEpisode -> ConnectContent(
            kind = "episode",
            catalogId = parentMetaId,
            videoId = videoId?.takeIf { it.isNotBlank() } ?: "$parentMetaId:$seasonNumber:$episodeNumber",
            season = seasonNumber,
            episode = episodeNumber,
        ).sanitized()
        else -> ConnectContent(
            kind = "movie",
            catalogId = parentMetaId,
            videoId = videoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
        ).sanitized()
    }
    return ConnectTransferIntent(
        mode = "handoff",
        content = content,
        positionMs = if (isLive && !isCatchup) 0L else initialPositionMs.coerceAtLeast(0L),
        // The item has not started on the phone; the TV starts it.
        playing = false,
        preview = ConnectPreview(
            title = ConnectIds.text(title, 120),
            artworkUrl = ConnectIds.artworkUrl(episodeThumbnail)
                ?: ConnectIds.artworkUrl(poster) ?: ConnectIds.artworkUrl(logo),
        ),
        mediaRef = null,
        next = null,
        audioLanguage = null,
    )
}

/** Prepared next episode: safe metadata for the TV and the transient source for media registration. */
internal data class ConnectNextHandoff(
    val next: ConnectNext,
    val source: ConnectMediaSource,
)

/**
 * Resolves the next episode and a playable HTTPS stream for an episode handoff. Returns null
 * when there is no next episode, it has not aired, or no connect-compatible stream resolves.
 */
internal suspend fun PlayerLaunch.resolveConnectNextHandoff(): ConnectNextHandoff? =
    resolveConnectNextHandoff(parentMetaId, parentMetaType, contentType, seasonNumber, episodeNumber) { rankNextEpisodeStreams(it) }

internal suspend fun resolveConnectNextHandoff(
    parentMetaId: String, parentMetaType: String, contentType: String?,
    seasonNumber: Int?, episodeNumber: Int?,
    rankStreams: (List<StreamItem>) -> List<StreamItem> = { it },
): ConnectNextHandoff? {
    val season = seasonNumber ?: return null
    val episode = episodeNumber ?: return null
    if (!parentMetaType.equals("series", ignoreCase = true) &&
        !contentType.equals("series", ignoreCase = true)
    ) return null
    return runCatching {
        withTimeoutOrNull(25_000L) {
            val nextVideo = MetaDetailsRepository.fetch("series", parentMetaId)
                ?.videos
                ?.let { videos ->
                    PlayerNextEpisodeRules.resolveNextEpisode(videos, season, episode)
                } ?: return@withTimeoutOrNull null
            val nextSeason = nextVideo.season ?: return@withTimeoutOrNull null
            val nextEpisode = nextVideo.episode ?: return@withTimeoutOrNull null
            if (!PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released)) {
                return@withTimeoutOrNull null
            }
            PlayerStreamsRepository.loadEpisodeStreams(
                type = parentMetaType,
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
                parentMetaId = parentMetaId,
            )
            // Use the first playable HTTPS stream as soon as its addon answers, without waiting
            // for every other addon or plugin to finish its search.
            val source = PlayerStreamsRepository.episodeStreamsState
                .transformWhile { state ->
                    if (!PlayerStreamsRepository.episodeRequestMatches(
                            parentMetaType, nextVideo.id, nextSeason, nextEpisode,
                        )) return@transformWhile false
                    val candidates = rankStreams(
                        state.groups.flatMap { group -> group.streams }
                    )
                    val match = candidates.firstNotNullOfOrNull { candidate ->
                        resolveNextEpisodeSource(candidate, nextSeason, nextEpisode)
                    }
                    if (!PlayerStreamsRepository.episodeRequestMatches(
                            parentMetaType, nextVideo.id, nextSeason, nextEpisode,
                        )) return@transformWhile false
                    if (match != null) {
                        emit(match)
                        false
                    } else {
                        // A pending provider can still return the next episode.
                        state.isAnyLoading
                    }
                }
                .firstOrNull() ?: return@withTimeoutOrNull null
            val content = ConnectContent(
                kind = "episode",
                catalogId = parentMetaId,
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
            ).sanitized()
            val title = ConnectIds.text(
                "S$nextSeason E$nextEpisode - ${nextVideo.title}",
                120,
            )?.let { ConnectPreview(title = it) }
            val ref = "next_" + (Random.nextLong() ushr 1).toString(36)
            ConnectNextHandoff(
                next = ConnectNext(ref = ref, content = content, preview = title),
                source = source,
            )
        }
    }.getOrNull()
}

private suspend fun resolveNextEpisodeSource(
    candidate: StreamItem,
    season: Int,
    episode: Int,
): ConnectMediaSource? {
    val resolved = when (
        val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
            candidate,
            season,
            episode,
        )
    ) {
        is DirectDebridPlayableResult.Success -> result.stream
        else -> return null
    }
    val url = resolved.playableDirectUrl?.trim().orEmpty()
    if (!url.startsWith("https://", ignoreCase = true)) return null
    val source = ConnectMediaSource(
        url = url,
        headers = sanitizePlaybackHeaders(resolved.behaviorHints.proxyHeaders?.request),
    )
    if (runCatching { ConnectMediaRules.descriptorFor(source, isGuest = false) }.isFailure) {
        return null
    }
    return source
}

private fun PlayerLaunch.rankNextEpisodeStreams(streams: List<StreamItem>): List<StreamItem> {
    val currentBingeGroup = bingeGroup?.trim()?.takeIf { it.isNotEmpty() }
    val currentAddonId = stream?.addonId?.takeIf { it.isNotBlank() }
    val currentAddonName = stream?.addonName?.takeIf { it.isNotBlank() }
        ?: providerName.takeIf { it.isNotBlank() }
    return streams.withIndex()
        .sortedWith(
            compareBy<IndexedValue<StreamItem>> {
                when {
                    currentBingeGroup != null &&
                        it.value.behaviorHints.bingeGroup?.trim() == currentBingeGroup -> 0
                    currentAddonId != null && it.value.addonId == currentAddonId -> 1
                    currentAddonName != null && it.value.addonName == currentAddonName -> 2
                    else -> 3
                }
            }.thenBy { it.index }
        )
        .map { it.value }
}

/** Opaque local media handle kept for safe UI metadata. Handoff registers the real source. */
internal fun PlayerScreenRuntime.connectMediaRef(): String? =
    activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId.takeIf { it.isNotBlank() }

/** Transient source for the handoff registration call only; never stored in UI state. */
internal fun PlayerScreenRuntime.connectMediaSource(): ConnectMediaSource? {
    val url = activeSourceUrl.trim()
    if (url.isBlank()) return null
    return ConnectMediaSource(url = url, headers = activeSourceHeaders.toMap())
}

internal fun PlayerScreenRuntime.connectTracksSnapshot(): ConnectTracks {
    val audio = audioTracks.map { track ->
        ConnectTrack(
            id = track.id.takeIf { it.isNotBlank() } ?: "a-${track.index}",
            label = track.label.take(64).takeIf { it.isNotBlank() },
            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
            selected = track.isSelected || track.index == selectedAudioIndex,
        )
    }
    val subtitles = subtitleTracks.map { track ->
        ConnectTrack(
            id = track.id.takeIf { it.isNotBlank() } ?: "s-${track.index}",
            label = track.label.take(64).takeIf { it.isNotBlank() },
            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
            selected = track.isSelected || track.index == selectedSubtitleIndex,
        )
    }
    return ConnectTracks(audio = audio.take(32), subtitles = subtitles.take(32))
}

internal fun PlayerScreenRuntime.publishConnectPlayback() {
    val content = connectContent()
    if (!catchupRecentRecorded && content.kind == "catchup" && playbackSnapshot.isPlaying &&
        !playbackSnapshot.isLoading && !playbackSnapshot.isEnded) {
        catchupRecentRecorded = true
        LiveTvPreferences.recordWatched(activeVideoId ?: parentMetaId, addToRecent = catchupAddToRecent == true)
    }
    // The service accepts only BCP-47-like language tags; raw track values such as a language
    // name or "en_US" would reject the whole prepare request.
    val selectedAudioLanguage = ConnectIds.language(
        audioTracks.firstOrNull { it.isSelected || it.index == selectedAudioIndex }?.language,
    )
    ConnectPlaybackBridge.updateMediaSource(connectMediaSource())
    ConnectPlaybackBridge.update(
        ConnectLocalPlayback(
            content = content,
            title = liveTitleOr(title),
            artworkUrl = ConnectIds.artworkUrl(episodeThumbnail)
                ?: ConnectIds.artworkUrl(poster) ?: ConnectIds.artworkUrl(logo),
            positionMs = playbackSnapshot.positionMs.coerceAtLeast(0L),
            playing = shouldPlay || (playbackSnapshot.isPlaying && !playbackSnapshot.isLoading && !playbackSnapshot.isEnded),
            mediaRef = connectMediaRef(),
            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
            tracks = connectTracksSnapshot(),
            audioLanguage = selectedAudioLanguage,
            staged = false,
        ),
    )
}

/**
 * Called at the cutover boundary only: after the TV has approved and prepared the request, and
 * immediately before the phone asks the TV to commit. Fully stops local playback by taking the
 * player surface out of composition, which releases the engine and closes its stream
 * connection. Many IPTV providers allow one connection per line, so a paused phone player that
 * still holds the stream would make the TV go black after it starts. A failed commit reopens
 * the stream at the saved position.
 */
internal suspend fun PlayerScreenRuntime.releaseForConnectCutover() = withContext(Dispatchers.Main.immediate) {
    if (connectCutoverReleased) {
        val pending = connectReleaseAwaiter ?: error("No decoder release acknowledgement is available")
        kotlinx.coroutines.withTimeout(5_000L) { pending.awaitRelease() }
        return@withContext connectResumePositionMs
    }
    val releaseAwaiter = playerController as? PlayerReleaseAcknowledgement
        ?: error("The local decoder is not ready to acknowledge release")
    connectReleaseAwaiter = releaseAwaiter
    connectResumeAfterCutover = shouldPlay || playbackSnapshot.isPlaying
    val releasingController = playerController
    connectResumePositionMs = releasingController?.currentSeekPositionMs()?.coerceAtLeast(0L)
        ?: playbackSnapshot.positionMs.coerceAtLeast(0L)
    playbackSnapshot = playbackSnapshot.copy(positionMs = connectResumePositionMs)
    connectCutoverReleased = true
    cancelNextEpisodeAutoPlay()
    cancelLiveEndReconnect(resetAttempts = true)
    flushWatchProgress()
    shouldPlay = false
    playerController?.pause()
    playerController = null
    playerControllerSourceUrl = null
    connectLocalDetached = true
    initialLoadCompleted = true
    playbackSnapshot = playbackSnapshot.copy(isPlaying = false, isLoading = false, isEnded = false)
    publishConnectPlayback()
    kotlinx.coroutines.withTimeout(5_000L) { releaseAwaiter.awaitRelease() }
    connectResumePositionMs
}

internal suspend fun PlayerScreenRuntime.restoreAfterFailedConnectCutover() = withContext(Dispatchers.Main.immediate) {
    if (!connectCutoverReleased) return@withContext
    connectCutoverReleased = false
    connectReleaseAwaiter = null
    val resumePositionMs = connectResumePositionMs
    connectResumePositionMs = 0L
    // Live TV has no position to keep; VOD reopens where it stopped.
    if (resumePositionMs > 0L && !isLiveTv && !isContinuousLivePlayback) {
        activeInitialPositionMs = resumePositionMs
        activeInitialProgressFraction = null
        initialSeekApplied = false
    }
    connectLocalDetached = false
    if (connectResumeAfterCutover) {
        shouldPlay = true
    }
    connectResumeAfterCutover = false
    publishConnectPlayback()
}

/** Ordering metadata only. TV-owned playback must never resolve a phone source. */
internal suspend fun resolveConnectNextMetadata(catalogId: String, season: Int?, episode: Int?): ConnectNext? {
    if (season == null || episode == null) return null
    return withTimeoutOrNull(25_000L) {
        val next = MetaDetailsRepository.fetch("series", catalogId)?.videos?.let {
            PlayerNextEpisodeRules.resolveNextEpisode(it, season, episode)
        } ?: return@withTimeoutOrNull null
        if (!PlayerNextEpisodeRules.hasEpisodeAired(next.released)) return@withTimeoutOrNull null
        ConnectNext(
            ref = "next_" + (Random.nextLong() ushr 1).toString(36),
            content = ConnectContent(kind = "episode", catalogId = catalogId, videoId = next.id,
                season = next.season, episode = next.episode).sanitized(),
            preview = ConnectPreview(title = next.title.take(120)),
        )
    }
}
