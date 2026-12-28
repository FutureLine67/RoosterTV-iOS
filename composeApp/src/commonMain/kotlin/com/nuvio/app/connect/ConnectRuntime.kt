package com.nuvio.app.connect

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Optional gate the local player registers with. It is called only after the receiver has a
 * prepared, locally approved item and immediately before the commit that opens the stream.
 * The player snapshots its final position, flushes eligible local progress once and releases its
 * provider connection. It is never called while a request is waiting for TV approval.
 */
object ConnectLocalPlaybackGate {
    var releaseForCutover: (suspend () -> Long?)? = null
    var restoreAfterFailedCutover: (suspend () -> Unit)? = null
    var externalSnapshot: ((Long, Long, Boolean, Boolean) -> Unit)? = null
    var onTransferCommitted: (() -> Unit)? = null
}

/** Process-wide phone controller used by the Compose host. */
object ConnectRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Retain the UI transition until the app shell consumes it. A transient event can be lost
    // when native navigation remounts the shell immediately after the TV confirms playback.
    private val _confirmedTransfers = MutableStateFlow(false)
    val confirmedTransfers: StateFlow<Boolean> = _confirmedTransfers

    fun consumeConfirmedTransfer(): Boolean = _confirmedTransfers.compareAndSet(true, false)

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
            activeProfileKey = { ProfileRepository.state.value.activeProfile?.id.orEmpty() },
            profileLabel = { ProfileRepository.state.value.activeProfile?.name?.takeIf { it.isNotBlank() } },
            localPlayback = { ConnectPlaybackBridge.snapshot() },
            mediaSource = { ConnectPlaybackBridge.mediaSource() },
            onCutover = { ConnectLocalPlaybackGate.releaseForCutover?.invoke() },
            onCutoverFailed = { ConnectLocalPlaybackGate.restoreAfterFailedCutover?.invoke() },
            onCutoverCommitted = { ConnectLocalPlaybackGate.onTransferCommitted?.invoke() },
            onTransferConfirmed = { _confirmedTransfers.value = true },
            applyAnonymousReceipt = { profileId, receipt ->
                applyAnonymousGuestReceipt(profileId, receipt)
            },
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

    /** Runs the Chromecast option in the Connect sheet with the active phone stream. */
    fun castFromSheet(): Boolean {
        val playback = ConnectPlaybackBridge.snapshot()
        return castCurrentStream(
            title = playback.title?.takeIf { it.isNotBlank() } ?: "Rooster TV",
            isLive = playback.content?.kind == "live",
            positionMs = playback.positionMs,
        )
    }

    /** Runs the AirPlay option in the Connect sheet. Android has no AirPlay sender. */
    fun airPlayFromSheet(): Boolean {
        if (!ConnectAirPlayPlatform.isAvailable()) {
            val message = "AirPlay is only available on iPhone and iPad. Use Chromecast or Rooster TV Connect on this phone."
            NuvioToastController.show(message)
            controller.reportError(message)
            return false
        }
        val started = ConnectAirPlayPlatform.present(ConnectPlaybackBridge.snapshot().title.orEmpty())
        if (!started) {
            val message = "AirPlay is not available for this stream."
            NuvioToastController.show(message)
            controller.reportError(message)
        }
        return started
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
            NuvioToastController.show(error.message)
            controller.reportError(error.message)
            return false
        }
        val started = ConnectCastPlatform.castOrOpenChooser(request)
        if (!started) {
            val message = "Cast is not available on this device."
            NuvioToastController.show(message)
            controller.reportError(message)
        }
        return started
    }
}
