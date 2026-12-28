package com.nuvio.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.connect.ConnectApiException
import com.nuvio.app.connect.ConnectMediaSource
import com.nuvio.app.connect.ConnectRuntime
import com.nuvio.app.connect.WirelessPlaybackDestination
import com.nuvio.app.connect.sanitized
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.party.PartyMedia
import com.nuvio.app.features.player.ExternalPlayerIntentResult
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.player.PlayerLaunchStore
import com.nuvio.app.features.player.PlayerScreen
import com.nuvio.app.features.player.resolveConnectNextHandoff
import com.nuvio.app.features.player.startWirelessPlayback
import com.nuvio.app.features.player.toConnectTransferIntent
import com.nuvio.app.features.watchprogress.ResumePromptRepository
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.PlayerRoute
import kotlinx.coroutines.launch

@Composable
internal fun PlayerDestination(
    route: PlayerRoute,
    navController: NuvioNavigator,
    externalPlayerId: String?,
    externalPlayerNotConfiguredText: String,
    externalPlayerFailedText: String,
    launchPreparedExternalPlayer: suspend (PlayerLaunch, ExternalPlayerIntentResult.Success) -> Boolean,
    openExternalStreamUrl: (String) -> Boolean,
    onOpenPartyMedia: (PartyMedia) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val onBack = rememberGuardedPopBackStack(navController, route)
    val launch = remember(route.launchId) { PlayerLaunchStore.get(route.launchId) }
    if (launch == null) {
        LaunchedEffect(route.launchId) {
            onBack()
        }
        Box(modifier = Modifier.fillMaxSize())
        return
    }
    val wirelessDestination = remember(route.launchId) { ConnectRuntime.selectedWirelessDestination() }
    if (wirelessDestination != null) {
        val latestOnBack by rememberUpdatedState(onBack)
        var wirelessError by remember(route.launchId) { mutableStateOf<String?>(null) }
        LaunchedEffect(route.launchId) {
            launch.videoId?.let { ResumePromptRepository.markPlayerEntered(it) }
            val error = launch.startWirelessPlayback(wirelessDestination) { latestOnBack() }
            wirelessError = error
            if (error == null && wirelessDestination == WirelessPlaybackDestination.Chromecast) {
                latestOnBack()
            }
        }
        Box(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                val error = wirelessError
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { latestOnBack() }) { Text("Back") }
                } else {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Opening on your TV…")
                }
            }
        }
        return
    }
    LaunchedEffect(launch.videoId) {
        launch.videoId?.let { ResumePromptRepository.markPlayerEntered(it) }
    }
    DisposableEffect(launch.videoId, launch.parentMetaId, launch.contentType, launch.title, launch.seasonNumber, launch.episodeNumber) {
        val isEpisode = launch.seasonNumber != null && launch.episodeNumber != null
        val isLive = launch.contentType.orEmpty() in setOf("live", "livetv")
        val content = when {
            isLive -> com.nuvio.app.connect.ConnectContent(
                kind = "live",
                stationId = launch.videoId ?: launch.parentMetaId,
                feed = "main",
            ).sanitized()
            isEpisode -> com.nuvio.app.connect.ConnectContent(
                kind = "episode",
                catalogId = launch.parentMetaId,
                videoId = launch.videoId ?: "${launch.parentMetaId}:${launch.seasonNumber}:${launch.episodeNumber}",
                season = launch.seasonNumber,
                episode = launch.episodeNumber,
            ).sanitized()
            else -> com.nuvio.app.connect.ConnectContent(
                kind = "movie",
                catalogId = launch.parentMetaId,
                videoId = launch.videoId ?: launch.parentMetaId,
            ).sanitized()
        }
        com.nuvio.app.connect.ConnectPlaybackBridge.update(
            com.nuvio.app.connect.ConnectLocalPlayback(
                content = content,
                title = launch.title,
                positionMs = launch.initialPositionMs,
                playing = false,
                mediaRef = launch.videoId ?: launch.parentMetaId,
            ),
        )
        onDispose { com.nuvio.app.connect.ConnectPlaybackBridge.clear() }
    }
    // Full handoff: while this phone is connected to a TV, opening the phone player sends the
    // item to the TV instead of starting a local decoder. A failed handoff stays on this screen;
    // it never starts local playback while handoff is on.
    val connectUi by ConnectRuntime.controller.ui.collectAsState()
    val handoffReceiverName = connectUi.selectedReceiver?.name?.takeIf { it.isNotBlank() } ?: "the TV"
    var handoffError by remember(route.launchId) { mutableStateOf<String?>(null) }
    var handoffRetry by remember(route.launchId) { mutableIntStateOf(0) }
    if (connectUi.handoffActive) {
        val latestOnBack by rememberUpdatedState(onBack)
        LaunchedEffect(route.launchId, handoffRetry) {
            handoffError = null
            val nextHandoff = launch.resolveConnectNextHandoff()
            val failure = ConnectRuntime.sendHandoff(
                intent = launch.toConnectTransferIntent().copy(next = nextHandoff?.next),
                source = ConnectMediaSource(url = launch.sourceUrl, headers = launch.sourceHeaders),
                nextSource = nextHandoff?.source,
            )
            if (failure == null) {
                NuvioToastController.show("Playing on $handoffReceiverName.")
                latestOnBack()
            } else {
                val message = (failure as? ConnectApiException)?.message
                    ?: "The TV could not start this item. Try again."
                NuvioToastController.show(message)
                ConnectRuntime.controller.reportError(message)
                handoffError = message
            }
        }
        Box(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                val error = handoffError
                if (error == null) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Sending to $handoffReceiverName...",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Handoff is on. The TV will play this item.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Text(
                        error,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Handoff is on. Playback stays on $handoffReceiverName.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { handoffRetry += 1 }) { Text("Try again") }
                        OutlinedButton(onClick = { latestOnBack() }) { Text("Back") }
                    }
                }
            }
        }
        return
    }
    PlayerScreen(
        profileId = launch.profileId,
        title = launch.title,
        sourceUrl = launch.sourceUrl,
        sourceAudioUrl = launch.sourceAudioUrl,
        sourceHeaders = launch.sourceHeaders,
        stalkerMediaPolicy = launch.stalkerMediaPolicy,
        sourceResponseHeaders = launch.sourceResponseHeaders,
        externalSubtitles = launch.externalSubtitles,
        streamType = launch.streamType,
        logo = launch.logo,
        poster = launch.poster,
        background = launch.background,
        seasonNumber = launch.seasonNumber,
        episodeNumber = launch.episodeNumber,
        episodeTitle = launch.episodeTitle,
        episodeThumbnail = launch.episodeThumbnail,
        streamTitle = launch.streamTitle,
        streamSubtitle = launch.streamSubtitle,
        initialBingeGroup = launch.bingeGroup,
        pauseDescription = launch.pauseDescription,
        providerName = launch.providerName,
        providerAddonId = launch.providerAddonId,
        contentType = launch.contentType,
        videoId = launch.videoId,
        parentMetaId = launch.parentMetaId,
        parentMetaType = launch.parentMetaType,
        torrentInfoHash = launch.torrentInfoHash,
        torrentFileIdx = launch.torrentFileIdx,
        torrentFilename = launch.torrentFilename,
        torrentTrackers = launch.torrentTrackers,
        initialPositionMs = launch.initialPositionMs,
        initialProgressFraction = launch.initialProgressFraction,
        contentLanguage = launch.contentLanguage,
        subtitleExtras = launch.subtitleExtras,
        launchId = route.launchId,
        sourceFilename = launch.sourceFilename,
        stream = launch.stream,
        sourceFromLinkCache = launch.sourceFromLinkCache,
        sourceAutoSelected = launch.sourceAutoSelected,
        onBack = onBack,
        onOpenInExternalPlayer = { request ->
            if (launch.stalkerMediaPolicy != null) {
                NuvioToastController.show(com.nuvio.app.features.livetv.stalker.StalkerPlaybackSupport.ENGINE)
                return@PlayerScreen
            }
            val playerLaunch = PlayerLaunch(
                profileId = launch.profileId,
                title = launch.title,
                sourceUrl = request.sourceUrl,
                sourceHeaders = request.sourceHeaders,
                logo = launch.logo,
                poster = launch.poster,
                background = launch.background,
                seasonNumber = launch.seasonNumber,
                episodeNumber = launch.episodeNumber,
                episodeTitle = launch.episodeTitle,
                episodeThumbnail = launch.episodeThumbnail,
                streamTitle = request.streamTitle ?: launch.streamTitle,
                streamSubtitle = launch.streamSubtitle,
                bingeGroup = launch.bingeGroup,
                pauseDescription = launch.pauseDescription,
                providerName = launch.providerName,
                providerAddonId = launch.providerAddonId,
                contentType = launch.contentType,
                videoId = launch.videoId,
                parentMetaId = launch.parentMetaId,
                parentMetaType = launch.parentMetaType,
                initialPositionMs = request.resumePositionMs,
                subtitleExtras = launch.subtitleExtras,
            )
            val intentResult = ExternalPlayerPlatform.buildIntent(
                request = request,
                playerId = externalPlayerId,
            )
            when (intentResult) {
                is ExternalPlayerIntentResult.Success -> {
                    coroutineScope.launch {
                        if (navController.currentRoute !== route) return@launch
                        val documentPlayback = com.nuvio.app.features.livetv.record.documents.RecordingDocumentPlayback.owns(request.sourceUrl)
                        val launched = launchPreparedExternalPlayer(playerLaunch, intentResult)
                        if (!launched) NuvioToastController.show(externalPlayerFailedText)
                        // A document handoff retires the built-in reader. Return to the
                        // recordings list; selecting it again prepares a fresh reader.
                        if (documentPlayback || (launched && externalPlayerId == "infuse")) onBack()
                    }
                }
                ExternalPlayerIntentResult.NotConfigured -> {
                    NuvioToastController.show(externalPlayerNotConfiguredText)
                }
                ExternalPlayerIntentResult.Failed -> {
                    NuvioToastController.show(externalPlayerFailedText)
                }
            }
        },
        onOpenExternalUrl = { url ->
            openExternalStreamUrl(url)
        },
        onOpenPartyMedia = onOpenPartyMedia,
        modifier = Modifier.fillMaxSize(),
    )
}
