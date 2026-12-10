package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.sports.SportsPlayer
import com.nuvio.app.features.livetv.sports.SportsPlayerRepository
import com.nuvio.app.features.livetv.sports.SportsPlayers
import com.nuvio.app.features.livetv.sports.SportsRoster
import com.nuvio.app.features.livetv.sports.TeamInfo
import kotlinx.coroutines.CancellationException
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.sports_roster_age
import nuvio.composeapp.generated.resources.sports_roster_height
import nuvio.composeapp.generated.resources.sports_roster_others
import nuvio.composeapp.generated.resources.sports_roster_profile
import nuvio.composeapp.generated.resources.sports_roster_this_game
import nuvio.composeapp.generated.resources.sports_roster_unavailable
import nuvio.composeapp.generated.resources.sports_roster_weight
import org.jetbrains.compose.resources.stringResource

internal data class SportsRosterState(val loading: Boolean = true, val roster: SportsRoster? = null)

/** The visible screen owns its request; stopping, leaving or changing profile cancels its waiter. */
@Composable
internal fun rememberSportsRoster(team: TeamInfo?, expectedProfile: Int? = null): SportsRosterState {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    // Capture the effect key's value now. A delegated State read inside the producer can
    // observe a new profile before recomposition cancels the old team's request.
    val requestProfile = profile
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    var state by remember(team, requestProfile, expectedProfile) { mutableStateOf(SportsRosterState(loading = team != null)) }
    LaunchedEffect(team, requestProfile, expectedProfile, lifecycle, active) {
        if (team == null || !active || expectedProfile != null && expectedProfile != requestProfile ||
            requestProfile != LiveTvPreferences.activeProfile.value) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (requestProfile != LiveTvPreferences.activeProfile.value) return@repeatOnLifecycle
            try {
                val roster = SportsPlayerRepository.roster(team, requestProfile)
                if (requestProfile == LiveTvPreferences.activeProfile.value) state = SportsRosterState(false, roster)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (requestProfile == LiveTvPreferences.activeProfile.value) state = SportsRosterState(false) }
        }
    }
    return state
}

/** Existing team sheet's nested roster page. Profile selection is held by that sheet. */
@Composable
internal fun SportsTeamPlayers(team: TeamInfo, selected: SportsPlayer?, onPick: (SportsPlayer) -> Unit, onBack: () -> Unit) {
    val openedProfile = remember(team) { LiveTvPreferences.activeProfile.value }
    val state = rememberSportsRoster(team, openedProfile)
    SportsRosterContent(team, state, selected, onPick, onBack)
}

@Composable
internal fun SportsRosterContent(team: TeamInfo, state: SportsRosterState, selected: SportsPlayer?, onPick: (SportsPlayer) -> Unit, onBack: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        SportsPlayerPageHeader(team.fullName.ifBlank { team.name }, onBack)
        if (selected != null) {
            Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(NuvioTokens.Space.s16)) {
                SportsPlayerDetail(selected, team)
            }
        } else if (state.loading) {
            Box(Modifier.fillMaxWidth().padding(NuvioTokens.Space.s24), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
        } else if (state.roster?.players.isNullOrEmpty()) {
            Text(stringResource(Res.string.sports_roster_unavailable), color = tokens.colors.textMuted,
                modifier = Modifier.padding(NuvioTokens.Space.s16), style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp)) {
                SportsPlayers.grouped(state.roster!!.players).forEach { (position, players) ->
                    item(key = "heading:${position.orEmpty()}") { Text(position ?: stringResource(Res.string.sports_roster_others),
                        style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted,
                        modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8)) }
                    items(players, key = { "player:${it.id.ifBlank { it.name }}" }) { player ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(player) }.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s10),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
                            SportsPlayerPhoto(player, 44.dp)
                            Column(Modifier.weight(1f)) {
                                Text(player.name, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary, fontWeight = FontWeight.SemiBold)
                                Text(listOfNotNull(player.number?.let { "#$it" }, player.position).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SportsPlayerPageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = NuvioTokens.Space.s4), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) }
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.nuvio.colors.textPrimary,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun SportsPlayerPhoto(player: SportsPlayer, size: Dp) {
    val tokens = MaterialTheme.nuvio
    Box(Modifier.size(size).clip(CircleShape).background(tokens.colors.surface), contentAlignment = Alignment.Center) {
        Text(player.initials(), style = MaterialTheme.typography.titleMedium, color = tokens.colors.textMuted)
        player.smallPhoto()?.let { AsyncImage(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
    }
}

@Composable
internal fun SportsPlayerDetail(player: SportsPlayer, team: TeamInfo?, thisGame: String? = null) {
    val tokens = MaterialTheme.nuvio
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s16)) {
            SportsPlayerPhoto(player, 80.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                Text(player.name, style = MaterialTheme.typography.titleLarge, color = tokens.colors.textPrimary, fontWeight = FontWeight.Bold)
                Text(listOfNotNull(player.number?.let { "#$it" }, player.position, team?.let { it.fullName.ifBlank { it.name } }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textMuted)
            }
        }
        val facts = listOfNotNull(player.country, player.age()?.let { stringResource(Res.string.sports_roster_age, it) },
            player.height?.let { stringResource(Res.string.sports_roster_height, it) }, player.weight?.let { stringResource(Res.string.sports_roster_weight, it) }, player.side)
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
        thisGame?.takeIf { it.isNotBlank() }?.let {
            Text(stringResource(Res.string.sports_roster_this_game), style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted)
            Text(it, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary, fontWeight = FontWeight.SemiBold)
        }
        player.bio?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SportsAthleteProfileSheet(team: TeamInfo?, fallback: SportsPlayer, thisGame: String, onDismiss: () -> Unit) {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val openedProfile = remember { profile }
    LaunchedEffect(profile) { if (profile != openedProfile) onDismiss() }
    val state = rememberSportsRoster(team, openedProfile)
    val known = SportsPlayers.rosterPlayer(state.roster, fallback.name)
    val player = known?.copy(number = known.number ?: fallback.number, position = known.position ?: fallback.position,
        photo = known.photo ?: fallback.photo) ?: fallback
    NuvioModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SportsPlayerPageHeader(stringResource(Res.string.sports_roster_profile), onDismiss)
        Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(NuvioTokens.Space.s16)) {
            SportsPlayerDetail(player, team, thisGame)
        }
    }
}
