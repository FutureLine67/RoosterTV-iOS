package com.nuvio.app.connect

import kotlinx.serialization.json.JsonObject

/** Rooster TV Connect v1 client models and shared limits. */
object ConnectLimits {
    const val PROTOCOL_VERSION = 1
    const val BASE_PATH = "/api/connect/v1"
    const val PAIR_CODE_DIGITS = 8
    const val PAIR_CODE_TTL_MS = 120_000L
    const val LEASE_MS = 45_000L
    const val LEASE_RENEW_AFTER_MS = 15_000L
    const val NAV_COMMAND_MS = 2_000L
    const val TRANSPORT_COMMAND_MS = 5_000L
    const val SEEK_COMMAND_MS = 10_000L
    const val LONG_POLL_MS = 20_000L
    const val SAMPLE_INTERVAL_MS = 5_000L
    const val SYNC_INTERVAL_MS = 30_000L
    const val CHECKPOINT_DELTA_MS = 15_000L
    const val PREPARED_COMMIT_MS = 30_000L
    const val PAIR_CLAIM_FAILURE_LIMIT = 5
}

val ConnectNavigationActions = setOf("up", "down", "left", "right", "select", "back", "appHome")
val ConnectPlaybackActions = setOf(
    "setPlaying", "seekTo", "goLive", "setAudioTrack", "setSubtitleTrack",
    "setQuality", "setRate", "showInfo", "dismissInfo", "cancelNext", "stop", "slow",
)

const val CONNECT_AUTH_REQUIRED_MESSAGE = "Sign in or pair again."
const val CONNECT_GENERIC_CODE_ERROR = "That code is not valid. Ask the TV for a new code."
const val CONNECT_UPDATE_REQUIRED_MESSAGE = "Update Rooster TV to use this TV."

class ConnectException(
    val code: String,
    message: String,
    val httpStatus: Int = 0,
    val retryable: Boolean = false,
    val retryAfterMs: Long? = null,
    val operationId: String? = null,
) : Exception(message)

data class ConnectDevice(
    val receiverId: String,
    val name: String,
    val platform: String,
    val product: String,
    val edition: String,
    val presence: String,
    val status: String,
    val blocked: Boolean,
    val capabilitiesRevision: Int,
    val capabilities: JsonObject? = null,
) {
    val available: Boolean get() = status == "available" && presence != "offline"
    val requiresUpdate: Boolean get() = status == "update_required"
}

data class ConnectLease(
    val leaseId: String,
    val kind: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val renewAfterMs: Long,
)

data class ConnectAcquireResult(
    val status: String,
    val lease: ConnectLease? = null,
    val pendingId: String? = null,
    val requiredApprovals: List<String> = emptyList(),
    val expiresAtMs: Long? = null,
    val decisionDeadlineMs: Long? = null,
    val occupancyRevision: Long,
    val stateRevision: Long,
)

data class ConnectPrepareResult(
    val pendingId: String,
    val status: String,
    val requiredApprovals: List<String>,
    val expiresAtMs: Long,
    val decisionDeadlineMs: Long?,
    val preparedExpiresAtMs: Long?,
    val occupancyRevision: Long,
    val stateRevision: Long,
    val viewerRef: String?,
    val leaseKind: String?,
)

data class ConnectTrack(
    val id: String,
    val label: String? = null,
    val language: String? = null,
    val selected: Boolean = false,
) {
    val displayName: String get() = label?.takeIf { it.isNotBlank() } ?: language?.takeIf { it.isNotBlank() } ?: id
}

data class ConnectTracks(
    val audio: List<ConnectTrack> = emptyList(),
    val subtitles: List<ConnectTrack> = emptyList(),
) {
    val isEmpty: Boolean get() = audio.isEmpty() && subtitles.isEmpty()
}

data class ConnectSession(
    val sessionId: String,
    val itemId: String,
    val state: String,
    val watchConfirmed: Boolean,
    val positionMs: Long,
    val durationMs: Long?,
    val seekable: Boolean,
    val audioTrackId: String?,
    val subtitleTrackId: String?,
    val title: String?,
    val trackRevision: Long = 0L,
    val tracks: ConnectTracks? = null,
    val nextOffered: Boolean = false,
    val contentKind: String? = null,
)

data class ConnectStateSnapshot(
    val revision: Long,
    val occupancyRevision: Long,
    val generation: String,
    val availability: String,
    val guestGate: Boolean,
    val occupiedBy: String?,
    val current: ConnectSession?,
    val pendingStatus: String?,
    val pendingId: String?,
    val raw: JsonObject,
)

data class ConnectCommandReceipt(
    val accepted: Boolean,
    val commandId: String,
    val seq: Long?,
    val expiresAtMs: Long?,
    val stateRevision: Long?,
    val raw: JsonObject,
)

data class ConnectOperation(
    val requestId: String,
    val status: String,
    val httpStatus: Int,
    val errorCode: String?,
    val errorMessage: String?,
    val raw: JsonObject,
)

data class ConnectGuestGrant(
    val grantToken: String,
    val grantId: String,
    val receiverId: String,
    val generation: String,
    val receiverName: String,
    val guestLabel: String,
    val allowedActions: List<String>,
    val idleExpiresAtMs: Long?,
    val maxExpiresAtMs: Long?,
)

/**
 * Verified viewer binding for one transfer. [generation] changes on profile switch or sign-out.
 * The PIN never leaves the phone's local verification path and is never part of this context.
 */
data class ConnectViewerContext(
    val accountId: String?,
    val profileId: Int?,
    val profileUuid: String?,
    val generation: Long,
    val guest: ConnectGuestGrant? = null,
) {
    val isGuest: Boolean get() = guest != null
    val valid: Boolean
        get() = generation >= 0 && (isGuest || (!accountId.isNullOrBlank() && profileId != null && profileId >= 1 && !profileUuid.isNullOrBlank()))

    override fun toString(): String = "ConnectViewerContext(guest=$isGuest, profile=$profileId, generation=$generation)"
}

data class ConnectTransferContent(
    val kind: String,
    val catalogId: String? = null,
    val videoId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val stationId: String? = null,
    val region: String? = null,
    val feed: String? = null,
)

data class ConnectTransferNext(
    val ref: String,
    val content: ConnectTransferContent,
    val mediaRef: String? = null,
    val previewTitle: String? = null,
)

data class ConnectTransferItem(
    val content: ConnectTransferContent,
    val mediaRef: String? = null,
    val mediaSource: ConnectMediaSource? = null,
    val positionMs: Long = 0L,
    val audioLanguage: String? = null,
    val captions: JsonObject? = null,
    val previewTitle: String? = null,
    val next: ConnectTransferNext? = null,
) {
    override fun toString(): String =
        "ConnectTransferItem(kind=${content.kind}, mediaRef=${mediaRef != null}, hasSource=${mediaSource != null}, positionMs=$positionMs)"
}

sealed interface ConnectPhase {
    data object Idle : ConnectPhase
    data object Loading : ConnectPhase
    data object DevicesReady : ConnectPhase
    data class WaitingForApproval(val pendingId: String, val approvals: List<String>) : ConnectPhase
    data class Prepared(val pendingId: String) : ConnectPhase
    data object Playing : ConnectPhase
    data object GuestGate : ConnectPhase
    data class Failed(val message: String, val code: String) : ConnectPhase
}

data class ConnectRemoteState(
    val leaseId: String? = null,
    val leaseExpiresAtMs: Long? = null,
    val lastCommandSeq: Long? = null,
    val lastCommandId: String? = null,
    val pendingApprovals: List<String> = emptyList(),
)

data class ConnectUiState(
    val phase: ConnectPhase = ConnectPhase.Idle,
    val devices: List<ConnectDevice> = emptyList(),
    val selectedReceiverId: String? = null,
    val guest: ConnectGuestGrant? = null,
    val pendingId: String? = null,
    val prepareRequestId: String? = null,
    val snapshot: ConnectStateSnapshot? = null,
    val remote: ConnectRemoteState = ConnectRemoteState(),
    val error: String? = null,
    val errorCode: String? = null,
    val busy: Boolean = false,
    val hostOpen: Boolean = false,
    val stagedTitle: String? = null,
    val stagedCanHandoff: Boolean = false,
    val pendingPurpose: String? = null,
    val localCutoverActive: Boolean = false,
) {
    val selectedDevice: ConnectDevice? get() = devices.firstOrNull { it.receiverId == selectedReceiverId }
    val isGuest: Boolean get() = guest != null
    val hasStagedTransfer: Boolean get() = stagedTitle != null
    val hasRemote: Boolean get() = remote.leaseId != null
}

internal fun connectRedactedError(error: Throwable): Pair<String, String> {
    return when (error) {
        is ConnectException -> error.code to connectSafeMessage(error)
        else -> "UNAVAILABLE" to "The TV did not answer. Check the TV and try again."
    }
}

internal fun connectSafeMessage(error: ConnectException): String {
    return when (error.code) {
        "UPDATE_REQUIRED" -> CONNECT_UPDATE_REQUIRED_MESSAGE
        "AUTH_REQUIRED" -> CONNECT_AUTH_REQUIRED_MESSAGE
        "EXPIRED" -> CONNECT_GENERIC_CODE_ERROR
        "RATE_LIMITED" -> "Too many attempts. Wait and try again."
        "LOCAL_DECISION_REQUIRED" -> "Waiting for approval on the TV."
        "STALE_STATE" -> "The TV state changed. Refresh and try again."
        "OCCUPIED" -> "That TV is busy. Try again."
        "NO_EXACT_MATCH" -> "That item is not available here."
        "NOT_ALLOWED" -> "This action is not allowed."
        "UNSUPPORTED_MEDIA" -> "This TV cannot play that stream. Choose another stream or play on the phone."
        else -> (error.message ?: "").ifBlank { "The TV did not answer. Check the TV and try again." }
    }
}
