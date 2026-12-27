package com.nuvio.app.connect.cast

import android.app.Activity
import android.content.Context
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadOptions
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.Session
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI

/**
 * Google Cast sender adapter. This is the standard Cast route and does not use the Rooster TV
 * receiver application, does not carry Connect authorization and never inherits a Rooster TV
 * account or profile. Connection and LOAD are kept separate: joining an active Cast session never
 * replaces its current item until the caller explicitly asks to load a new one.
 */
data class CastSenderState(
    val available: Boolean = false,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val sessionId: String? = null,
    val playerState: String = "disconnected",
    val itemId: String? = null,
    val error: String? = null,
)

data class CastLoadRequest(
    val url: String,
    val mimeType: String,
    val title: String,
    val isLive: Boolean,
    val startPositionMs: Long = 0L,
    val itemId: String? = null,
    val artworkUrl: String? = null,
)

class RoosterCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null

    companion object {
        /** Google's Default Media Receiver. It does not run Rooster TV app code. */
        const val DEFAULT_MEDIA_RECEIVER_APPLICATION_ID = "CC1AD845"
    }
}

class AndroidCastSender(context: Context) {
    private val appContext = context.applicationContext
    private val castContext: CastContext? = runCatching { CastContext.getSharedInstance(appContext) }.getOrNull()
    private var attachedSession: CastSession? = null
    private var attachedClient: RemoteMediaClient? = null
    private var pendingLoad: CastLoadRequest? = null

    // Receiver-driven changes (remote control, queue, idle, errors) reconcile the safe UI state.
    // The callback never reads or stores media URLs; only item identity and player state remain.
    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            refreshMediaState()
        }

        override fun onQueueStatusUpdated() {
            refreshMediaState()
        }

        override fun onMetadataUpdated() {
            refreshMediaState()
        }

        override fun onSendingRemoteMediaRequest() {
            _state.update { it.copy(playerState = "loading", error = null) }
        }
    }

    private val _state = MutableStateFlow(
        CastSenderState(
            available = castContext != null,
            playerState = if (castContext == null) "unavailable" else "disconnected",
        ),
    )
    val state: StateFlow<CastSenderState> = _state.asStateFlow()

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attach(session, sessionId)
        }

        override fun onSessionResumed(session: CastSession, wasRestored: Boolean) {
            attach(session, session.sessionId ?: "")
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            pendingLoad = null
            detachMediaCallback()
            _state.value = CastSenderState(available = castContext != null, playerState = "disconnected")
        }

        override fun onSessionStarting(session: CastSession) {
            _state.update { it.copy(connecting = true, error = null) }
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            pendingLoad = null
            _state.update { it.copy(connecting = false, error = "Cast could not connect.") }
        }

        override fun onSessionEnding(session: CastSession) {
            _state.update { it.copy(playerState = "ending") }
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            _state.update { it.copy(connecting = true, error = null) }
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            _state.update { it.copy(connecting = false, error = "Cast could not reconnect.") }
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            _state.update { it.copy(playerState = "suspended") }
        }
    }

    init {
        runCatching {
            val manager = castContext?.sessionManager
            manager?.addSessionManagerListener(listener, CastSession::class.java)
            manager?.currentCastSession?.let { session -> attach(session, session.sessionId ?: "") }
        }
    }

    private fun attach(session: CastSession, sessionId: String) {
        val client = session.remoteMediaClient
        if (attachedClient !== client) {
            detachMediaCallback()
            attachedSession = session
            attachedClient = client
            runCatching { client?.registerCallback(mediaCallback) }
        }
        _state.update {
            it.copy(
                available = true,
                connected = true,
                connecting = false,
                sessionId = sessionId.ifBlank { null },
                error = null,
            )
        }
        refreshMediaState()
        pendingLoad?.let { request ->
            pendingLoad = null
            // Use the session handed to this callback; the SDK may not publish it as the current
            // session yet, and load() would refuse the request as "not connected".
            load(request, session)
        }
    }

    fun isAvailable(): Boolean = castContext != null

    /**
     * Loads into an existing Cast session, or remembers the request while the SDK chooser opens
     * and loads it once the selected device connects.
     */
    fun castOrLoad(request: CastLoadRequest): Boolean {
        if (castContext == null) return false
        if (castContext.sessionManager?.currentCastSession != null) return load(request)
        pendingLoad = request
        return startDiscovery()
    }

    private fun detachMediaCallback() {
        runCatching { attachedClient?.unregisterCallback(mediaCallback) }
        attachedClient = null
        attachedSession = null
    }

    private fun refreshMediaState() {
        val session = attachedSession ?: castContext?.sessionManager?.currentCastSession ?: return
        val client = session.remoteMediaClient ?: return
        val status = client.mediaStatus
        val media = status?.mediaInfo ?: client.mediaInfo
        val playerState = when (status?.playerState ?: client.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> "playing"
            MediaStatus.PLAYER_STATE_PAUSED -> "paused"
            MediaStatus.PLAYER_STATE_BUFFERING -> "buffering"
            MediaStatus.PLAYER_STATE_IDLE -> when (status?.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> "ended"
                MediaStatus.IDLE_REASON_CANCELED -> "stopped"
                MediaStatus.IDLE_REASON_ERROR -> "error"
                MediaStatus.IDLE_REASON_INTERRUPTED -> "interrupted"
                else -> if (media != null) "loading" else "connected"
            }
            else -> if (media != null) "loading" else "connected"
        }
        val ended = playerState in setOf("ended", "stopped", "error", "interrupted")
        _state.update { current ->
            current.copy(
                available = true,
                connected = true,
                connecting = false,
                sessionId = session.sessionId?.ifBlank { null } ?: current.sessionId,
                playerState = playerState,
                // Never retain the remote URL or credentials here. Only safe identity is exposed.
                itemId = if (ended) null else current.itemId,
                error = if (playerState == "error") "The Cast receiver reported an error." else current.error,
            )
        }
    }

    /**
     * Opens the route chooser for Cast devices. Returns false when Cast is unavailable (for example
     * on a device without Google Play services) or the chooser cannot be shown; Connect must remain
     * fully usable in that case.
     *
     * A bare MediaRouteButton is not attached to any window, so its showDialog() returns false
     * without throwing. The chooser dialog works directly from the Activity context instead.
     */
    fun startDiscovery(activity: Activity? = null): Boolean {
        val context = castContext ?: return false
        _state.update { it.copy(connecting = true, error = null) }
        val host = activity ?: currentActivity?.get()
        val shown = if (host != null && !host.isFinishing) {
            runCatching {
                val dialog = androidx.mediarouter.app.MediaRouteChooserDialog(host)
                dialog.routeSelector = context.mergedSelector ?: return@runCatching false
                dialog.setOnDismissListener {
                    // The chosen route starts its session asynchronously; keep pendingLoad so the
                    // load runs when that session attaches. Only the waiting indicator is cleared.
                    if (castContext?.sessionManager?.currentCastSession == null) {
                        _state.update { state ->
                            state.copy(
                                connecting = false,
                                playerState = if (state.connected) state.playerState else "disconnected",
                            )
                        }
                    }
                }
                dialog.show()
                true
            }.getOrDefault(false)
        } else {
            false
        }
        if (!shown) {
            pendingLoad = null
            // Without an Activity the chooser cannot be shown. Keep the current session state and
            // let the caller report that Cast could not open.
            _state.update { state ->
                state.copy(
                    connecting = false,
                    playerState = if (context.sessionManager.currentCastSession != null) state.playerState else "disconnected",
                )
            }
        }
        return shown
    }

    /**
     * Loads one receiver-accessible media item into the active Cast session. Requires HTTPS, no URL
     * credentials, a supported media MIME type and a bounded plain-text title. Refuses to load when
     * no Cast session is connected; it never replaces an item implicitly.
     */
    fun load(request: CastLoadRequest, session: CastSession? = null): Boolean {
        val active = session ?: castContext?.sessionManager?.currentCastSession
        if (active == null) {
            _state.update { it.copy(error = "Connect to a Cast device first.") }
            return false
        }
        val validation = validateRequest(request)
        if (validation != null) {
            _state.update { it.copy(error = validation) }
            return false
        }
        val client = active.remoteMediaClient
        if (client == null) {
            _state.update { it.copy(error = "This Cast session cannot play media.") }
            return false
        }
        return runCatching {
            val metadata = MediaMetadata(
                if (request.isLive) MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE,
            ).apply {
                putString(MediaMetadata.KEY_TITLE, request.title.trim())
            }
            val info = MediaInfo.Builder(request.url)
                .setStreamType(if (request.isLive) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(request.mimeType)
                .setMetadata(metadata)
                .build()
            val options = MediaLoadOptions.Builder()
                .setAutoplay(true)
                .setPlayPosition(request.startPositionMs.coerceAtLeast(0L))
                .build()
            client.load(info, options)
            _state.update {
                it.copy(
                    connected = true,
                    playerState = if (request.isLive) "loading_live" else "loading",
                    itemId = request.itemId,
                    error = null,
                )
            }
            true
        }.getOrElse {
            _state.update { state -> state.copy(error = "Cast could not load this item.") }
            false
        }
    }

    fun play() {
        runCatching { castContext?.sessionManager?.currentCastSession?.remoteMediaClient?.play() }
    }

    fun pause() {
        runCatching { castContext?.sessionManager?.currentCastSession?.remoteMediaClient?.pause() }
    }

    fun seek(positionMs: Long) {
        runCatching {
            castContext?.sessionManager?.currentCastSession?.remoteMediaClient?.seek(positionMs.coerceAtLeast(0L))
        }
    }

    fun stop() {
        runCatching { castContext?.sessionManager?.currentCastSession?.remoteMediaClient?.stop() }
        _state.update { it.copy(playerState = "stopped", itemId = null) }
    }

    fun disconnect() {
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
        detachMediaCallback()
        _state.value = CastSenderState(available = castContext != null, playerState = "disconnected")
    }

    fun close() {
        detachMediaCallback()
        runCatching {
            castContext?.sessionManager?.removeSessionManagerListener(listener, CastSession::class.java)
        }
    }

    private fun validateRequest(request: CastLoadRequest): String? {
        val title = request.title.trim()
        if (title.isEmpty() || title.length > 256 || title.any { it.code < 0x20 || it.code == 0x7F }) {
            return "The Cast title is not valid."
        }
        if (request.startPositionMs < 0L) return "The Cast start position is not valid."
        val uri = runCatching { URI(request.url) }.getOrNull() ?: return "The Cast media address is not valid."
        if (!uri.scheme.equals("https", ignoreCase = true)) return "Cast needs an HTTPS media address."
        if (!uri.userInfo.isNullOrBlank()) return "The Cast media address must not contain credentials."
        if (uri.host.isNullOrBlank()) return "The Cast media address is not valid."
        if (request.mimeType !in SUPPORTED_MIME_TYPES) return "Cast cannot play this media type."
        return null
    }

    companion object {
        private var currentActivity: java.lang.ref.WeakReference<Activity>? = null

        /** MainActivity registers itself so no-argument discovery can show the SDK Cast dialog. */
        fun attachActivity(activity: Activity) {
            currentActivity = java.lang.ref.WeakReference(activity)
        }

        private val SUPPORTED_MIME_TYPES = setOf(
            "application/x-mpegurl",
            "application/vnd.apple.mpegurl",
            "video/mp4",
            "video/webm",
            "audio/mpeg",
            "audio/mp4",
        )
    }
}

private inline fun <T> MutableStateFlow<T>.update(transform: (T) -> T) {
    value = transform(value)
}
