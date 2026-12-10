package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.model.LiveTvClock
import com.nuvio.app.features.livetv.sports.GameExtras
import com.nuvio.app.features.livetv.sports.GameState
import com.nuvio.app.features.livetv.sports.MatchCenterStandings
import com.nuvio.app.features.livetv.sports.MatchIncident
import com.nuvio.app.features.livetv.sports.MatchIncidentKind
import com.nuvio.app.features.livetv.sports.Sport
import com.nuvio.app.features.livetv.sports.SportsCatalog
import com.nuvio.app.features.livetv.sports.SportsEvent
import com.nuvio.app.features.livetv.sports.SportsRepository
import com.nuvio.app.features.livetv.sports.SportsSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.livetv_sports_match_center
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_card
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_injury
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_red_card
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_score
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_substitution
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_tactical_change
import nuvio.composeapp.generated.resources.livetv_sports_match_incident_yellow_card
import nuvio.composeapp.generated.resources.livetv_sports_match_lineups
import nuvio.composeapp.generated.resources.livetv_sports_match_lineups_empty
import nuvio.composeapp.generated.resources.livetv_sports_match_loading
import nuvio.composeapp.generated.resources.livetv_sports_match_overview
import nuvio.composeapp.generated.resources.livetv_sports_match_stats
import nuvio.composeapp.generated.resources.livetv_sports_match_stats_empty
import nuvio.composeapp.generated.resources.livetv_sports_match_table
import nuvio.composeapp.generated.resources.livetv_sports_match_table_empty
import nuvio.composeapp.generated.resources.livetv_sports_match_table_loading
import nuvio.composeapp.generated.resources.livetv_sports_match_table_official
import nuvio.composeapp.generated.resources.livetv_sports_match_table_projected
import nuvio.composeapp.generated.resources.livetv_sports_match_table_projection_hint
import nuvio.composeapp.generated.resources.livetv_sports_match_timeline
import nuvio.composeapp.generated.resources.livetv_sports_match_timeline_empty
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class MatchTab(val label: StringResource) {
    OVERVIEW(Res.string.livetv_sports_match_overview),
    TIMELINE(Res.string.livetv_sports_match_timeline),
    STATS(Res.string.livetv_sports_match_stats),
    LINEUPS(Res.string.livetv_sports_match_lineups),
    TABLE(Res.string.livetv_sports_match_table),
}

@Composable
internal fun MobileSportsMatchCenter(
    eventId: String,
    settings: SportsSettings,
    use24h: Boolean,
    active: Boolean,
    onClose: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val eventChanges = remember(eventId) {
        SportsRepository.events.map { events -> events.firstOrNull { it.id == eventId } }
            .distinctUntilChanged()
    }
    val event by eventChanges.collectAsStateWithLifecycle(initialValue = SportsRepository.events.value.firstOrNull { it.id == eventId })
    val game = event
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val leagueId = game?.leagueId
    LaunchedEffect(lifecycle, active, leagueId, settings.hideScores) {
        if (!active || leagueId == null || settings.hideScores) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val lease = SportsRepository.acquireMatchCenter(leagueId)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                lease.close()
            }
        }
    }

    var selected by rememberSaveable(eventId, settings.hideScores) { mutableStateOf(MatchTab.OVERVIEW) }
    val tabs = if (settings.hideScores) listOf(MatchTab.OVERVIEW) else MatchTab.entries
    val tab = selected.takeIf { it in tabs } ?: MatchTab.OVERVIEW
    val needExtras = tab == MatchTab.TIMELINE || tab == MatchTab.STATS || tab == MatchTab.LINEUPS
    var extras by remember(eventId, settings.hideScores, settings.scoreDelaySeconds) { mutableStateOf<GameExtras?>(null) }
    var extrasLoaded by remember(eventId, settings.hideScores, settings.scoreDelaySeconds) { mutableStateOf(false) }
    val latest by rememberUpdatedState(game)
    LaunchedEffect(lifecycle, active, needExtras, eventId, game?.state, game?.home?.score, game?.away?.score, settings.scoreDelaySeconds) {
        if (!active || !needExtras || game == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val current = latest ?: break
                extras = SportsRepository.matchCenterExtras(current)
                extrasLoaded = true
                if (current.state != GameState.LIVE && current.state != GameState.PRE) break
                delay(30_000)
            }
        }
    }
    val table = if (tab == MatchTab.TABLE && game != null) rememberMatchCenterTable(game, settings.scoreDelaySeconds, active) else null

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = NuvioTokens.Space.s16, end = NuvioTokens.Space.s4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.livetv_sports_match_center), style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
                game?.let {
                    Text(it.title, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(Res.string.action_close), tint = tokens.colors.textPrimary)
            }
        }
        Row(
            Modifier.fillMaxWidth().selectableGroup().horizontalScroll(rememberScrollState()).padding(horizontal = NuvioTokens.Space.s12),
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
        ) {
            tabs.forEach { option ->
                val isSelected = tab == option
                Text(
                    stringResource(option.label),
                    modifier = Modifier.clip(tokens.shapes.compactCard)
                        .background(if (isSelected) tokens.colors.surface else tokens.colors.background)
                        .selectable(selected = isSelected, role = Role.Tab, onClick = { selected = option })
                        .padding(horizontal = NuvioTokens.Space.s10, vertical = NuvioTokens.Space.s12),
                    color = if (isSelected) tokens.colors.textPrimary else tokens.colors.textSecondary,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
        key(tab) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s10),
                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
            ) {
                if (game == null) {
                    item { MatchCenterMessage(Res.string.livetv_sports_match_loading) }
                } else when (tab) {
                    MatchTab.OVERVIEW -> item { MatchCenterOverview(game, settings.hideScores, use24h) }
                    MatchTab.TIMELINE -> {
                        val incidents = extras?.incidents.orEmpty()
                        if (incidents.isEmpty()) item {
                            MatchCenterMessage(if (extrasLoaded) Res.string.livetv_sports_match_timeline_empty else Res.string.livetv_sports_match_loading)
                        } else mobileMatchTimelineItems(incidents)
                    }
                    MatchTab.STATS -> item {
                        val stats = extras?.takeIf { it.stats.isNotEmpty() }
                        if (stats != null) StatsPanel(stats, game.away, game.home)
                        else MatchCenterMessage(if (extrasLoaded) Res.string.livetv_sports_match_stats_empty else Res.string.livetv_sports_match_loading)
                    }
                    MatchTab.LINEUPS -> item {
                        val lineups = extras?.takeIf { it.lineups.isNotEmpty() }
                        if (lineups != null) LineupsPanel(lineups)
                        else MatchCenterMessage(if (extrasLoaded) Res.string.livetv_sports_match_lineups_empty else Res.string.livetv_sports_match_loading)
                    }
                    MatchTab.TABLE -> {
                        val standings = table?.standings?.takeIf { it.table.groups.any { g -> g.rows.isNotEmpty() } }
                        if (standings != null) matchCenterStandingsItems(standings, game)
                        else item {
                            MatchCenterMessage(if (table?.loaded == true) Res.string.livetv_sports_match_table_empty else Res.string.livetv_sports_match_table_loading)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchCenterOverview(game: SportsEvent, hideScores: Boolean, use24h: Boolean) {
    val tokens = MaterialTheme.nuvio
    val league = SportsCatalog.league(game.leagueId)
    val sides = game.ordered(league?.sport ?: Sport.OTHER)
    if (sides.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().clip(tokens.shapes.card).background(tokens.colors.surface).padding(NuvioTokens.Space.s12),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            sides.forEach { side ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                    TeamLogo(side.team, 26.dp)
                    Text(side.rankedName, Modifier.weight(1f), color = tokens.colors.textPrimary,
                        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!hideScores && game.hasScore) Text(side.score.orEmpty(), color = tokens.colors.textPrimary,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    Text(
        listOfNotNull(league?.name, cornerStatus(game, use24h, hideScores).takeIf { it.isNotBlank() }).joinToString(" · "),
        Modifier.padding(top = NuvioTokens.Space.s8),
        color = tokens.colors.textSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
    game.situation?.takeUnless { hideScores }?.let {
        Text(it, Modifier.padding(top = NuvioTokens.Space.s6), color = tokens.colors.textPrimary, style = MaterialTheme.typography.bodySmall)
    }
}

internal fun LazyListScope.mobileMatchTimelineItems(incidents: List<MatchIncident>) {
    items(incidents.asReversed(), key = { "match-incident:${it.id}" }) { incident ->
        val tokens = MaterialTheme.nuvio
        val label = when (incident.kind) {
            MatchIncidentKind.SCORE -> Res.string.livetv_sports_match_incident_score
            MatchIncidentKind.SUBSTITUTION -> Res.string.livetv_sports_match_incident_substitution
            MatchIncidentKind.YELLOW_CARD -> Res.string.livetv_sports_match_incident_yellow_card
            MatchIncidentKind.RED_CARD -> Res.string.livetv_sports_match_incident_red_card
            MatchIncidentKind.CARD -> Res.string.livetv_sports_match_incident_card
            MatchIncidentKind.INJURY -> Res.string.livetv_sports_match_incident_injury
            MatchIncidentKind.TACTICAL_CHANGE -> Res.string.livetv_sports_match_incident_tactical_change
        }
        Column(
            Modifier.fillMaxWidth().clip(tokens.shapes.compactCard).background(tokens.colors.surface).padding(NuvioTokens.Space.s8),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6)) {
                if (incident.clock.isNotBlank()) Text(incident.clock, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
                Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
                incident.teamAbbr?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted, maxLines = 1) }
            }
            if (incident.text.isNotBlank()) Text(incident.text, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary)
        }
    }
}

private data class TableState(val standings: MatchCenterStandings? = null, val loaded: Boolean = false)

private data class LeagueScore(val id: String, val state: GameState, val away: String?, val home: String?)

@Composable
private fun rememberMatchCenterTable(game: SportsEvent, scoreDelaySeconds: Int, active: Boolean): TableState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val leagueScores = remember(game.leagueId) {
        SportsRepository.events.map { events ->
            val cutoff = LiveTvClock.nowMs() - 6 * 60 * 60_000L
            events.asSequence().filter {
                it.leagueId == game.leagueId && (it.state == GameState.LIVE ||
                    (it.state == GameState.POST && it.hasScore && (it.endMs ?: it.startMs) >= cutoff))
            }.map { LeagueScore(it.id, it.state, it.away?.score, it.home?.score) }.toList()
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }
    val scores by leagueScores.collectAsStateWithLifecycle(initialValue = emptyList())
    val latestScores by rememberUpdatedState(scores)
    val latestMatch by rememberUpdatedState(game)
    var table by remember(game.id, scoreDelaySeconds) { mutableStateOf(TableState()) }
    LaunchedEffect(lifecycle, game.id, scoreDelaySeconds, active) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val revision = latestScores to latestMatch.state
                table = TableState(SportsRepository.matchCenterStandings(latestMatch), loaded = true)
                // Wait for a score change without canceling an unfinished initial table fetch.
                withTimeoutOrNull(20_000L) { snapshotFlow { latestScores to latestMatch.state }.first { it != revision } }
            }
        }
    }
    return table
}

private fun LazyListScope.matchCenterStandingsItems(standings: MatchCenterStandings, game: SportsEvent) {
    val table = standings.table
    val teamIds = game.sides.mapTo(HashSet()) { it.team.id }
    val groups = table.groups.filter { group -> group.rows.any { it.id in teamIds } }.ifEmpty { table.groups }
    item {
        val tokens = MaterialTheme.nuvio
        Text(stringResource(if (standings.projected) Res.string.livetv_sports_match_table_projected else Res.string.livetv_sports_match_table_official),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
        if (standings.projected) MatchCenterMessage(Res.string.livetv_sports_match_table_projection_hint)
    }
    groups.forEach { group ->
        item {
            val tokens = MaterialTheme.nuvio
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(group.name, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                    color = tokens.colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                table.columns.forEach { TableValue(it.label) }
            }
        }
        items(group.rows) { row ->
            val tokens = MaterialTheme.nuvio
            val marked = row.id in teamIds
            val weight = if (marked) FontWeight.Bold else FontWeight.Normal
            Row(
                Modifier.fillMaxWidth().heightIn(min = 28.dp).clip(tokens.shapes.compactCard)
                    .background(if (marked) tokens.colors.accent.copy(alpha = 0.14f) else tokens.colors.surface),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.pos.toString(), Modifier.width(24.dp), style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted, textAlign = TextAlign.Center)
                Text(row.shortName.ifBlank { row.name }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    fontWeight = weight, color = tokens.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                table.columns.forEach { TableValue(row.values[it.key] ?: "–", weight) }
            }
        }
    }
}

@Composable
private fun TableValue(value: String, weight: FontWeight = FontWeight.Medium) {
    val tokens = MaterialTheme.nuvio
    Text(value, Modifier.width(28.dp), style = MaterialTheme.typography.labelSmall, fontWeight = weight,
        color = tokens.colors.textPrimary, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun MatchCenterMessage(message: StringResource) {
    Text(stringResource(message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.nuvio.colors.textSecondary)
}
