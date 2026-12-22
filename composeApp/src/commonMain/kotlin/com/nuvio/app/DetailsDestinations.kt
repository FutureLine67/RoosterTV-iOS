package com.nuvio.app

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.ondemand.*
import com.nuvio.app.features.livetv.ui.OnDemandSearchBridge
import com.nuvio.app.features.livetv.ui.OnDemandTitleSheet
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.nuvio.app.features.details.EpisodeDownloadPicker
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.isRestrictedNativeTitle
import com.nuvio.app.features.details.resolveRestrictedCatalogId
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.components.DetailDownloadAction
import com.nuvio.app.features.details.components.LocalDetailDownloadAction
import com.nuvio.app.features.details.MetaDetailsScreen
import com.nuvio.app.features.details.PersonDetailScreen
import com.nuvio.app.features.details.TmdbEntityBrowseScreen
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.tmdb.TmdbEntityKind
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.watching.domain.isSeriesLikeWatchingContentType
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.navigation.DetailRoute
import com.nuvio.app.navigation.EntityBrowseRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.PersonDetailRoute
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.person_role_creator
import nuvio.composeapp.generated.resources.person_role_director
import nuvio.composeapp.generated.resources.person_role_writer
import org.jetbrains.compose.resources.stringResource

internal typealias ContentPlayAction = (
    type: String,
    videoId: String,
    parentMetaId: String,
    parentMetaType: String,
    title: String,
    logo: String?,
    poster: String?,
    background: String?,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    episodeThumbnail: String?,
    pauseDescription: String?,
    resumePositionMs: Long?,
) -> Unit

@Composable
internal fun rememberOpenMeta(navController: NuvioNavigator): (MetaPreview) -> Unit {
    val scope = rememberCoroutineScope()
    val sheet = remember(ProfileRepository.activeProfileId) { mutableStateOf<VodItem?>(null) }
    val actions = OnDemandSearchBridge.actions
    sheet.value?.let { item ->
        if (actions != null) OnDemandTitleSheet(item, actions) { sheet.value = null }
    }
    val pending = remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    return { preview ->
        pending.value?.cancel()
        pending.value = scope.launch {
            if (!AppFeaturePolicy.sourceLibraryOnly && preview.id.startsWith("${OnDemandPlayback.PROVIDER_ID}:")) {
                val profile = ProfileRepository.activeProfileId
                val item = OnDemandRepository.detailsItems(VodKind.of(preview.type), null,
                    preview.id.substringAfter(':')).firstOrNull() ?: return@launch
                val id = if (LiveTvPreferences.currentSettings().cinemetaDetails)
                    resolveRestrictedCatalogId(preview.type, preview.id) else null
                if (profile != ProfileRepository.activeProfileId) return@launch
                if (id != null && id.startsWith("tt")) {
                    navController.navigate(DetailRoute(preview.type, id, preview.name, releaseInfo = preview.releaseInfo))
                } else sheet.value = item
                return@launch
            }
            if (AppFeaturePolicy.sourceLibraryOnly && preview.type in setOf("movie", "series") &&
                isRestrictedNativeTitle(preview.id)) {
                val profile = ProfileRepository.activeProfileId
                val sharedId = resolveRestrictedCatalogId(preview.type, preview.id)
                if (profile != ProfileRepository.activeProfileId) return@launch
                if (sharedId != null) {
                    navController.navigate(DetailRoute(preview.type, sharedId, preview.name, sourceId = preview.id, releaseInfo = preview.releaseInfo))
                    return@launch
                }
            }
            val resolvedId = if (preview.id.startsWith("tmdb:")) {
                val tmdbId = preview.id.removePrefix("tmdb:").toIntOrNull()
                val resolved = tmdbId?.let {
                    TmdbService.tmdbToImdb(
                        tmdbId = it,
                        mediaType = preview.type,
                    )
                } ?: preview.id
                resolved
            } else {
                preview.id
            }
            navController.openPreview(preview.copy(id = resolvedId))
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun DetailsDestination(
    route: DetailRoute,
    navController: NuvioNavigator,
    onPlay: ContentPlayAction,
    onPlayManually: ContentPlayAction,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onDownloadEpisode: ContentPlayAction? = null,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    fun downloadEpisode(meta: MetaDetails, episode: MetaVideo) {
        val videoId = episode.id.ifBlank { buildPlaybackVideoId(meta.id, episode.season, episode.episode) }
        onDownloadEpisode?.invoke(
            meta.type, videoId, meta.id, meta.type, meta.name, meta.logo, meta.poster,
            meta.background, episode.season, episode.episode, episode.title, episode.thumbnail,
            episode.overview, null,
        )
    }
    if (route.chooseDownloadEpisode && onDownloadEpisode != null) {
        EpisodeDownloadPicker(
            type = route.type,
            id = route.id,
            title = route.title,
            sourceId = route.sourceId,
            releaseInfo = route.releaseInfo,
            onBack = onBack,
            onChoose = ::downloadEpisode,
        )
        return
    }
    val onOpenMeta = rememberOpenMeta(navController)
    val directorRole = stringResource(Res.string.person_role_director)
    val writerRole = stringResource(Res.string.person_role_writer)
    val creatorRole = stringResource(Res.string.person_role_creator)
    // Download in the ⋮ menu next to Play: a movie opens its downloadable sources, a series the
    // episode picker (the same as Download on a Home poster).
    val isSeries = route.type.isSeriesLikeWatchingContentType()
    val downloadAction = remember(route.type, route.id, onDownloadEpisode) {
        if (onDownloadEpisode == null || route.id.isBlank() ||
            !(isSeries || route.type.equals("movie", ignoreCase = true))
        ) {
            null
        } else {
            DetailDownloadAction(isSeries = isSeries, onEpisodeClick = if (isSeries) { episode ->
                MetaDetailsRepository.peek(route.type, route.id)?.let { downloadEpisode(it, episode) }
            } else null) {
                val meta = MetaDetailsRepository.peek(route.type, route.id)
                if (isSeries) {
                    navController.navigate(
                        DetailRoute(
                            type = route.type,
                            id = route.id,
                            title = meta?.name ?: route.title,
                            chooseDownloadEpisode = true,
                            sourceId = route.sourceId,
                            releaseInfo = meta?.releaseInfo ?: route.releaseInfo,
                        ),
                    )
                } else {
                    val metaId = meta?.id ?: route.id
                    onDownloadEpisode(
                        route.type, metaId, metaId, route.type, meta?.name ?: route.title.orEmpty(),
                        meta?.logo, meta?.poster, meta?.background,
                        null, null, null, null, meta?.description, null,
                    )
                }
            }
        }
    }
    CompositionLocalProvider(LocalDetailDownloadAction provides downloadAction) {
        MetaDetailsScreen(
            type = route.type,
            id = route.id,
            sourceId = route.sourceId,
            preview = route.title?.takeIf(String::isNotBlank)?.let {
                com.nuvio.app.features.home.MetaPreview(route.id, route.type, it, releaseInfo = route.releaseInfo)
            },
            onBack = onBack,
            onPlay = onPlay,
            onPlayManually = onPlayManually,
            onOpenMeta = onOpenMeta,
            onCastClick = { person, avatarTransitionKey ->
                val tmdbId = person.tmdbId
                if (tmdbId != null && tmdbId > 0) {
                    navController.navigate(
                        PersonDetailRoute(
                            personId = tmdbId,
                            personName = person.name,
                            personPhoto = person.photo,
                            castAvatarTransitionKey = avatarTransitionKey,
                            preferCrew = person.role?.let {
                                it.equals("Director", ignoreCase = true) ||
                                    it.equals(directorRole, ignoreCase = true) ||
                                    it.equals("Writer", ignoreCase = true) ||
                                    it.equals(writerRole, ignoreCase = true) ||
                                    it.equals("Creator", ignoreCase = true) ||
                                    it.equals(creatorRole, ignoreCase = true)
                            } ?: false,
                        ),
                    )
                }
            },
            onCompanyClick = { company, entityKind ->
                val tmdbId = company.tmdbId
                if (tmdbId != null && tmdbId > 0) {
                    navController.navigate(
                        EntityBrowseRoute(
                            entityKind = entityKind,
                            entityId = tmdbId,
                            entityName = company.name,
                            sourceType = route.type,
                        ),
                    )
                }
            },
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PersonDestination(
    route: PersonDetailRoute,
    navController: NuvioNavigator,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    PersonDetailScreen(
        personId = route.personId,
        personName = route.personName,
        initialProfilePhoto = route.personPhoto,
        avatarTransitionKey = route.castAvatarTransitionKey,
        preferCrew = route.preferCrew,
        onBack = onBack,
        onOpenMeta = rememberOpenMeta(navController),
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
internal fun EntityDestination(
    route: EntityBrowseRoute,
    navController: NuvioNavigator,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    TmdbEntityBrowseScreen(
        entityKind = TmdbEntityKind.fromRouteValue(route.entityKind),
        entityId = route.entityId,
        entityName = route.entityName,
        sourceType = route.sourceType,
        onBack = onBack,
        onOpenMeta = rememberOpenMeta(navController),
        modifier = Modifier.fillMaxSize(),
    )
}
