package com.nuvio.app.connect

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.sync.SyncManager
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The local player uses this gate to save its position and release its provider connection before
 * an approved Connect handoff or native AirPlay playback. A canceled handoff or a closed AirPlay
 * session can restore the same phone player.
 */
object ConnectLocalPlaybackGate {
    var releaseForCutover: (suspend () -> Unit)? = null
    var restoreLocalPlayback: (suspend (Long?) -> Unit)? = null
    var onTransferCommitted: (() -> Unit)? = null
}

internal enum class WirelessPlaybackDestination { AirPlay, Chromecast }

/** Process-wide phone controller used by the Compose host. */
object ConnectRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var airPlaySessionActive = false
    private var preferredWirelessDestination: WirelessPlaybackDestination? = null

    val controller: ConnectController by lazy {
        ConnectController(
            api = HttpConnectApi(
                createApiHttpClient(),
                ConnectConfig.BASE_URL.ifBlank { HttpConnectApi.DEFAULT_BASE_URL },
            ),
            scope = scope,
            accountToken = { SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken },
            signedIn = {
                val state = AuthRepository.state.value
                state is AuthState.Authenticated && !state.isAnonymous
            },
            activeProfileId = { ProfileRepository.activeProfileId },
            autoplayNextEpisodeEnabled = {
                PlayerSettingsRepository.uiState.value.streamAutoPlayNextEpisodeEnabled
            },
            onHandoffEpisodeCompleted = { profileId ->
                scope.launch {
                    // The receiver snapshot can arrive before its watch event reaches account sync.
                    delay(2_500L)
                    SyncManager.requestForegroundPull(profileId, force = true)
                }
            },
            profileLabel = { ProfileRepository.state.value.activeProfile?.name?.takeIf { it.isNotBlank() } },
            localPlayback = { ConnectPlaybackBridge.snapshot() },
            mediaSource = { ConnectPlaybackBridge.mediaSource() },
            onCutover = { ConnectLocalPlaybackGate.releaseForCutover?.invoke() },
            onCutoverFailed = { ConnectLocalPlaybackGate.restoreLocalPlayback?.invoke(null) },
            onCutoverCommitted = { ConnectLocalPlaybackGate.onTransferCommitted?.invoke() },
        )
    }

    /** True while this phone is connected to a TV and every new play should go to that TV. */
    fun handoffActive(): Boolean = controller.snapshot().handoffActive

    /**
     * Full handoff: sends a freshly selected phone item to the connected TV. The work runs off
     * the UI thread and is not cancelled when the screen that started it closes. Returns the
     * failure, or null when the TV started the item.
     */
    suspend fun sendHandoff(
        intent: ConnectTransferIntent,
        source: ConnectMediaSource?,
        nextSource: ConnectMediaSource? = null,
    ): Throwable? =
        withContext(Dispatchers.Default + NonCancellable) {
            ConnectPlaybackBridge.updateMediaSource(source)
            runCatching {
                controller.sendCurrentStream(intent, fullHandoff = true, nextSource = nextSource)
            }.exceptionOrNull()
        }

    /** Opens the Connect sheet for a title selected on a detail or live screen. */
    fun openPlayOnTv(
        content: ConnectContent,
        title: String,
        positionMs: Long = 0L,
    ) {
        ConnectPlaybackBridge.stage(
            ConnectLocalPlayback(
                content = content,
                title = title,
                positionMs = positionMs.coerceAtLeast(0L),
                playing = false,
            ),
        )
        controller.launch { openSheet() }
    }

    /** Opens the Connect sheet for the player button. The sheet uses the active phone stream. */
    fun openConnectSheet() {
        controller.launch { openSheet() }
    }

    /** True when the standard Cast route chooser can open on this device. */
    fun castAvailable(): Boolean = ConnectCastPlatform.isAvailable()

    /** True when the native AirPlay picker can open on this device. */
    fun airPlayAvailable(): Boolean = ConnectAirPlayPlatform.isAvailable()

    /** Opens the device picker with or without a stream playing. */
    fun castFromSheet(): Boolean {
        if (!castAvailable()) {
            reportCastError("Chromecast is not available on this device.")
            return false
        }
        val playback = ConnectPlaybackBridge.snapshot()
        val source = ConnectPlaybackBridge.mediaSource()?.takeUnless { playback.staged }
        val started = if (source == null || ConnectLocalPlaybackGate.releaseForCutover == null) {
            ConnectCastPlatform.openChooser().also { opened ->
                if (!opened) reportCastError("Couldn’t open the Chromecast device picker.")
            }
        } else {
            castCurrentStream(
                title = playback.title.orEmpty(),
                isLive = playback.content?.kind == "live",
                positionMs = playback.positionMs,
            )
        }
        if (started) preferredWirelessDestination = WirelessPlaybackDestination.Chromecast
        return started
    }

    internal fun selectedWirelessDestination(): WirelessPlaybackDestination? =
        when (preferredWirelessDestination) {
            WirelessPlaybackDestination.AirPlay ->
                WirelessPlaybackDestination.AirPlay.takeIf { ConnectAirPlayPlatform.hasSelectedRoute() }
            WirelessPlaybackDestination.Chromecast ->
                WirelessPlaybackDestination.Chromecast.takeIf { ConnectCastPlatform.isConnected() }
            null -> null
        }

    /** Starts a title on the selected route before a phone player opens. Returns a safe error. */
    internal fun startWirelessPlayback(
        destination: WirelessPlaybackDestination,
        source: ConnectMediaSource,
        title: String,
        isLive: Boolean,
        positionMs: Long,
        onAirPlayFinished: (Long) -> Unit,
    ): String? = when (destination) {
        WirelessPlaybackDestination.AirPlay -> {
            if (airPlaySessionActive || !ConnectAirPlayPlatform.hasSelectedRoute()) {
                "Choose an AirPlay device again to play this title."
            } else {
                airPlaySessionActive = true
                val presented = ConnectAirPlayPlatform.present(
                    ConnectAirPlayRequest(source, title, positionMs, isLive, playing = true, requiresSelectedRoute = true),
                    ConnectAirPlaySession { position ->
                        airPlaySessionActive = false
                        onAirPlayFinished(position)
                    },
                )
                if (presented) null else {
                    airPlaySessionActive = false
                    "AirPlay couldn’t open for this stream."
                }
            }
        }
        WirelessPlaybackDestination.Chromecast -> {
            val request = runCatching { ConnectMediaRules.castRequest(source, title, isLive, positionMs) }
            val castRequest = request.getOrNull()
            when {
                castRequest == null -> (request.exceptionOrNull() as? ConnectApiException)?.message
                    ?: "Chromecast couldn’t open this stream."
                !ConnectCastPlatform.loadConnected(castRequest) -> "Choose a Chromecast device again to play this title."
                else -> null
            }
        }
    }

    fun airPlayFromSheet() {
        if (!airPlayAvailable()) {
            reportAirPlayError("AirPlay is only available on iPhone and iPad. Use Chromecast or Rooster TV Connect on this phone.")
            return
        }
        if (airPlaySessionActive) return

        val playback = ConnectPlaybackBridge.snapshot()
        val source = ConnectPlaybackBridge.mediaSource()
        val release = ConnectLocalPlaybackGate.releaseForCutover
        val restore = ConnectLocalPlaybackGate.restoreLocalPlayback
        if (playback.staged || source == null || release == null || restore == null) {
            if (ConnectAirPlayPlatform.openChooser()) {
                preferredWirelessDestination = WirelessPlaybackDestination.AirPlay
            } else {
                reportAirPlayError("Couldn’t open the AirPlay device picker.")
            }
            return
        }
        val request = ConnectAirPlayRequest(
            source = source,
            title = playback.title.orEmpty(),
            positionMs = playback.positionMs,
            isLive = playback.content?.kind == "live",
            playing = playback.playing,
        )
        preferredWirelessDestination = WirelessPlaybackDestination.AirPlay
        airPlaySessionActive = true
        suspend fun finish(positionMs: Long?) {
            try {
                if (ConnectLocalPlaybackGate.restoreLocalPlayback === restore) restore(positionMs)
            } finally {
                airPlaySessionActive = false
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            var presented = false
            try {
                release()
                val session = ConnectAirPlaySession { positionMs ->
                    scope.launch(Dispatchers.Main.immediate) { finish(positionMs.takeIf { it >= 0 }) }
                }
                presented = ConnectAirPlayPlatform.present(request, session)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Report the same safe message as a native presentation failure.
            } finally {
                if (!presented) finish(null)
            }
            if (!presented) reportAirPlayError("AirPlay couldn’t open for this stream.")
        }
    }

    private fun reportAirPlayError(message: String) {
        NuvioToastController.show(message)
        controller.reportError(message)
    }

    /** Opens Cast or loads the active stream into the current Cast session. */
    fun castCurrentStream(title: String, isLive: Boolean, positionMs: Long): Boolean {
        val request = try {
            ConnectMediaRules.castRequest(
                source = ConnectPlaybackBridge.mediaSource(),
                title = title,
                isLive = isLive,
                startPositionMs = positionMs,
            )
        } catch (error: ConnectApiException) {
            reportCastError(error.message)
            return false
        }
        val started = ConnectCastPlatform.castOrOpenChooser(request)
        if (!started) {
            reportCastError("Chromecast couldn’t open for this stream.")
        }
        return started
    }

    fun finishCastTransfer(url: String) {
        if (ConnectPlaybackBridge.mediaSource()?.url?.trim() == url) {
            ConnectLocalPlaybackGate.onTransferCommitted?.invoke()
        }
    }

    fun reportCastError(message: String) {
        NuvioToastController.show(message)
        controller.reportError(message)
    }
}
