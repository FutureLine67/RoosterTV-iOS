package com.nuvio.app.connect

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.profiles.ProfileRepository

/** The app-level Connect controller. Present below MainAppContent's navigation host. */
val LocalConnectController = staticCompositionLocalOf<ConnectController?> { null }

/**
 * Verified viewer context for the active account profile. Anonymous sessions have no account
 * profile UUID, so they can only act as a paired guest. The PIN never enters this context.
 */
@Composable
fun rememberConnectViewerContext(): ConnectViewerContext? {
    val authState by AuthRepository.state.collectAsStateWithLifecycle()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val authenticated = authState as? AuthState.Authenticated ?: return null
    if (authenticated.isAnonymous) return null
    val profile = profileState.activeProfile ?: return null
    if (profile.id.isBlank()) return null
    return remember(authenticated.userId, profile.profileIndex, profile.id, profile.updatedAt) {
        ConnectViewerContext(
            accountId = authenticated.userId,
            profileId = profile.profileIndex,
            profileUuid = profile.id,
            generation = connectViewerGeneration(authenticated.userId, profile.profileIndex, profile.id),
        )
    }
}

/** Guest-aware viewer for Play on TV actions. */
@Composable
fun rememberConnectViewerFor(controller: ConnectController): ConnectViewerContext? {
    val state by controller.state.collectAsStateWithLifecycle()
    val memberViewer = rememberConnectViewerContext()
    val guest = state.guest
    if (guest != null) {
        return remember(guest.grantId, guest.generation, memberViewer?.generation) {
            ConnectViewerContext(
                accountId = memberViewer?.accountId,
                profileId = memberViewer?.profileId,
                profileUuid = memberViewer?.profileUuid,
                generation = guest.generation.hashCode().toLong().and(0x7fffffffL),
                guest = guest,
            )
        }
    }
    return memberViewer
}

internal fun connectViewerGeneration(accountId: String, profileIndex: Int, profileUuid: String): Long {
    var hash = accountId.hashCode().toLong()
    hash = hash * 31 + profileIndex
    hash = hash * 31 + profileUuid.hashCode()
    return hash and 0x7fffffffL
}

internal fun connectSafeId(raw: String, maxLength: Int = 200): String {
    val cleaned = raw.map { ch ->
        if (ch.isLetterOrDigit() || ch == '_' || ch == '.' || ch == ':' || ch == '-') ch else '_'
    }.joinToString("")
    return cleaned.take(maxLength).ifBlank { "item" }
}

/** Opaque item reference; never a URL, header or credential. */
internal fun connectOpaqueRef(prefix: String, vararg parts: String): String =
    connectSafeId((listOf(prefix) + parts).joinToString(":"), 200)

private fun connectPreviewTitle(title: String, subtitle: String?): String? {
    val value = listOfNotNull(title.takeIf { it.isNotBlank() }, subtitle?.takeIf { it.isNotBlank() })
        .joinToString(" · ")
        .take(256)
    return value.ifBlank { null }
}

/** Builds a safe transfer item for a movie or episode detail/player surface. */
fun connectTransferItemForMeta(
    type: String,
    videoId: String,
    parentMetaId: String,
    title: String,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
    episodeTitle: String? = null,
    positionMs: Long? = null,
    mediaSource: ConnectMediaSource? = null,
): ConnectTransferItem? {
    val safeVideo = connectSafeId(videoId)
    val safeCatalog = connectSafeId(parentMetaId)
    if (safeVideo.isBlank() || safeCatalog.isBlank()) return null
    val isEpisode = seasonNumber != null && episodeNumber != null
    val content = if (isEpisode) {
        ConnectTransferContent(
            kind = "episode",
            catalogId = safeCatalog,
            videoId = safeVideo,
            season = seasonNumber,
            episode = episodeNumber,
        )
    } else {
        if (!type.equals("movie", ignoreCase = true) && !type.equals("series", ignoreCase = true)) return null
        ConnectTransferContent(kind = "movie", catalogId = safeCatalog, videoId = safeVideo)
    }
    return ConnectTransferItem(
        content = content,
        mediaRef = null,
        mediaSource = mediaSource,
        positionMs = (positionMs ?: 0L).coerceAtLeast(0L),
        previewTitle = connectPreviewTitle(title, episodeTitle),
    )
}

/** Builds a live channel handoff item. Live playback is local and uses the TV's own source. */
fun connectTransferItemForLive(
    channel: LiveChannel,
    nowTitle: String? = null,
    mediaSource: ConnectMediaSource? = null,
): ConnectTransferItem {
    val stationId = connectSafeId(channel.key, 128)
    return ConnectTransferItem(
        content = ConnectTransferContent(kind = "live", stationId = stationId),
        mediaRef = null,
        mediaSource = mediaSource,
        positionMs = 0L,
        previewTitle = connectPreviewTitle(channel.name, nowTitle),
    )
}
