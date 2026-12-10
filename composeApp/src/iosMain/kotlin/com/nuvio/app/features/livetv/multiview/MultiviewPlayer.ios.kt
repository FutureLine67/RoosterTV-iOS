@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.features.livetv.multiview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.nuvio.app.features.livetv.model.LiveChannel
import com.nuvio.app.features.livetv.player.LivePlayRequest
import com.nuvio.app.features.livetv.player.LiveTvPlayback
import com.nuvio.app.features.livetv.ui.LiveTvViewState
import com.nuvio.app.features.player.NuvioPlayerBridge
import com.nuvio.app.features.player.NuvioPlayerBridgeFactory
import com.nuvio.app.features.player.sanitizePlaybackHeaders
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewController

private const val MULTIVIEW_POLL_MS = 250L
private const val MULTIVIEW_PLAYER_UNAVAILABLE = "The iOS player is unavailable."
private const val MULTIVIEW_DRM_UNAVAILABLE = "Protected streams are unavailable in iOS Multiview."
private const val MULTIVIEW_PLAYBACK_FAILED = "This channel could not be played. Select it again to retry."

actual val isMultiviewSupported: Boolean
    get() = NuvioPlayerBridgeFactory.isRegistered

@Composable
actual fun rememberMultiviewPlayer(
    mayPlayChannel: ((LiveChannel) -> Boolean)?,
    beforePrepare: (suspend (LiveChannel) -> Boolean)?,
): MultiviewPlayer {
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val currentPermission = rememberUpdatedState(mayPlayChannel)
    val currentBeforePrepare = rememberUpdatedState(beforePrepare)
    val fallbackPermission = remember { iosMultiviewChannelPermissionGuard() }
    val player = remember(beforePrepare != null) {
        IosMultiviewPlayer(
            engine = NuvioPlayerBridgeFactory.create()?.let(::MpvIosMultiviewEngine),
            mayPlayChannel = { channel -> currentPermission.value?.invoke(channel) ?: fallbackPermission(channel) },
            beforePrepare = beforePrepare?.let { { channel -> currentBeforePrepare.value?.invoke(channel) ?: false } },
        )
    }

    LaunchedEffect(player, lifecycleState) {
        player.setLifecycleStarted(lifecycleState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(player) {
        onDispose {
            player.setLifecycleStarted(false)
            player.release()
        }
    }
    return player
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun PlatformMultiviewSurface(player: MultiviewPlayer, modifier: Modifier) {
    val iosPlayer = player as? IosMultiviewPlayer ?: return
    val density = LocalDensity.current
    UIKitView(
        factory = iosPlayer::createSurfaceView,
        modifier = modifier.onSizeChanged { size ->
            if (size.width > 1 && size.height > 1) {
                with(density) {
                    iosPlayer.syncSurfaceLayout(size.width.toDp().value.toDouble(), size.height.toDp().value.toDouble())
                }
            }
        },
        onRelease = { iosPlayer.detachSurface() },
        properties = UIKitInteropProperties(interactionMode = null, isNativeAccessibilityEnabled = false),
    )
}

internal interface IosMultiviewEngine {
    fun createPlayerViewController(): UIViewController
    fun loadFile(url: String, headersJson: String?)
    fun play()
    fun pause()
    fun setMuted(muted: Boolean)
    fun syncVideoSurfaceLayout(width: Double, height: Double)
    fun getIsLoading(): Boolean
    fun getIsOpening(): Boolean
    fun getIsPlaying(): Boolean
    fun getIsEnded(): Boolean
    fun getErrorMessage(): String
    fun destroy()
}

private class MpvIosMultiviewEngine(private val bridge: NuvioPlayerBridge) : IosMultiviewEngine {
    override fun createPlayerViewController(): UIViewController = bridge.createPlayerViewController()

    override fun loadFile(url: String, headersJson: String?) {
        bridge.loadFileWithAudio(url, null, headersJson, null)
    }

    override fun play() = bridge.play()
    override fun pause() = bridge.pause()
    override fun setMuted(muted: Boolean) = bridge.setMuted(muted)
    override fun syncVideoSurfaceLayout(width: Double, height: Double) = bridge.syncVideoSurfaceLayout(width, height)
    override fun getIsLoading(): Boolean = bridge.getIsLoading()
    override fun getIsOpening(): Boolean = bridge.getIsOpening()
    override fun getIsPlaying(): Boolean = bridge.getIsPlaying()
    override fun getIsEnded(): Boolean = bridge.getIsEnded()
    override fun getErrorMessage(): String = bridge.getErrorMessage()
    override fun destroy() = bridge.destroy()
}

internal class IosMultiviewPlayer(
    private val engine: IosMultiviewEngine?,
    private val mayPlayChannel: (LiveChannel) -> Boolean,
    private val requestForChannel: suspend (LiveChannel) -> LivePlayRequest = { LiveTvPlayback.requestFor(it) },
    parentScope: CoroutineScope? = null,
    private val beforePrepare: (suspend (LiveChannel) -> Boolean)? = null,
) : MultiviewPlayer {
    private val scope = parentScope?.let { parent ->
        CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    } ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(
        if (engine == null) MultiviewTileState(error = MULTIVIEW_PLAYER_UNAVAILABLE, failed = true)
        else MultiviewTileState(),
    )
    override val state: StateFlow<MultiviewTileState> = mutableState.asStateFlow()

    private var channel: LiveChannel? = null
    private var muted = true
    private var paused = false
    private var lifecycleStarted = false
    private var surfaceAttached = false
    private var loadedChannel = false
    private var released = false
    private var generation = 0L
    private var requestJob: Job? = null
    private var pollJob: Job? = null
    private val prepareMutex = beforePrepare?.let { Mutex() }

    fun createSurfaceView(): UIView {
        val view = engine?.createPlayerViewController()?.view ?: UIView()
        view.backgroundColor = UIColor.blackColor
        view.clipsToBounds = true
        view.userInteractionEnabled = false
        attachSurface()
        return view
    }

    internal fun attachSurface() {
        if (released || surfaceAttached) return
        surfaceAttached = true
        engine?.setMuted(muted)
        startIfVisible()
    }

    internal fun detachSurface() {
        if (released || !surfaceAttached) return
        surfaceAttached = false
        stopCurrent(clearLoaded = false)
    }

    internal fun syncSurfaceLayout(width: Double, height: Double) {
        if (!released && width > 1.0 && height > 1.0) {
            engine?.syncVideoSurfaceLayout(width, height)
        }
    }

    internal fun setLifecycleStarted(started: Boolean) {
        if (released || lifecycleStarted == started) return
        lifecycleStarted = started
        if (started) startIfVisible() else stopCurrent(clearLoaded = false)
    }

    override fun play(channel: LiveChannel) {
        if (released) return
        stopCurrent(clearLoaded = true)
        this.channel = channel
        paused = false
        mutableState.value = when {
            engine == null -> MultiviewTileState(error = MULTIVIEW_PLAYER_UNAVAILABLE, failed = true)
            channel.drm != null -> MultiviewTileState(error = MULTIVIEW_DRM_UNAVAILABLE, failed = true)
            else -> MultiviewTileState()
        }
        startIfVisible()
    }

    override fun setMuted(muted: Boolean) {
        if (released) return
        this.muted = muted
        engine?.setMuted(muted)
        if (!muted) startIfVisible()
    }

    override fun setPaused(paused: Boolean) {
        if (released || this.paused == paused) return
        this.paused = paused
        if (paused) stopCurrent(clearLoaded = false) else startIfVisible()
    }

    override fun release() {
        if (released) return
        released = true
        stopCurrent(clearLoaded = true)
        engine?.setMuted(true)
        engine?.destroy()
        channel = null
        mutableState.value = MultiviewTileState()
        scope.cancel()
    }

    internal fun refreshState() {
        val selected = channel ?: return
        val activeEngine = engine ?: return
        if (released) return
        if (!canPlay(selected)) {
            if (activeEngine.getIsPlaying()) activeEngine.pause()
            mutableState.value = mutableState.value.copy(isLoading = false, isPlaying = false)
            return
        }

        if (activeEngine.getErrorMessage().isNotBlank() || activeEngine.getIsEnded()) {
            fail(MULTIVIEW_PLAYBACK_FAILED)
            return
        }

        val isPlaying = activeEngine.getIsPlaying()
        mutableState.value = MultiviewTileState(
            isLoading = !isPlaying && (activeEngine.getIsLoading() || activeEngine.getIsOpening()),
            isPlaying = isPlaying,
        )
    }

    private fun startIfVisible() {
        val selected = channel ?: return
        val activeEngine = engine ?: return
        if (!canPlay(selected)) return
        if (selected.drm != null) {
            fail(MULTIVIEW_DRM_UNAVAILABLE)
            return
        }
        if (loadedChannel) {
            activeEngine.setMuted(muted)
            activeEngine.play()
            refreshState()
            startPolling(generation)
            return
        }
        if (requestJob?.isActive == true) return

        val token = generation
        mutableState.value = MultiviewTileState(isLoading = true)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            prepareMutex?.lock()
            try {
                ensureActive()
                if (beforePrepare?.invoke(selected) == false || token != generation || !canPlay(selected)) {
                    if (token == generation) mutableState.value = MultiviewTileState()
                    return@launch
                }
                val request = requestForChannel(selected)
                if (token != generation || !canPlay(selected)) {
                    if (token == generation) mutableState.value = MultiviewTileState()
                    return@launch
                }
                activeEngine.setMuted(muted)
                activeEngine.loadFile(request.url, encodeRequestHeaders(request.headers))
                loadedChannel = true
                activeEngine.setMuted(muted)
                activeEngine.play()
                requestJob = null
                refreshState()
                startPolling(token)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == generation && !released) {
                    requestJob = null
                    fail(MULTIVIEW_PLAYBACK_FAILED)
                }
            } finally {
                prepareMutex?.unlock()
            }
        }
        requestJob = job
        job.start()
    }

    private fun stopCurrent(clearLoaded: Boolean) {
        generation++
        val requestWasRunning = requestJob?.isActive == true
        requestJob?.cancel()
        requestJob = null
        pollJob?.cancel()
        pollJob = null
        if (clearLoaded || requestWasRunning) loadedChannel = false
        engine?.pause()
        if (!mutableState.value.failed) {
            mutableState.value = mutableState.value.copy(isLoading = false, isPlaying = false)
        }
    }

    private fun startPolling(token: Long) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && !released && generation == token) {
                refreshState()
                if (mutableState.value.failed) return@launch
                delay(MULTIVIEW_POLL_MS)
            }
        }
    }

    private fun fail(message: String) {
        generation++
        requestJob?.cancel()
        requestJob = null
        pollJob?.cancel()
        pollJob = null
        loadedChannel = false
        engine?.pause()
        mutableState.value = MultiviewTileState(error = message, failed = true)
    }

    private fun canPlay(selected: LiveChannel): Boolean =
        !released && !paused && lifecycleStarted && surfaceAttached &&
            runCatching { mayPlayChannel(selected) }.getOrDefault(false)
}

private fun encodeRequestHeaders(headers: Map<String, String>): String? {
    val safeHeaders = sanitizePlaybackHeaders(headers)
    if (safeHeaders.isEmpty()) return null
    return runCatching { Json.encodeToString(safeHeaders) }.getOrNull()
}

private fun iosMultiviewChannelPermissionGuard(): (LiveChannel) -> Boolean {
    fun activeProfileId() = ProfileRepository.state.value.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    val creatingProfileId = activeProfileId()
    return { selected ->
        creatingProfileId == activeProfileId() && LiveTvViewState.list.value.visible.any { it.key == selected.key }
    }
}
