package com.nuvio.app.features.livetv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.*
import com.nuvio.app.features.livetv.data.LiveTvPreferences
import com.nuvio.app.features.livetv.data.LiveTvRepository
import com.nuvio.app.features.livetv.data.VideoPlaying
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.record.LiveTvRecorder
import com.nuvio.app.features.livetv.record.RecordingOptimizationPlatform
import com.nuvio.app.features.livetv.sports.probe.*
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** One native dialog owns the explicit station check; opening or scrolling is passive. */
@Composable
internal fun GuideStationChecksDialog(anchor: LiveChannel, onDismiss: () -> Unit, onPlay: (LiveChannel) -> Unit) {
    val profile by LiveTvPreferences.activeProfile.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val checks = remember(profile, anchor.key) { GuideStationChecks(scope, profile, anchor.key, CurrentGuideStationProbeHost(anchor.key)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalScreenActive.current
    DisposableEffect(checks) { onDispose { checks.close() } }
    LaunchedEffect(checks, lifecycle, active) {
        checks.setVisible(false)
        if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            checks.setVisible(true)
            try { while (true) { checks.refresh(); delay(500) } } finally { checks.setVisible(false) }
        }
    }
    LaunchedEffect(checks, lifecycle, active) {
        fun <T> Flow<T>.signals(): Flow<Unit> = map { Unit }
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        launch {
            merge(LiveTvPreferences.activeProfile.signals(), ProfileRepository.state.signals(),
                LiveTvPreferences.settings.signals(), LiveTvPreferences.userState.signals(), LiveTvPreferences.playlists.signals(),
                LiveTvRepository.channels.signals(), LiveTvRepository.displayChannels.signals(), LiveTvViewState.list.signals(),
                VideoPlaying.open.signals(), LiveTvRecorder.recordings.signals(), LiveTvRecorder.writerCount.signals(),
                RecordingOptimizationPlatform.foreground.signals(), LiveChannelProbeLease.mediaReaders.signals(),
                com.nuvio.app.features.livetv.parental.ParentalControls.unlocked.signals()
            ).collect { checks.refresh() }
        }
        sportsProbeTransportChanges { scope.launch { checks.transportChanged() } }
        }
    }
    GuideStationChecksContent(anchor.name, checks, onDismiss, onPlay)
}

@Composable
internal fun GuideStationChecksContent(title: String, checks: GuideStationChecks, onDismiss: () -> Unit, onPlay: (LiveChannel) -> Unit) {
    val state by checks.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var selecting by remember { mutableStateOf(false) }
    val close = { checks.close(); onDismiss() }
    DialogSurface(onDismissRequest = close, title = title) {
        Text(stringResource(Res.string.livetv_guide_check_intro), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(Res.string.livetv_guide_check_limit, GuideStationChecks.MAX_FEEDS), style = MaterialTheme.typography.bodySmall)
        if (state.deferred) Text(stringResource(Res.string.livetv_guide_check_deferred), style = MaterialTheme.typography.bodySmall)
        if (state.rows.size < 2) Text(stringResource(Res.string.livetv_guide_check_no_alternatives), style = MaterialTheme.typography.bodyMedium)
        else LazyColumn(Modifier.heightIn(max = 340.dp)) {
            items(state.rows, key = { it.channel.key }) { row ->
                val result = row.result
                val status = stringResource(when (result?.status) {
                    SportsProbeStatus.WORKING -> Res.string.livetv_guide_check_working
                    SportsProbeStatus.CHECKING, SportsProbeStatus.QUEUED -> Res.string.livetv_guide_check_checking
                    SportsProbeStatus.UNAVAILABLE -> Res.string.sports_channel_check_unavailable
                    SportsProbeStatus.UNVERIFIED -> Res.string.sports_channel_check_unverified
                    SportsProbeStatus.PROTECTED -> Res.string.sports_channel_check_protected
                    SportsProbeStatus.DEFERRED -> Res.string.livetv_guide_check_deferred
                    null -> Res.string.livetv_guide_check_unchecked
                })
                val measured = result?.takeIf { it.width > 0 && it.height > 0 }?.let {
                    "${it.width}×${it.height}" + if (it.frameRate > 0) " · ${it.frameRate.roundToInt()} fps" else ""
                }
                DialogOption(text = row.channel.name, description = listOfNotNull(row.channel.sourceName.takeIf(String::isNotBlank), status, measured).joinToString(" · "),
                    selected = false, enabled = !selecting && !state.deferred && result?.status == SportsProbeStatus.WORKING,
                    onClick = {
                        if (!selecting) {
                            selecting = true
                            scope.launch {
                                try {
                                    checks.select(row.channel.key)?.let { selected -> checks.close(); onDismiss(); onPlay(selected) }
                                } finally { selecting = false }
                            }
                        }
                    })
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_close), onClick = close)
            DialogButton(text = stringResource(Res.string.livetv_guide_check_action), enabled = state.canCheck && !selecting,
                loading = state.checking, onClick = { checks.checkAlternatives() })
        }
    }
}

/** Multiview's native panes wait for check retirement, then keep their admission until their
 * active owner leaves. Root/B integrates the returned flag only at native pane preparation. */
@Composable
internal fun rememberLiveProbePlaybackAdmission(active: Boolean): Boolean {
    val ready by produceState(false, active) {
        value = false
        if (active) LiveChannelProbeLease.withMediaReader {
            value = true
            try { awaitCancellation() } finally { value = false }
        }
    }
    return ready
}
