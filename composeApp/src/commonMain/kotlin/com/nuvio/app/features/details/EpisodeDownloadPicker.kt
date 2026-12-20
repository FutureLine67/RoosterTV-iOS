package com.nuvio.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.download_picker_choose_episode
import nuvio.composeapp.generated.resources.download_picker_episode_load_failed
import nuvio.composeapp.generated.resources.download_picker_no_episodes
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import nuvio.composeapp.generated.resources.home_download_episode
import nuvio.composeapp.generated.resources.streams_episode_fallback_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun EpisodeDownloadPicker(
    type: String,
    id: String,
    title: String?,
    sourceId: String? = null,
    releaseInfo: String? = null,
    onBack: () -> Unit,
    onChoose: (MetaDetails, MetaVideo) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    var meta by remember(type, id) { mutableStateOf<MetaDetails?>(null) }
    var loading by remember(type, id) { mutableStateOf(true) }
    var retry by remember(type, id) { mutableIntStateOf(0) }
    var selectedSeason by rememberSaveable(type, id) { mutableStateOf<Int?>(null) }

    val sourceScope = observeRestrictedMediaScope()
    LaunchedEffect(type, id, retry, sourceId, releaseInfo, sourceScope) {
        loading = true
        meta = try {
            val preview = title?.takeIf(String::isNotBlank)?.let {
                com.nuvio.app.features.home.MetaPreview(id, type, it, releaseInfo = releaseInfo)
            }
            MetaDetailsRepository.fetch(type, id, sourceId = sourceId, preview = preview)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
    }

    val currentMeta = meta
    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(tokens.spacing.screenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NuvioBackButton(onClick = onBack, buttonSize = NuvioTokens.Space.s48)
            Column {
                Text(
                    text = stringResource(Res.string.download_picker_choose_episode),
                    style = MaterialTheme.typography.titleLarge,
                )
                (currentMeta?.name ?: title)?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(name, color = tokens.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (loading || currentMeta == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    NuvioLoadingIndicator()
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(Res.string.download_picker_episode_load_failed))
                        TextButton(onClick = { retry += 1 }) { Text(stringResource(Res.string.action_retry)) }
                    }
                }
            }
            return
        }

        val today = CurrentDateProvider.todayIsoDate()
        val episodesBySeason = remember(currentMeta, today) {
            currentMeta.sortedPlayableEpisodes()
                .filter { it.season != null && it.episode != null && it.isReleasedBy(today) }
                .distinctBy { it.season to it.episode }
                .groupBy { normalizeSeasonNumber(it.season) }
        }
        val season = selectedSeason?.takeIf { it in episodesBySeason } ?: episodesBySeason.keys.firstOrNull()
        if (season == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(Res.string.download_picker_no_episodes))
            }
            return
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = tokens.spacing.screenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            items(episodesBySeason.keys.toList()) { number ->
                val label = if (number == SPECIALS_SEASON_NUMBER) stringResource(Res.string.episodes_specials)
                    else stringResource(Res.string.episodes_season, number)
                FilterChip(selected = number == season, onClick = { selectedSeason = number }, label = { Text(label) })
            }
        }
        key(season) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(episodesBySeason.getValue(season)) { episode ->
                    val code = localizedSeasonEpisodeCode(episode.season, episode.episode)
                    val downloadLabel = stringResource(Res.string.home_download_episode)
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = NuvioTokens.Space.s56)
                            .clickable(role = Role.Button, onClickLabel = downloadLabel) { onChoose(currentMeta, episode) }
                            .padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s10),
                        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, tint = tokens.colors.accent)
                        Column {
                            Text(
                                text = localizedEpisodeTitle(episode.title, episode.episode)
                                    ?: stringResource(Res.string.streams_episode_fallback_title),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            code?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary) }
                        }
                    }
                }
            }
        }
    }
}
