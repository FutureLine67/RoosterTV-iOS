package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.sports.GameExtras
import com.nuvio.app.features.livetv.sports.Side
import com.nuvio.app.features.livetv.sports.SportsAthleteCard
import com.nuvio.app.features.livetv.sports.sportsTopPlayerCards
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.sports_roster_other_players
import nuvio.composeapp.generated.resources.sports_roster_top_performer
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SportsTopPlayers(extras: GameExtras, sides: List<Side>) {
    val cards = remember(extras, sides) { sportsTopPlayerCards(extras, sides) }
    var picked by remember(sides.map { it.team.key }) { mutableStateOf<SportsAthleteCard?>(null) }
    SportsTopPlayersContent(cards) { picked = it }
    picked?.let { card -> SportsAthleteProfileSheet(card.team, card.player, card.line) { picked = null } }
}

/** Bounded touch cards live inside the game's existing scrolling panel. */
@Composable
internal fun SportsTopPlayersContent(cards: List<SportsAthleteCard>, onPick: (SportsAthleteCard) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        cards.forEachIndexed { index, card ->
            if (card.other && cards.getOrNull(index - 1)?.other != true) Text(stringResource(Res.string.sports_roster_other_players),
                style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted)
            Row(Modifier.fillMaxWidth().clip(tokens.shapes.compactCard).background(if (card.top) tokens.colors.surfaceElevated else tokens.colors.surface)
                .clickable { onPick(card) }.padding(NuvioTokens.Space.s10), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
                SportsPlayerPhoto(card.player, if (card.top) 56.dp else 44.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                    if (card.top) Text(stringResource(Res.string.sports_roster_top_performer), style = MaterialTheme.typography.labelSmall, color = tokens.colors.accent)
                    Text(card.player.name, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary, fontWeight = FontWeight.SemiBold)
                    card.team?.let { Text(it.name, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted) }
                    Text(card.line, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
                }
            }
        }
    }
}
