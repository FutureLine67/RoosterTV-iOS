package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchstats.WatchStatsBreakdown
import com.nuvio.app.features.watchstats.WatchStatsRange
import com.nuvio.app.features.watchstats.WatchStatsRepository
import com.nuvio.app.features.watchstats.WatchStatsSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WatchStatsSettingsRow(isTablet: Boolean) {
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val profile = profileState.activeProfile ?: return
    var showStats by remember(profile.userId, profile.id, profile.profileIndex) { mutableStateOf(false) }

    SettingsGroup(isTablet = isTablet) {
        SettingsNavigationRow(
            title = stringResource(Res.string.watch_stats_title),
            description = stringResource(Res.string.watch_stats_settings_description),
            isTablet = isTablet,
            onClick = { showStats = true },
        )
    }

    if (showStats) {
        WatchStatsDialog(profile, isTablet, onDismiss = { showStats = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchStatsDialog(profile: NuvioProfile, isTablet: Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val trackingEnabled by WatchStatsRepository.trackingEnabled.collectAsStateWithLifecycle()
    val revision by WatchStatsRepository.revisions.collectAsStateWithLifecycle()
    var range by remember { mutableStateOf(WatchStatsRange.TODAY) }
    var busy by remember { mutableStateOf(false) }
    var changeFailed by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val summary by key(range) {
        produceState<Result<WatchStatsSummary>?>(null, revision) {
            value = try {
                Result.success(WatchStatsRepository.summary(profile.profileIndex, range))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    fun applyChange(operation: suspend () -> Unit) {
        val active = ProfileRepository.state.value.activeProfile ?: return
        if (busy || active.profileIndex != profile.profileIndex || active.id != profile.id || active.userId != profile.userId) return
        busy = true
        changeFailed = false
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                changeFailed = true
            } finally {
                busy = false
                confirmClear = false
            }
        }
    }

    DialogSurface(
        onDismissRequest = { if (!busy) onDismiss() },
        title = stringResource(Res.string.watch_stats_title),
        message = profile.name.ifBlank { null },
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsSwitchRow(
                title = stringResource(Res.string.watch_stats_tracking),
                description = stringResource(Res.string.watch_stats_tracking_description),
                checked = trackingEnabled,
                enabled = !busy,
                isTablet = isTablet,
                horizontalPadding = 0.dp,
                onCheckedChange = { enabled -> applyChange { WatchStatsRepository.setTrackingEnabled(enabled) } },
            )
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WatchStatsRange.entries.forEach { period ->
                    FilterChip(
                        selected = period == range,
                        onClick = { range = period },
                        label = {
                            Text(stringResource(when (period) {
                                WatchStatsRange.TODAY -> Res.string.watch_stats_today
                                WatchStatsRange.THIS_WEEK -> Res.string.watch_stats_this_week
                                WatchStatsRange.ALL_TIME -> Res.string.watch_stats_all_time
                            }))
                        },
                    )
                }
            }
            val loaded = summary
            when {
                loaded == null -> NuvioLoadingIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                loaded.isFailure -> Text(stringResource(Res.string.watch_stats_load_failed))
                else -> WatchStatsResults(loaded.getOrThrow())
            }
            if (changeFailed) {
                Text(stringResource(Res.string.watch_stats_update_failed), color = MaterialTheme.colorScheme.error)
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.watch_stats_clear),
                enabled = !busy,
                onClick = { confirmClear = true },
            )
            DialogButton(
                text = stringResource(Res.string.action_close),
                enabled = !busy,
                style = DialogButtonStyle.Primary,
                onClick = onDismiss,
            )
        }
    }

    NuvioStatusModal(
        title = stringResource(Res.string.watch_stats_clear_title),
        message = stringResource(Res.string.watch_stats_clear_description),
        isVisible = confirmClear,
        isBusy = busy,
        destructive = true,
        confirmText = stringResource(Res.string.action_clear),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = { applyChange { WatchStatsRepository.clear(profile.profileIndex) } },
        onDismiss = { confirmClear = false },
    )
}

@Composable
private fun WatchStatsResults(summary: WatchStatsSummary) {
    val total = summary.liveMillis + summary.onDemandMillis
    if (total == 0L && summary.moviePlays == 0L && summary.episodePlays == 0L && summary.channels.isEmpty()) {
        Text(stringResource(Res.string.watch_stats_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    Text(stringResource(Res.string.watch_stats_total), style = MaterialTheme.typography.titleSmall)
    Text(watchStatsDuration(total), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
    WatchStatsValue(stringResource(Res.string.watch_stats_live), watchStatsDuration(summary.liveMillis))
    WatchStatsValue(stringResource(Res.string.watch_stats_on_demand), watchStatsDuration(summary.onDemandMillis))
    WatchStatsValue(stringResource(Res.string.watch_stats_movies), summary.moviePlays.toString())
    WatchStatsValue(stringResource(Res.string.watch_stats_episodes), summary.episodePlays.toString())
    WatchStatsRanking(stringResource(Res.string.watch_stats_channels), summary.channels)
    WatchStatsRanking(stringResource(Res.string.watch_stats_genres), summary.genres)
}

@Composable
private fun WatchStatsRanking(title: String, rows: List<WatchStatsBreakdown>) {
    if (rows.isEmpty()) return
    HorizontalDivider()
    Text(title, style = MaterialTheme.typography.titleMedium)
    rows.take(5).forEach { row -> WatchStatsValue(row.name, watchStatsDuration(row.durationMillis)) }
}

@Composable
private fun WatchStatsValue(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, textAlign = TextAlign.End, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun watchStatsDuration(millis: Long): String {
    val seconds = millis / 1_000L
    val minutes = seconds / 60L
    return when {
        minutes >= 60L -> stringResource(Res.string.watch_stats_duration_hours_minutes, minutes / 60L, minutes % 60L)
        minutes > 0L -> stringResource(Res.string.watch_stats_duration_minutes, minutes)
        else -> stringResource(Res.string.watch_stats_duration_seconds, seconds)
    }
}
