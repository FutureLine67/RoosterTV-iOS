package com.nuvio.app.connect

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ConnectCapabilities(
    val actions: List<String> = emptyList(),
    val navigation: List<String> = emptyList(),
)

@Serializable
data class ReceiverSummary(
    val receiverId: String,
    val name: String = "",
    val platform: String = "",
    val product: String = "",
    val edition: String = "",
    val presence: String = "",
    val status: String = "",
    val blocked: Boolean = false,
    val lastContactAtMs: Long? = null,
    val lastUsedAtMs: Long? = null,
    val capabilities: ConnectCapabilities? = null,
)

@Serializable
data class DirectoryResult(
    val receivers: List<ReceiverSummary> = emptyList(),
    val serverTimeMs: Long = 0,
)

@Serializable
data class GuestGrantResult(
    val grantId: String,
    val receiverId: String,
    val generation: String,
    val receiverName: String = "",
    val guestLabel: String = "Guest",
    val grantToken: String,
    val receiptToken: String? = null,
    val capabilities: ConnectCapabilities? = null,
    val allowedActions: List<String> = emptyList(),
    val issuedAtMs: Long = 0,
    val idleExpiresAtMs: Long = 0,
    val maxExpiresAtMs: Long = 0,
)

@Serializable
data class ConnectAnonymousReceipt(
    val receiptId: Long,
    val sessionId: String,
    val itemId: String,
    val writerGeneration: String,
    val eventSeq: Long,
    val content: ConnectContent,
    val preview: ConnectPreview? = null,
    val eventKind: String,
    val observedAtMs: Long,
    val positionMs: Long,
    val durationMs: Long? = null,
    val observedState: String,
    val watchConfirmed: Boolean = false,
)

@Serializable
data class ConnectReceiptPage(
    val receipts: List<ConnectAnonymousReceipt> = emptyList(),
    val nextCursor: Long = 0,
)

@Serializable
data class ConnectReceiptAckResult(val acknowledged: Int = 0)

@Serializable
data class ConnectLiveHistoryItem(
    @SerialName("content_key") val contentKey: String,
    val kind: String,
    val content: ConnectContent,
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("last_watched_ms") val lastWatchedMs: Long = 0,
)

@Serializable
data class ConnectLiveHistoryPage(
    val profileId: Int,
    val items: List<ConnectLiveHistoryItem> = emptyList(),
    val serverTimeMs: Long = 0,
)

@Serializable
data class LeaseInfo(
    val leaseId: String,
    val kind: String = "interactive",
    val issuedAtMs: Long = 0,
    val expiresAtMs: Long = 0,
    val renewAfterMs: Long = 15_000,
)

@Serializable
data class LeaseResult(
    val status: String = "",
    val lease: LeaseInfo? = null,
    val pendingId: String? = null,
    val requiredApprovals: List<String> = emptyList(),
    val occupancyRevision: Int = 0,
    val stateRevision: Int = 0,
    val expiresAtMs: Long? = null,
    val decisionDeadlineMs: Long? = null,
)

@Serializable
data class PrepareResult(
    val pendingId: String,
    val status: String = "",
    val requiredApprovals: List<String> = emptyList(),
    val expiresAtMs: Long = 0,
    val decisionDeadlineMs: Long? = null,
    val preparedExpiresAtMs: Long? = null,
    val occupancyRevision: Int = 0,
    val stateRevision: Int = 0,
    val viewerRef: String? = null,
    val leaseKind: String = "interactive",
)

@Serializable
data class MediaReferenceResult(
    val mediaRef: String,
    val expiresAtMs: Long = 0,
    val serverTimeMs: Long = 0,
)

@Serializable
data class CommitResult(
    val status: String = "committed",
    val sessionId: String,
    val itemId: String,
    val mode: String = "handoff",
    val state: String = "opening",
    val revision: Int = 1,
    val occupancyRevision: Int = 0,
    val stateRevision: Int = 0,
    val guestGate: Boolean = false,
)

@Serializable
data class ConnectPreview(
    val title: String? = null,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
)

@Serializable
data class ConnectTrack(
    val id: String,
    val label: String? = null,
    val language: String? = null,
    val selected: Boolean = false,
)

@Serializable
data class ConnectTracks(
    val audio: List<ConnectTrack> = emptyList(),
    val subtitles: List<ConnectTrack> = emptyList(),
)

@Serializable
data class ConnectAdvanceIntent(
    val intentId: String,
    val itemId: String,
    val nextRef: String,
    val leaseId: String,
    val expiresAtMs: Long,
    val confirmed: Boolean = false,
)

@Serializable
data class ConnectCurrentState(
    val sessionId: String? = null,
    val itemId: String? = null,
    val mode: String? = null,
    val sourceMode: String? = null,
    val state: String? = null,
    val watchConfirmed: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val seekable: Boolean = true,
    val preview: ConnectPreview? = null,
    val content: JsonObject? = null,
    val nextOffered: Boolean = false,
    val autoplaySuspended: Boolean = false,
    val naturalEnded: Boolean = false,
    val advanceIntent: ConnectAdvanceIntent? = null,
    val next: ConnectNext? = null,
    val trackRevision: Int? = null,
    val audioTrackId: String? = null,
    val subtitleTrackId: String? = null,
    val tracks: ConnectTracks? = null,
)

@Serializable
data class ConnectPendingState(
    val pendingId: String? = null,
    val status: String? = null,
    val approvalNeeded: Boolean = false,
    val expiresAtMs: Long? = null,
    val preparedExpiresAtMs: Long? = null,
    val preview: ConnectPreview? = null,
)

@Serializable
data class ConnectSnapshot(
    val revision: Int = 0,
    val stateRevision: Int = 0,
    val occupancyRevision: Int = 0,
    val generation: String = "",
    val availability: String = "",
    val current: ConnectCurrentState? = null,
    val occupiedBy: String? = null,
    val pending: ConnectPendingState? = null,
    val guestGate: Boolean = false,
    val allowedActions: List<String> = emptyList(),
)

@Serializable
data class StateResult(
    val changed: Boolean = false,
    val full: Boolean = false,
    val snapshot: ConnectSnapshot = ConnectSnapshot(),
    val serverTimeMs: Long = 0,
)

@Serializable
data class CommandResult(
    val accepted: Boolean = false,
    val status: String = "",
    val commandId: String? = null,
    val seq: Int? = null,
    val expiresAtMs: Long? = null,
    val expectedSessionId: String? = null,
    val expectedItemId: String? = null,
    val stateRevision: Int? = null,
)

@Serializable
data class OperationResult(
    val requestId: String = "",
    val status: String = "",
    val httpStatus: Int = 200,
    val result: kotlinx.serialization.json.JsonElement? = null,
    val error: JsonObject? = null,
)

@Serializable
data class RevokeResult(
    val revoked: String = "",
    val guestGate: Boolean = false,
    val removed: Boolean = false,
    val stateRevision: Int = 0,
    val occupancyRevision: Int = 0,
)

@Serializable
data class ConnectContent(
    val kind: String,
    val catalogId: String? = null,
    val videoId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val stationId: String? = null,
    val region: String? = null,
    val feed: String? = null,
    val programRef: String? = null,
    val startUtcMs: Long? = null,
    val endUtcMs: Long? = null,
)

@Serializable
data class ConnectNext(
    val ref: String,
    val content: ConnectContent,
    val mediaRef: String? = null,
    val preview: ConnectPreview? = null,
)

data class ConnectMediaDescriptor(
    val kind: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtMs: Long? = null,
)

/** Transient active phone source. It stays in process memory and never enters UI state or storage. */
data class ConnectMediaSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
)

data class ConnectTransferIntent(
    val mode: String,
    val content: ConnectContent,
    val positionMs: Long,
    val playing: Boolean,
    val preview: ConnectPreview? = null,
    val mediaRef: String? = null,
    val next: ConnectNext? = null,
    val audioLanguage: String? = null,
)

enum class ConnectMode { Account, Guest }

data class ConnectActiveSession(
    val receiverId: String,
    val sessionId: String,
    val itemId: String,
)

/**
 * Snapshot of what the local player is currently showing. The controller reads this at transfer
 * time. It never stores playable URLs, headers or tokens.
 */
data class ConnectLocalPlayback(
    val content: ConnectContent? = null,
    val title: String? = null,
    val artworkUrl: String? = null,
    val positionMs: Long = 0L,
    val playing: Boolean = false,
    val mediaRef: String? = null,
    val durationMs: Long? = null,
    val tracks: ConnectTracks? = null,
    val audioLanguage: String? = null,
    val staged: Boolean = false,
)

object ConnectPlaybackBridge {
    private var current: ConnectLocalPlayback = ConnectLocalPlayback()
    private var activeMediaSource: ConnectMediaSource? = null

    fun update(snapshot: ConnectLocalPlayback) {
        current = snapshot
    }

    /** Updates the in-memory source used only when a handoff or Cast request starts. */
    fun updateMediaSource(source: ConnectMediaSource?) {
        activeMediaSource = source
    }

    fun mediaSource(): ConnectMediaSource? = activeMediaSource

    /** Replaces only the staged (not-yet-playing) selection, never an active player. */
    fun stage(snapshot: ConnectLocalPlayback) {
        if (!current.playing && current.mediaRef == null) current = snapshot.copy(staged = true)
    }

    fun clear() {
        current = ConnectLocalPlayback()
        activeMediaSource = null
    }

    fun clearIfStaged() {
        if (current.staged) current = ConnectLocalPlayback()
    }

    fun snapshot(): ConnectLocalPlayback = current
}

data class ConnectUiState(
    val sheetVisible: Boolean = false,
    val remoteVisible: Boolean = false,
    val mode: ConnectMode = ConnectMode.Account,
    val signedIn: Boolean = false,
    val directory: List<ReceiverSummary> = emptyList(),
    val selectedReceiver: ReceiverSummary? = null,
    val generation: String? = null,
    val guestLabel: String? = null,
    val guestExpiresAtMs: Long? = null,
    val lease: LeaseInfo? = null,
    val pendingStatus: String? = null,
    val waitingForApproval: Boolean = false,
    val snapshot: ConnectSnapshot? = null,
    val activeSession: ConnectActiveSession? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val localPlayback: ConnectLocalPlayback = ConnectLocalPlayback(),
    val localCutoverPending: Boolean = false,
    val lastCommand: String? = null,
    val controllerBlocked: Boolean = false,
    val accountLiveHistory: List<ConnectLiveHistoryItem> = emptyList(),
    val accountLiveHistoryProfileId: Int? = null,
    val accountLiveHistoryProfileKey: String? = null,
    /** True while connected and every new play on this phone starts on the TV (full handoff). */
    val handoffEnabled: Boolean = false,
) {
    /** True only when a TV is connected and handoff is on. Shows the orange handoff bar. */
    val handoffActive: Boolean
        get() = handoffEnabled && selectedReceiver != null && !controllerBlocked
}

class ConnectApiException(
    val code: String,
    override val message: String,
    val retryable: Boolean = false,
    val retryAfterMs: Long? = null,
    val httpStatus: Int = 0,
    val operationId: String? = null,
) : Exception(message)

internal fun connectNowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

private var connectRequestCounter = 0L

internal fun connectRequestId(prefix: String): String {
    connectRequestCounter += 1
    return "$prefix-${connectNowMs()}-$connectRequestCounter"
}

internal fun connectCommandId(): String = connectRequestId("cmd")
