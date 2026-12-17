package com.nuvio.app.features.notifications

import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import com.nuvio.app.core.time.parseIsoCalendarDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_episode_code_episode_only
import nuvio.composeapp.generated.resources.compose_player_episode_code_full
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code_title
import nuvio.composeapp.generated.resources.notifications_episode_release_body_generic
import nuvio.composeapp.generated.resources.notifications_episode_release_body_title
import org.jetbrains.compose.resources.getString

data class EpisodeReleaseNotificationsUiState(
    val isEnabled: Boolean = false,
    val isLoading: Boolean = false,
    val permissionGranted: Boolean = false,
    val errorMessage: String? = null,
)

@Serializable
internal data class StoredEpisodeReleaseNotificationsPayload(
    val enabled: Boolean = false,
)

internal data class EpisodeReleaseNotificationRequest(
    val requestId: String,
    val notificationTitle: String,
    val notificationBody: String,
    val releaseDateIso: String,
    val deepLinkUrl: String,
    val backdropUrl: String? = null,
)

internal data class EpisodeReleaseNotificationScheduleResult(
    val scheduledCount: Int,
    val failedCount: Int,
)

internal data class EpisodeReleaseLocalDateTime(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int = EpisodeReleaseNotificationHour,
    val minute: Int = EpisodeReleaseNotificationMinute,
)

internal const val EpisodeReleaseNotificationHour = 9
internal const val EpisodeReleaseNotificationMinute = 0

internal fun buildTrackedShowKey(
    type: String,
    id: String,
): String = "${normalizeSeriesType(type)}:${id.trim()}"

internal fun normalizeSeriesType(type: String): String = when (type.trim().lowercase()) {
    "tv", "show", "series", "tvshow" -> "series"
    else -> type.trim().lowercase()
}

internal fun isSeriesLibraryType(type: String): Boolean = normalizeSeriesType(type) == "series"

internal fun releaseDateIso(rawValue: String?): String? {
    return parseEpisodeReleaseLocalDate(rawValue)
}

internal fun buildEpisodeReleaseNotificationId(
    profileId: Int,
    contentType: String,
    contentId: String,
    episodeId: String,
    releaseDateIso: String,
): String {
    val components = listOf(
        profileId.toString(),
        normalizeSeriesType(contentType),
        contentId.trim(),
        episodeId.trim().ifBlank { releaseDateIso },
        releaseDateIso,
    )
    val identity = components.joinToString(separator = "") { "${it.length}:$it" }
    val first = stableIdHash(identity, 14_695_981_039_346_656_037uL)
    val second = stableIdHash(identity, 7_809_847_782_465_536_322uL)
    return "episode-release-$profileId-${first.toString(16).padStart(16, '0')}${second.toString(16).padStart(16, '0')}-$releaseDateIso"
}

internal fun episodeReleaseLocalDateTime(releaseDateIso: String): EpisodeReleaseLocalDateTime? {
    val date = parseIsoCalendarDate(releaseDateIso) ?: return null
    return EpisodeReleaseLocalDateTime(
        year = date.substring(0, 4).toInt(),
        month = date.substring(5, 7).toInt(),
        day = date.substring(8, 10).toInt(),
    )
}

private fun stableIdHash(value: String, seed: ULong): ULong {
    var hash = seed
    value.encodeToByteArray().forEach { byte ->
        hash = (hash xor byte.toUByte().toULong()) * 1_099_511_628_211uL
    }
    return hash
}

internal fun buildEpisodeReleaseNotificationBody(
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String = runBlocking {
    val code = when {
        seasonNumber != null && episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
        episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_episode_only, episodeNumber)
        else -> ""
    }
    val title = episodeTitle?.trim().takeUnless { it.isNullOrBlank() }

    when {
        code.isNotBlank() && title != null ->
            getString(Res.string.notifications_episode_release_body_code_title, code, title)
        code.isNotBlank() ->
            getString(Res.string.notifications_episode_release_body_code, code)
        title != null ->
            getString(Res.string.notifications_episode_release_body_title, title)
        else ->
            getString(Res.string.notifications_episode_release_body_generic)
    }
}
