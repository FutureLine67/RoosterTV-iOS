package com.nuvio.app.features.livetv.ui.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.multiview.PlatformMultiviewSurface
import com.nuvio.app.features.livetv.multiview.isMultiviewSupported
import com.nuvio.app.features.livetv.multiview.rememberMultiviewPlayer
import com.nuvio.app.features.livetv.sports.probe.SportsChannelChecks
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.sports_channel_preview_fullscreen
import org.jetbrains.compose.resources.stringResource

private enum class PreviewExit { CLOSE, FULLSCREEN, ABANDONED }

private class PreviewSession {
    val exit = CompletableDeferred<PreviewExit>()
    val finished = CompletableDeferred<Unit>()
    var started = false
    var ownsPreview = false
    var suppressCallbacks = false

    fun abandon() {
        suppressCallbacks = true
        exit.complete(PreviewExit.ABANDONED)
    }
}

// Accessed on the UI dispatcher. A replacement waits until the previous player and
// provider preparation coroutine have closed.
private val previewSessions = mutableSetOf<PreviewSession>()
private val previewLease = Mutex()

/** Close the preview before a different screen starts its own playback. */
internal suspend fun stopSportsChannelPreview() {
    if (previewSessions.isEmpty()) return
    withContext(Dispatchers.Main.immediate) {
        val sessions = previewSessions.toList()
        sessions.forEach { it.abandon() }
        sessions.forEach { it.finished.await() }
    }
}

@Composable
internal fun SportsChannelPreview(
    eventId: String,
    channel: LiveChannel,
    active: Boolean,
    mayPlayChannel: (LiveChannel) -> Boolean,
    onFullscreen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isMultiviewSupported) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var resumedGeneration by remember(lifecycle) { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        var wasPaused = !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) wasPaused = true
            if (event == Lifecycle.Event.ON_RESUME && wasPaused) {
                wasPaused = false
                resumedGeneration++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (!active || !LocalScreenActive.current ||
        !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) || !mayPlayChannel(channel)
    ) return

    key(eventId, channel, resumedGeneration) {
        val session = remember { PreviewSession() }
        val profileId = remember { ProfileRepository.activeProfileId }
        val currentPermission by rememberUpdatedState(mayPlayChannel)
        fun permitted(selected: LiveChannel): Boolean = !session.exit.isCompleted &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && currentPermission(selected)
        val player = rememberMultiviewPlayer(
            mayPlayChannel = ::permitted,
            beforePrepare = { selected ->
                if (!permitted(selected)) false else {
                    session.ownsPreview = true
                    SportsChannelChecks.pauseForPreview(eventId, selected.key)
                    permitted(selected)
                }
            },
        )
        val state by player.state.collectAsStateWithLifecycle()
        val close by rememberUpdatedState(onClose)
        val fullscreen by rememberUpdatedState(onFullscreen)
        DisposableEffect(session, lifecycle) {
            previewSessions += session
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    session.abandon()
                    // Prevent the Multiview lifecycle observer from restarting this instance
                    // on a fast app return. The next preview acquires its own lease.
                    player.release()
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                session.abandon()
                player.release()
                if (!session.started) {
                    previewSessions -= session
                    session.finished.complete(Unit)
                }
            }
        }
        LaunchedEffect(session) {
            session.started = true
            val action = try {
                previewLease.withLock {
                    try {
                        if (session.exit.isCompleted) return@withLock session.exit.await()
                        coroutineScope {
                            val playback = launch {
                                if (!permitted(channel)) {
                                    session.abandon()
                                    return@launch
                                }
                                player.play(channel)
                                player.setMuted(false)
                                player.state.collect {
                                    if (!session.ownsPreview || session.exit.isCompleted) return@collect
                                    val format = player.state.value
                                    val ready = format.hasRenderedVideoFrame && format.isPlaying && !format.isLoading &&
                                        format.error == null
                                    SportsChannelChecks.updatePreview(eventId, channel.key, ready)
                                    if (ready && format.videoWidth > 0 && format.videoHeight > 0) {
                                        SportsChannelChecks.rememberPlayback(
                                            profileId, channel, format.videoWidth, format.videoHeight, format.videoFrameRate
                                        )
                                    }
                                }
                            }
                            try {
                                session.exit.await().also { exit ->
                                    if (exit == PreviewExit.FULLSCREEN) SportsChannelChecks.stopAndJoin(eventId)
                                }
                            } finally {
                                playback.cancel()
                            }
                        }
                    } finally {
                        withContext(NonCancellable) {
                            player.releaseAndJoin()
                            if (session.ownsPreview) SportsChannelChecks.clearPreview(eventId, channel.key)
                        }
                    }
                }
            } finally {
                previewSessions -= session
                session.finished.complete(Unit)
            }
            if (!session.suppressCallbacks) {
                when (action) {
                    PreviewExit.CLOSE -> close()
                    PreviewExit.FULLSCREEN -> fullscreen()
                    PreviewExit.ABANDONED -> Unit
                }
            }
        }

        Column(modifier = modifier.fillMaxWidth()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height((maxWidth * (9f / 16f)).coerceAtMost(320.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    PlatformMultiviewSurface(player, Modifier.fillMaxSize())
                    if (state.error != null) {
                        Text(
                            text = state.error.orEmpty(),
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(NuvioTokens.Space.s12),
                        )
                    } else if (!state.hasRenderedVideoFrame || state.isLoading || state.isReconnecting) {
                        NuvioLoadingIndicator()
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
            ) {
                Text(
                    text = channel.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.nuvio.colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { session.exit.complete(PreviewExit.FULLSCREEN) }) {
                    Text(stringResource(Res.string.sports_channel_preview_fullscreen))
                }
                TextButton(onClick = { session.exit.complete(PreviewExit.CLOSE) }) {
                    Text(stringResource(Res.string.action_close))
                }
            }
        }
    }
}
