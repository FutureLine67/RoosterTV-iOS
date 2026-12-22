package com.nuvio.app.features.player

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.connect.ConnectCutoverHooks
import com.nuvio.app.connect.ConnectLocalPlaybackGate
import com.nuvio.app.connect.ConnectTransferContent
import com.nuvio.app.connect.ConnectTransferItem
import com.nuvio.app.connect.LocalConnectController
import com.nuvio.app.connect.connectMediaSourceOrNull
import com.nuvio.app.connect.connectSafeId
import com.nuvio.app.connect.connectTransferItemForMeta
import com.nuvio.app.connect.rememberConnectViewerFor
import kotlinx.coroutines.launch

/** Play on TV / Remote entry on the player surface. Captures the current item and position on tap. */
@Composable
internal fun PlayerScreenRuntime.RenderConnectButton(modifier: Modifier = Modifier) {
    RegisterConnectLocalPlayback()
    val controller = LocalConnectController.current ?: return
    val state by controller.state.collectAsStateWithLifecycle()
    val viewer = rememberConnectViewerFor(controller)
    val scope = rememberCoroutineScope()
    if (state.hostOpen) return
    OutlinedButton(
        onClick = {
            val currentViewer = viewer
            val item = currentConnectTransferItem()
            if (currentViewer == null || item == null) {
                controller.openHost()
                if (!state.isGuest) scope.launch { controller.loadDevices() }
            } else {
                scope.launch { controller.stageTransfer(currentViewer, item) }
            }
        },
        modifier = modifier,
    ) { Text("Rooster TV") }
}

@Composable
private fun PlayerScreenRuntime.RegisterConnectLocalPlayback() {
    val controller = playerController
    DisposableEffect(controller) {
        if (controller != null) {
            val owner = Any()
            var resumeOnRestore = false
            ConnectLocalPlaybackGate.register(
                owner,
                ConnectCutoverHooks(
                    release = {
                        resumeOnRestore = shouldPlay || playbackSnapshot.isPlaying
                        shouldPlay = false
                        controller.pause()
                    },
                    restore = {
                        if (resumeOnRestore) {
                            shouldPlay = true
                            controller.play()
                        }
                        resumeOnRestore = false
                    },
                ),
            )
            onDispose { ConnectLocalPlaybackGate.unregister(owner) }
        } else {
            onDispose { }
        }
    }
}

private fun PlayerScreenRuntime.currentConnectTransferItem(): ConnectTransferItem? {
    val resolvedUrl = p2pResolvedSourceUrl ?: activeSourceUrl
    val mediaSource = connectMediaSourceOrNull(resolvedUrl, activeSourceHeaders, activeStreamType)
    if (isLiveTv) {
        val station = connectSafeId(activeVideoId ?: parentMetaId, 128)
        val preview = liveTitleOr(title).take(256).ifBlank { null }
        return ConnectTransferItem(
            content = ConnectTransferContent(kind = "live", stationId = station),
            mediaSource = mediaSource,
            positionMs = 0L,
            previewTitle = preview,
        )
    }
    val type = if (activeSeasonNumber != null && activeEpisodeNumber != null) "series" else "movie"
    return connectTransferItemForMeta(
        type = type,
        videoId = activeVideoId ?: parentMetaId,
        parentMetaId = parentMetaId,
        title = title,
        seasonNumber = activeSeasonNumber,
        episodeNumber = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle,
        positionMs = playbackSnapshot.positionMs,
        mediaSource = mediaSource,
    )
}
