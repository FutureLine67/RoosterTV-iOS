package com.nuvio.app.connect

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max

/**
 * Phone-side Connect controller. One instance owns the device directory, guest grant, control
 * lease, pending request and remote state for the current app process.
 *
 * Security rules enforced here:
 * - Guest grant tokens live only in memory and never enter [ConnectUiState] or storage.
 * - A guest context never calls the account directory and never receives host profile IDs.
 * - PINs never cross the remote protocol; locks are resolved by the TV or the account flow.
 * - No media URL, header or token is written to logs or persisted state.
 */
class ConnectController(
    private val api: ConnectApi,
    private val scope: CoroutineScope,
    private val accountToken: () -> String?,
    private val signedIn: () -> Boolean,
    private val activeProfileId: () -> Int,
    private val activeProfileKey: () -> String = { "" },
    /** Name of the phone's active profile, when it has one. Shown on the TV as who is connected. */
    private val profileLabel: () -> String? = { null },
    controllerId: String = ConnectInstallationStorage.loadOrCreateControllerId(),
    installationId: String = ConnectInstallationStorage.loadOrCreateInstallationId(),
    private val installationSecret: String = ConnectInstallationStorage.loadOrCreateInstallationSecret(),
    private val nowMs: () -> Long = { connectNowMs() },
    private val localPlayback: () -> ConnectLocalPlayback = { ConnectPlaybackBridge.snapshot() },
    private val mediaSource: () -> ConnectMediaSource? = { ConnectPlaybackBridge.mediaSource() },
    private val onCutover: suspend () -> Long? = { null },
    private val onCutoverFailed: suspend () -> Unit = {},
    private val onCutoverCommitted: () -> Unit = {},
    private val onTransferConfirmed: () -> Unit = {},
    private val applyAnonymousReceipt: suspend (Int, ConnectAnonymousReceipt) -> Boolean = { _, _ -> false },
    // Slow TVs and software decoders can take 20 s or more to show the first frame.
    private val confirmTimeoutMs: Long = 45_000L,
    private val confirmPollMs: Long = 250L,
) {
    val controllerId: String = controllerId
    val installationId: String = installationId

    private val _ui = MutableStateFlow(ConnectUiState())
    val ui: StateFlow<ConnectUiState> = _ui.asStateFlow()

    private var guestToken: String? = null
    private val receiptManager = ConnectAnonymousReceiptManager(
        api, controllerId, installationSecret, activeProfileId, activeProfileKey,
        { !signedIn() }, applyAnonymousReceipt, nowMs
    )
    private var guestSignedIn: Boolean = false
    private var liveHistoryRefreshKey: String? = null
    private var liveHistoryRefreshedAtMs: Long = 0
    private var observeJob: Job? = null
    private var nextLookupJob: Job? = null
    private var nextLookupItem: String? = null
    private var nextLookupAttempts = 0
    private var autoplaySessionId: String? = null
    private var autoplayOriginProfile: Int? = null
    private val remoteMutex = Mutex()
    private var lastSeekTargetMs: Long? = null
    private var lastSeekSessionId: String? = null
    private var lastSeekAtMs: Long = 0L

    fun snapshot(): ConnectUiState = _ui.value

    suspend fun reconcileAnonymousReceipts() {
        if (receiptManager.retryPendingClaim() == true) {
            _ui.update { state ->
                if (state.error == "Guest history cannot be saved on this device.") {
                    state.copy(error = null, notice = "Guest history is now saved on this device.")
                } else state
            }
        }
        receiptManager.reconcile()
    }

    /** Shows a safe message without changing the selected TV or active request. */
    fun reportError(message: String) {
        _ui.update { it.copy(error = message) }
    }

    /** Runs a controller action and maps errors into visible state. */
    fun launch(block: suspend ConnectController.() -> Unit): Job = scope.launch {
        _ui.update { it.copy(busy = true, error = null) }
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ConnectApiException) {
            _ui.update { state ->
                state.copy(
                    error = error.message,
                    waitingForApproval = false,
                    pendingStatus = null,
                )
            }
        } catch (_: Throwable) {
            _ui.update { it.copy(error = "The action could not be completed. Try again.", waitingForApproval = false) }
        } finally {
            _ui.update { state -> state.copy(busy = false, localPlayback = localPlayback()) }
        }
    }

    suspend fun openSheet() {
        _ui.update {
            it.copy(
                sheetVisible = true,
                error = null,
                notice = null,
                localPlayback = localPlayback(),
            )
        }
        if (_ui.value.mode == ConnectMode.Account) refreshDirectory()
    }

    fun closeSheet() {
        ConnectPlaybackBridge.clearIfStaged()
        _ui.update {
            it.copy(
                sheetVisible = false,
                remoteVisible = false,
                error = null,
                notice = null,
                localPlayback = localPlayback(),
            )
        }
    }

    fun showRemote() {
        // Opening the remote sends no media request. It only shows devices and controls.
        _ui.update { it.copy(sheetVisible = true, remoteVisible = true, error = null, notice = null, localPlayback = localPlayback()) }
    }

    fun closeRemote() {
        _ui.update { it.copy(remoteVisible = false, error = null) }
    }

    suspend fun refreshDirectory() {
        if (_ui.value.mode == ConnectMode.Guest) {
            // Guests never read the host account directory.
            _ui.update { it.copy(directory = emptyList(), accountLiveHistory = emptyList(), accountLiveHistoryProfileId = null, accountLiveHistoryProfileKey = null) }
            return
        }
        val token = accountToken()
        if (!signedIn() || token.isNullOrBlank()) {
            _ui.update { it.copy(signedIn = false, directory = emptyList(), accountLiveHistory = emptyList(), accountLiveHistoryProfileId = null, accountLiveHistoryProfileKey = null) }
            return
        }
        val result = api.directory(token, controllerId)
        _ui.update { state ->
            val receivers = collapseDuplicateReceivers(result.receivers, state.selectedReceiver?.receiverId)
            val selected = state.selectedReceiver?.let { current ->
                receivers.firstOrNull { it.receiverId == current.receiverId } ?: current
            }
            state.copy(
                signedIn = true,
                mode = if (state.mode == ConnectMode.Guest) state.mode else ConnectMode.Account,
                directory = receivers,
                selectedReceiver = selected,
            )
        }
        reconcileAccountLiveHistory(token)
    }

    private suspend fun reconcileAccountLiveHistory(token: String) {
        val profileId = activeProfileId()
        val profileKey = activeProfileKey()
        val refreshKey = "$profileId:$profileKey"
        if (liveHistoryRefreshKey == refreshKey && nowMs() - liveHistoryRefreshedAtMs < 60_000L) return
        val page = try {
            api.liveHistory(token, profileId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        if (page.profileId != profileId || activeProfileId() != profileId ||
            activeProfileKey() != profileKey || !signedIn() || accountToken() != token) return
        val stationIds = page.items.asSequence()
            .filter { it.kind == "live" || it.kind == "catchup" }
            .sortedByDescending { it.lastWatchedMs }
            .mapNotNull { it.content.stationId?.takeIf(String::isNotBlank) }
            .toList()
        val accessible = com.nuvio.app.features.livetv.data.LiveTvRepository.displayChannels.value
            .filter(
                com.nuvio.app.features.livetv.sports.SportsWatchRules(
                    com.nuvio.app.features.livetv.data.LiveTvPreferences.currentUserState(),
                    com.nuvio.app.features.livetv.data.LiveTvPreferences.currentSettings(),
                    com.nuvio.app.features.livetv.sports.SportsRepository.settings.value,
                    emptySet(),
                    com.nuvio.app.features.livetv.parental.ParentalControls.unlocked.value,
                )::permitsLocal
            ).mapTo(HashSet()) { it.key }
        if (activeProfileId() != profileId || activeProfileKey() != profileKey || accountToken() != token) return
        val merged = if (accessible.isEmpty() && stationIds.isNotEmpty()) false else
            com.nuvio.app.features.livetv.data.LiveTvPreferences.mergeConnectRecentDurably(profileId, stationIds.filter { it in accessible })
        _ui.update {
            it.copy(accountLiveHistory = page.items, accountLiveHistoryProfileId = profileId,
                accountLiveHistoryProfileKey = profileKey)
        }
        if (!merged) return
        liveHistoryRefreshKey = refreshKey
        liveHistoryRefreshedAtMs = nowMs()
    }

    /**
     * Account TVs (signed in to the same account) connect directly, without a code.
     * A guest TV is not in this list; use "Connect with code" for it.
     */
    suspend fun selectReceiver(receiver: ReceiverSummary) {
        if (_ui.value.mode == ConnectMode.Guest) clearGuestState()
        if (receiver.blocked) {
            throw ConnectApiException("NOT_ALLOWED", "This TV is blocked on this phone.")
        }
        _ui.update {
            it.copy(
                mode = ConnectMode.Account,
                selectedReceiver = receiver,
                generation = null,
                lease = null,
                pendingStatus = null,
                waitingForApproval = false,
                snapshot = null,
                activeSession = null,
                error = null,
                notice = null,
                controllerBlocked = receiver.blocked,
                guestLabel = null,
                guestExpiresAtMs = null,
                // Connecting a TV turns on full handoff: every new play goes to the TV.
                handoffEnabled = !receiver.blocked,
            )
        }
        val token = activeToken() ?: return
        val snapshot = api.state(token, receiver.receiverId, controllerId)
        applySnapshot(snapshot)
        // A previous auth failure stops the observer; selecting a TV again restarts it.
        startObserving()
    }

    suspend fun pairGuest(codeInput: String) {
        val digits = codeInput.filter { it.isDigit() }
        if (digits.length != 8) {
            throw ConnectApiException("INVALID_REQUEST", "Enter the 8-digit code shown on the TV.")
        }
        pairGuestRequest(code = digits)
    }

    suspend fun pairGuestQr(handle: String) {
        if (!Regex("^qr_[A-Za-z0-9_-]{3,157}$").matches(handle)) {
            throw ConnectApiException("INVALID_REQUEST", "That TV pairing QR is invalid. Enter its code instead.")
        }
        pairGuestRequest(qrHandle = handle)
    }

    private suspend fun pairGuestRequest(code: String? = null, qrHandle: String? = null) {
        val signedToken = if (signedIn()) accountToken() else null
        val body = ConnectBodies.guestClaim(
            controllerId = controllerId,
            installationSecret = installationSecret,
            code = code,
            qrHandle = qrHandle,
            profileName = profileLabel()?.takeIf { it.isNotBlank() },
        )
        val grant = api.claimGuest(signedToken, body)
        val receiptSaved = receiptManager.rememberClaim(grant, activeProfileId())
        guestToken = grant.grantToken
        guestSignedIn = signedToken != null
        _ui.update {
            it.copy(
                mode = ConnectMode.Guest,
                directory = emptyList(),
                selectedReceiver = ReceiverSummary(
                    receiverId = grant.receiverId,
                    name = grant.receiverName,
                    status = "available",
                    presence = "online",
                    capabilities = grant.capabilities,
                ),
                generation = grant.generation,
                guestLabel = grant.guestLabel,
                guestExpiresAtMs = grant.maxExpiresAtMs,
                lease = null,
                pendingStatus = null,
                waitingForApproval = false,
                snapshot = null,
                activeSession = null,
                notice = "Connected to ${grant.receiverName.ifBlank { "the TV" }}.",
                error = if (receiptSaved) null else "Guest history cannot be saved on this device.",
                controllerBlocked = false,
                // A fresh code pairing is connected: every new play goes to the TV.
                handoffEnabled = true,
            )
        }
        try {
            val snapshot = api.state(grant.grantToken, grant.receiverId, null)
            applySnapshot(snapshot)
        } catch (_: ConnectApiException) {
            // The grant is valid even if the first snapshot fetch fails; the next refresh retries.
        }
        // A rejected previous guest token stops the observer; a fresh pair restarts it.
        startObserving()
        if (receiptSaved) scope.launch { reconcileAnonymousReceipts() }
    }

    suspend fun waitForApproval(requestId: String, timeoutMs: Long = 20_000): OperationResult {
        val token = activeToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Pair with the TV again.")
        val queryController = if (_ui.value.mode == ConnectMode.Account) controllerId else null
        return api.operation(token, requestId, queryController)
    }

    suspend fun refreshSnapshot() {
        val state = _ui.value
        val receiver = state.selectedReceiver ?: return
        val token = activeToken() ?: return
        val queryController = if (state.mode == ConnectMode.Account) controllerId else null
        val snapshot = api.state(token, receiver.receiverId, queryController)
        applySnapshot(snapshot)
    }

    suspend fun waitForSnapshotOnce(waitMs: Long = 20_000): ConnectSnapshot {
        val state = _ui.value
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = activeToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Pair with the TV again.")
        val lastRevision = state.snapshot?.revision ?: 0
        val queryController = if (state.mode == ConnectMode.Account) controllerId else null
        val result = api.waitState(
            token,
            ConnectBodies.stateWait(
                receiverId = receiver.receiverId,
                lastRevision = lastRevision,
                waitMs = waitMs.coerceIn(0L, 20_000L),
                controllerId = queryController,
            ),
        )
        applySnapshot(result.snapshot)
        scheduleNextLookup(result.snapshot)
        confirmCurrentAdvance(result.snapshot)
        return result.snapshot
    }

    private fun scheduleNextLookup(snapshot: ConnectSnapshot) {
        val state = _ui.value
        val current = snapshot.current
        if (current?.itemId != nextLookupItem) {
            nextLookupJob?.cancel()
            nextLookupItem = current?.itemId
            nextLookupAttempts = 0
        }
        if (current == null || current.sessionId != autoplaySessionId || activeProfileId() != autoplayOriginProfile ||
            current.autoplaySuspended || !state.sheetVisible ||
            (current.mode != "handoff" && (current.mode != "local" || current.sourceMode != "tv" || state.mode == ConnectMode.Guest)) ||
            !com.nuvio.app.features.player.PlayerSettingsRepository.uiState.value.streamAutoPlayNextEpisodeEnabled
        ) {
            nextLookupJob?.cancel()
            return
        }
        if (nextLookupJob?.isActive == true || nextLookupAttempts >= 2) return
        val duration = current.durationMs ?: return
        if (duration <= 0 || current.positionMs < duration / 2 || duration - current.positionMs > 120_000) return
        val content = current.content?.let {
            runCatching { ConnectJson.decodeFromJsonElement(ConnectContent.serializer(), it) }.getOrNull()
        } ?: return
        if (content.kind != "episode") return
        val catalogId = content.catalogId ?: return
        val sessionId = current.sessionId ?: return
        val itemId = current.itemId ?: return
        val receiver = state.selectedReceiver ?: return
        val lease = state.lease ?: return
        val profile = activeProfileId()
        nextLookupAttempts++
        nextLookupJob = scope.launch {
            try {
                val resolved = if (current.mode == "handoff") {
                    com.nuvio.app.features.player.resolveConnectNextHandoff(
                        catalogId, "series", "series", content.season, content.episode,
                    ) ?: return@launch
                } else null
                val metadata = if (current.mode == "local") {
                    com.nuvio.app.features.player.resolveConnectNextMetadata(
                        catalogId, content.season, content.episode,
                    ) ?: return@launch
                } else null
                val latest = _ui.value
                if (!latest.sheetVisible || latest.snapshot?.current?.itemId != itemId ||
                    latest.snapshot?.current?.autoplaySuspended == true || activeProfileId() != profile ||
                    latest.lease?.leaseId != lease.leaseId) return@launch
                val token = activeToken() ?: return@launch
                val next = metadata ?: resolved?.let {
                    registerHandoffNext(it.next, it.source, token, receiver.receiverId, snapshot.generation)
                } ?: return@launch
                api.registerNext(token, buildJsonObject {
                    put("v", 1)
                    put("requestId", connectRequestId("next"))
                    put("receiverId", receiver.receiverId)
                    put("generation", snapshot.generation)
                    put("controllerId", controllerId)
                    put("leaseId", lease.leaseId)
                    put("sessionId", sessionId)
                    put("itemId", itemId)
                    put("next", ConnectJson.encodeToJsonElement(ConnectNext.serializer(), next))
                })
                if (nextLookupItem == itemId) nextLookupAttempts = 2
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // A transient lookup failure is not evidence that no streams exist.
            }
        }
    }

    private suspend fun confirmCurrentAdvance(snapshot: ConnectSnapshot) {
        val state = _ui.value
        val current = snapshot.current ?: return
        if (current.sessionId != autoplaySessionId || activeProfileId() != autoplayOriginProfile) return
        val intent = current.advanceIntent ?: return
        val lease = state.lease ?: return
        val receiver = state.selectedReceiver ?: return
        if (!canConfirmConnectAdvance(
                current, lease, state.sheetVisible,
                com.nuvio.app.features.player.PlayerSettingsRepository.uiState.value.streamAutoPlayNextEpisodeEnabled,
                nowMs(),
            )
        ) return
        val token = activeToken() ?: return
        val sessionId = current.sessionId ?: return
        api.confirmAdvance(token, kotlinx.serialization.json.buildJsonObject {
            put("v", 1)
            put("requestId", connectRequestId("advance-confirm"))
            put("receiverId", receiver.receiverId)
            put("generation", snapshot.generation)
            put("sessionId", sessionId)
            put("itemId", intent.itemId)
            put("controllerId", controllerId)
            put("leaseId", lease.leaseId)
            put("intentId", intent.intentId)
        })
    }

    suspend fun releaseControl() {
        val state = _ui.value
        val lease = state.lease ?: return
        val receiver = state.selectedReceiver ?: return
        val generation = state.generation ?: return
        val token = activeToken() ?: return
        try {
            api.release(
                token,
                ConnectBodies.release(receiver.receiverId, generation, controllerId, lease.leaseId),
            )
        } catch (_: ConnectApiException) {
            // Releasing an already expired lease is harmless.
        }
        _ui.update { it.copy(lease = null, pendingStatus = null, waitingForApproval = false) }
    }

    /**
     * Ends the connection with the TV: releases control and drops the selected TV. Playback on
     * the TV continues. In guest mode this also ends the guest grant on this phone.
     */
    suspend fun separateFromTv() {
        if (_ui.value.mode == ConnectMode.Guest) {
            try {
                releaseControl()
            } catch (_: Throwable) {
            }
            clearGuestState()
            _ui.update {
                it.copy(
                    handoffEnabled = false,
                    remoteVisible = false,
                    notice = "Separated from the TV. Guest access ended on this phone.",
                    error = null,
                )
            }
            if (signedIn() && !accountToken().isNullOrBlank()) refreshDirectory()
            return
        }
        releaseControl()
        _ui.update {
            it.copy(
                selectedReceiver = null,
                generation = null,
                lease = null,
                snapshot = null,
                activeSession = null,
                pendingStatus = null,
                waitingForApproval = false,
                remoteVisible = false,
                handoffEnabled = false,
                notice = "Separated from the TV. Playback continues on the TV.",
                error = null,
            )
        }
        runCatching { refreshDirectory() }
    }

    /** Stops sending new plays to the TV. The phone stays paired for the remote. */
    fun endHandoff() {
        _ui.update {
            if (it.selectedReceiver == null) it else it.copy(
                handoffEnabled = false,
                notice = "Handoff ended. Plays stay on this phone.",
                error = null,
            )
        }
    }

    /** Turns full handoff on again for the selected TV. */
    fun startHandoff() {
        _ui.update {
            val receiver = it.selectedReceiver
            if (receiver == null || it.controllerBlocked) it else it.copy(
                handoffEnabled = true,
                notice = "Handoff is on. Plays on this phone start on ${receiver.name.ifBlank { "the TV" }}.",
                error = null,
            )
        }
    }

    suspend fun renewLease() {
        val state = _ui.value
        val lease = state.lease ?: return
        val receiver = state.selectedReceiver ?: return
        val generation = state.generation ?: return
        val token = activeToken() ?: return
        val result = api.renew(
            token,
            ConnectBodies.renew(receiver.receiverId, generation, controllerId, lease.leaseId),
        )
        result.lease?.let { renewed -> _ui.update { it.copy(lease = renewed) } }
    }

    suspend fun leaveGuest() {
        if (_ui.value.mode == ConnectMode.Guest) {
            try {
                releaseControl()
            } catch (_: Throwable) {
            }
            clearGuestState()
            _ui.update {
                it.copy(
                    mode = ConnectMode.Account,
                    selectedReceiver = null,
                    snapshot = null,
                    activeSession = null,
                    guestLabel = null,
                    guestExpiresAtMs = null,
                    notice = "Guest access ended on this phone.",
                    error = null,
                    remoteVisible = false,
                    handoffEnabled = false,
                )
            }
            if (signedIn() && !accountToken().isNullOrBlank()) refreshDirectory()
        }
    }

    suspend fun cancelPending() {
        val state = _ui.value
        val pendingId = state.snapshot?.pending?.pendingId ?: state.pendingStatus?.let { null }
        val receiver = state.selectedReceiver ?: return
        val generation = state.generation ?: return
        val token = activeToken() ?: return
        if (pendingId == null) {
            _ui.update { it.copy(pendingStatus = null, waitingForApproval = false) }
            return
        }
        api.cancel(
            token,
            ConnectBodies.cancel(
                receiverId = receiver.receiverId,
                generation = generation,
                controllerId = controllerId,
                leaseId = state.lease?.leaseId,
                pendingId = pendingId,
            ),
        )
        _ui.update { it.copy(pendingStatus = null, waitingForApproval = false, notice = "Request cancelled.") }
    }

    /** Sends the stream currently selected or playing on the phone to the selected TV. */
    suspend fun sendCurrentStream(
        intent: ConnectTransferIntent? = null,
        fullHandoff: Boolean = false,
        nextSource: ConnectMediaSource? = null,
    ): ConnectActiveSession? {
        val local = localPlayback()
        val resolved = intent ?: run {
            val content = local.content ?: throw ConnectApiException(
                "INVALID_REQUEST",
                "Choose a playable movie, episode or channel first.",
            )
            ConnectTransferIntent(
                mode = "handoff",
                content = content,
                // Live TV always starts at the live edge; the service rejects any other position.
                positionMs = if (content.kind == "live") 0L else local.positionMs,
                playing = local.playing,
                preview = ConnectPreview(title = local.title?.takeIf { it.isNotBlank() }, artworkUrl = local.artworkUrl),
                mediaRef = null,
                audioLanguage = local.audioLanguage,
            )
        }
        if (resolved.mode == "handoff" && resolved.positionMs < 0) {
            throw ConnectApiException("INVALID_REQUEST", "The start position is not valid.")
        }
        return executeTransfer(resolved, fullHandoff = fullHandoff, nextSource = nextSource)
    }

    private suspend fun registerHandoffNext(
        next: ConnectNext?,
        nextSource: ConnectMediaSource?,
        token: String,
        receiverId: String,
        generation: String,
    ): ConnectNext? {
        if (next == null) return null
        val mediaRef = next.mediaRef?.takeIf { it.isNotBlank() } ?: run {
            val source = nextSource ?: return null
            val descriptor = try {
                ConnectMediaRules.descriptorFor(source, isGuest = _ui.value.mode == ConnectMode.Guest)
            } catch (_: Throwable) {
                return null
            }
            api.registerMediaReference(
                token,
                ConnectBodies.mediaReference(
                    receiverId = receiverId,
                    generation = generation,
                    controllerId = controllerId,
                    content = next.content,
                    descriptor = descriptor,
                ),
            ).mediaRef
        }
        return next.copy(mediaRef = mediaRef)
    }

    /** Resolves the current item through the TV's own sources. No phone media stream is sent. */
    suspend fun playUsingTv(content: ConnectContent? = null, preview: ConnectPreview? = null): ConnectActiveSession? {
        val local = localPlayback()
        val resolvedContent = content ?: local.content ?: throw ConnectApiException(
            "INVALID_REQUEST",
            "Choose a playable movie, episode or channel first.",
        )
        return executeTransfer(
            ConnectTransferIntent(
                mode = "local",
                content = resolvedContent,
                positionMs = 0L,
                playing = false,
                preview = preview ?: ConnectPreview(title = local.title?.takeIf { it.isNotBlank() }, artworkUrl = local.artworkUrl),
            ),
        )
    }

    private suspend fun executeTransfer(
        intent: ConnectTransferIntent,
        fullHandoff: Boolean = false,
        nextSource: ConnectMediaSource? = null,
    ): ConnectActiveSession? {
        val transferOriginProfile = activeProfileId()
        val transferSourceUrl = mediaSource()?.url
        val state = _ui.value
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = activeToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Sign in or pair with the TV.")
        val generation = ensureGeneration(receiver, token)
        var handoffPositionMs = if (intent.content.kind == "live") 0L else intent.positionMs.coerceAtLeast(0L)
        val profileId = when {
            _ui.value.mode == ConnectMode.Account && intent.mode == "handoff" -> activeProfileId()
            _ui.value.mode == ConnectMode.Guest && guestSignedIn -> activeProfileId()
            else -> null
        }
        val handoffMediaRef = if (intent.mode == "handoff") {
            intent.mediaRef?.takeIf { it.isNotBlank() } ?: run {
                val isGuest = _ui.value.mode == ConnectMode.Guest
                val descriptor = ConnectMediaRules.descriptorFor(mediaSource(), isGuest = isGuest)
                val registered = api.registerMediaReference(
                    token,
                    ConnectBodies.mediaReference(
                        receiverId = receiver.receiverId,
                        generation = generation,
                        controllerId = controllerId,
                        content = intent.content,
                        descriptor = descriptor,
                    ),
                )
                registered.mediaRef
            }
        } else null
        val handoffNext = if (intent.mode == "handoff" && intent.next != null) {
            runCatching {
                registerHandoffNext(
                    next = intent.next,
                    nextSource = nextSource,
                    token = token,
                    receiverId = receiver.receiverId,
                    generation = generation,
                )
            }.getOrNull()
        } else null
        // The observer renews the lease and the TV acknowledges commands or reports events while a
        // request waits. With older servers that invalidates the prepared request ("The TV state
        // changed. Ask again."), so prepare and commit are retried with a fresh snapshot.
        var cutoverReleased = false
        var cutoverAttempted = false
        var attempt = 0
        while (true) {
            attempt += 1
            val generationNow = ensureGeneration(receiver, token)
            // A guest on a busy TV gets a request-only lease; the TV approval flow promotes it on commit.
            val lease = ensureInteractiveLease(receiver, generationNow, token, allowRequestLease = true)
            val snapshot = freshTransferSnapshot(receiver, token)
            val prepareBody = ConnectBodies.prepare(
                receiverId = receiver.receiverId,
                generation = generationNow,
                controllerId = controllerId,
                leaseId = lease.leaseId,
                mode = intent.mode,
                occupancyRevision = snapshot.occupancyRevision,
                content = intent.content,
                positionMs = if (intent.mode == "handoff") handoffPositionMs else null,
                mediaRef = if (intent.mode == "handoff") handoffMediaRef else null,
                next = if (intent.mode == "handoff") handoffNext else null,
                preview = intent.preview,
                profileId = profileId,
                audioLanguage = intent.audioLanguage,
                profileName = profileLabel()?.takeIf { it.isNotBlank() },
            )
            val prepare = try {
                api.prepare(token, prepareBody)
            } catch (error: ConnectApiException) {
                if (error.code == "STALE_STATE" && attempt < TRANSFER_ATTEMPTS) {
                    runCatching { refreshSnapshot() }
                    continue
                }
                throw error
            }
            _ui.update {
                it.copy(
                    pendingStatus = prepare.status,
                    waitingForApproval = prepare.status == "awaiting_consent",
                    notice = when {
                        prepare.status == "awaiting_consent" -> "Waiting for approval on the TV."
                        else -> "Prepared. Starting on ${receiver.name.ifBlank { "the TV" }}."
                    },
                    error = null,
                )
            }
            var preparedRevision = prepare.stateRevision
            if (prepare.status == "awaiting_consent") {
                val deadline = prepare.expiresAtMs.takeIf { it > nowMs() } ?: (nowMs() + 125_000L)
                val approved = awaitPendingPrepared(prepare.pendingId, deadline)
                preparedRevision = approved.stateRevision
                _ui.update { it.copy(waitingForApproval = false, pendingStatus = "prepared", notice = "Approved. Starting on the TV.") }
            }
            if (prepare.status != "prepared" && prepare.status != "awaiting_consent") {
                throw ConnectApiException("EXPIRED", "The TV did not prepare this item. Try again.")
            }
            // The receiver is ready to open the item. Only now may the phone release its own player.
            if (!cutoverReleased) {
                try {
                    val local = localPlayback()
                    if (intent.mode == "handoff" && !fullHandoff && !local.staged && local.content == intent.content) {
                        if (mediaSource()?.url != transferSourceUrl) throw ConnectApiException("STALE_STATE", "The phone stream changed. Send it again.")
                        cutoverAttempted = true
                        val finalPosition = onCutover()
                        if (intent.content.kind != "live" && finalPosition != null) handoffPositionMs = finalPosition.coerceAtLeast(0L)
                    } else if (intent.mode == "handoff" && local.playing && !local.staged) {
                        throw ConnectApiException("LOCAL_DECISION_REQUIRED", "Stop the other item on your phone before sending this stream.")
                    }
                } catch (error: Throwable) {
                    runCatching {
                        api.cancel(
                            token,
                            ConnectBodies.cancel(receiver.receiverId, generationNow, controllerId, lease.leaseId, prepare.pendingId),
                        )
                    }
                    if (cutoverAttempted && activeProfileId() == transferOriginProfile) runCatching { onCutoverFailed() }
                    if (error is ConnectApiException) throw error
                    throw ConnectApiException("UNAVAILABLE", "The phone could not release its local playback.")
                }
                cutoverReleased = true
            }
            val commit = try {
                if (activeProfileId() != transferOriginProfile) throw ConnectApiException("STALE_STATE", "The phone profile changed. Send the item again.")
                api.commit(
                    token,
                    ConnectBodies.commit(
                        receiverId = receiver.receiverId,
                        generation = generationNow,
                        controllerId = controllerId,
                        leaseId = lease.leaseId,
                        pendingId = prepare.pendingId,
                        stateRevision = preparedRevision,
                        positionMs = if (intent.mode == "handoff") handoffPositionMs else null,
                    ),
                )
            } catch (error: Throwable) {
                // The prepared request was replaced or the occupancy changed. Refresh and try again.
                if (error is ConnectApiException && error.code == "STALE_STATE" && attempt < TRANSFER_ATTEMPTS) {
                    runCatching {
                        api.cancel(
                            token,
                            ConnectBodies.cancel(receiver.receiverId, generationNow, controllerId, lease.leaseId, prepare.pendingId),
                        )
                    }
                    runCatching { refreshSnapshot() }
                    continue
                }
                // The commit did not open anything on the TV: restore the local player if possible.
                runCatching {
                    api.cancel(
                        token,
                        ConnectBodies.cancel(receiver.receiverId, generationNow, controllerId, lease.leaseId, prepare.pendingId),
                    )
                }
                val definitivelyRejected = error is ConnectApiException && error.code in setOf(
                    "INVALID_REQUEST", "NOT_ALLOWED", "STALE_STATE", "EXPIRED", "LOCAL_DECISION_REQUIRED", "AUTH_REQUIRED")
                if (definitivelyRejected && cutoverAttempted && !fullHandoff && activeProfileId() == transferOriginProfile) {
                    runCatching { onCutoverFailed() }
                }
                if (error is ConnectApiException) throw error
                throw ConnectApiException(
                    "UNAVAILABLE",
                    if (fullHandoff) "The TV could not start this item. Try again."
                    else "The TV result is unknown. Check the TV; phone playback stays stopped.",
                )
            }
        val session = ConnectActiveSession(receiver.receiverId, commit.sessionId, commit.itemId)
        autoplaySessionId = commit.sessionId
        autoplayOriginProfile = transferOriginProfile
        _ui.update { state ->
            state.copy(
                activeSession = session,
                // A request-only lease becomes the interactive lease when the item commits.
                lease = state.lease?.let { current ->
                    if (current.leaseId == lease.leaseId && current.kind != "interactive") {
                        current.copy(kind = "interactive", expiresAtMs = nowMs() + LEASE_MS)
                    } else {
                        current
                    }
                },
                pendingStatus = null,
                waitingForApproval = false,
                notice = "Opening on ${receiver.name.ifBlank { "the TV" }}.",
                error = null,
            )
        }
        when (awaitTransferOutcome(receiver, generation, token, commit.sessionId, commit.itemId)) {
            TransferOutcome.Confirmed -> Unit
            TransferOutcome.TerminalFailure -> {
                if (cutoverAttempted && !fullHandoff && activeProfileId() == transferOriginProfile) runCatching { onCutoverFailed() }
                val message = if (fullHandoff) {
                    "The TV could not open this item. Try again."
                } else {
                    "The TV could not open this item. Local playback was restored."
                }
                _ui.update {
                    it.copy(
                        activeSession = null,
                        notice = null,
                        error = message,
                    )
                }
                throw ConnectApiException("UNAVAILABLE", message)
            }
            TransferOutcome.Unconfirmed -> {
                if (fullHandoff) {
                    // The TV may still be opening the item. Never stop it and never start a
                    // local phone player while full handoff is on.
                    val message = "The TV is still opening this item. Check the TV, then try again."
                    _ui.update {
                        it.copy(activeSession = null, notice = null, error = message)
                    }
                    throw ConnectApiException("UNAVAILABLE", message)
                }
                // A queued stop is not a release acknowledgement. Keep the phone stopped
                // until an authoritative terminal result prevents a second provider connection.
                val message = "The TV has not confirmed playback. Check the TV or use its remote; phone playback stays stopped."
                _ui.update { it.copy(notice = null, error = message) }
                throw ConnectApiException("UNAVAILABLE", message)
            }
        }
        if (cutoverAttempted) runCatching { onCutoverCommitted() }
        onTransferConfirmed()
        _ui.update {
            it.copy(
                notice = "Playing on ${receiver.name.ifBlank { "the TV" }}.",
                error = null,
            )
        }
        runCatching { refreshSnapshot() }
        return session
        }
    }

    /** Reads a fresh snapshot so prepare uses the TV's current occupancy revision. */
    private suspend fun freshTransferSnapshot(receiver: ReceiverSummary, token: String): ConnectSnapshot {
        val queryController = if (_ui.value.mode == ConnectMode.Account) controllerId else null
        val snapshot = api.state(token, receiver.receiverId, queryController)
        applySnapshot(snapshot)
        return snapshot
    }

    /**
     * Sends the stop for an unconfirmed open again with a new command until the TV ends the
     * session, the service says the session is stale or gone, or the retry window closes.
     */
    private fun launchStopRetries(
        token: String,
        receiver: ReceiverSummary,
        generation: String,
        leaseId: String,
        sessionId: String,
        itemId: String,
    ) {
        scope.launch {
            val deadline = nowMs() + STOP_RETRY_WINDOW_MS
            while (nowMs() < deadline) {
                delay(STOP_RETRY_DELAY_MS)
                if (activeToken() != token) return@launch
                val state = _ui.value
                val activeLease = state.lease
                    ?.takeIf { it.kind == "interactive" && it.expiresAtMs > nowMs() + 1_000L }
                    ?.leaseId ?: leaseId
                val result = runCatching {
                    api.command(
                        token,
                        ConnectBodies.command(
                            receiverId = receiver.receiverId,
                            generation = generation,
                            controllerId = controllerId,
                            leaseId = activeLease,
                            action = "stop",
                            args = JsonObject(emptyMap()),
                            expectedSessionId = sessionId,
                            expectedItemId = itemId,
                        ),
                    )
                }
                val failure = result.exceptionOrNull()
                if (failure is ConnectApiException) {
                    when (failure.code) {
                        "STALE_STATE", "EXPIRED", "NOT_ALLOWED", "AUTH_REQUIRED" -> return@launch
                    }
                }
                if (failure == null) {
                    val ended = try {
                        val queryController = if (_ui.value.mode == ConnectMode.Account) controllerId else null
                        val wait = api.waitState(
                            token,
                            ConnectBodies.stateWait(
                                receiverId = receiver.receiverId,
                                lastRevision = _ui.value.snapshot?.revision ?: 0,
                                waitMs = STOP_RETRY_WAIT_MS,
                                controllerId = queryController,
                            ),
                        )
                        applySnapshot(wait.snapshot)
                        val current = wait.snapshot.current
                        current == null || current.sessionId != sessionId || current.itemId != itemId || current.state == "ended"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: ConnectApiException) {
                        if (error.code == "AUTH_REQUIRED" || error.code == "EXPIRED" || error.code == "NOT_ALLOWED") return@launch
                        false
                    } catch (_: Throwable) {
                        false
                    }
                    if (ended) return@launch
                }
            }
        }
    }

    private enum class TransferOutcome { Confirmed, TerminalFailure, Unconfirmed }

    /**
     * Watches the committed session for a bounded time. Local playback stays paused in the
     * player until the TV confirms first presentation or reports success, so a failed open or a
     * terminal TV error can restore the phone player instead of leaving it stopped silently.
     */
    private suspend fun awaitTransferOutcome(
        receiver: ReceiverSummary,
        generation: String,
        token: String,
        sessionId: String,
        itemId: String,
    ): TransferOutcome {
        val timeoutMs = confirmTimeoutMs.coerceAtLeast(1L)
        val pollMs = confirmPollMs.coerceIn(1L, 1_000L)
        val waitMs = timeoutMs.coerceAtMost(1_500L)
        // A TV that switches player engine can briefly publish no current item or an ended
        // state between its old and new session. Keep waiting through that gap. A waitState
        // call can block for waitMs, so count polls by that wait and not by pollMs.
        val graceMs = (timeoutMs / 2).coerceAtMost(8_000L).coerceAtLeast(pollMs)
        val gracePolls = ((graceMs + waitMs - 1L) / waitMs).toInt().coerceAtLeast(1)
        val outcome = withTimeoutOrNull(timeoutMs) {
            var first = true
            var missingPolls = 0
            while (true) {
                val state = _ui.value
                val queryController = if (state.mode == ConnectMode.Account) controllerId else null
                val snapshot = try {
                    if (first) {
                        api.state(token, receiver.receiverId, queryController)
                    } else {
                        api.waitState(
                            token,
                            ConnectBodies.stateWait(
                                receiverId = receiver.receiverId,
                                lastRevision = state.snapshot?.revision ?: 0,
                                waitMs = waitMs,
                                controllerId = queryController,
                            ),
                        ).snapshot
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    null
                }
                first = false
                if (snapshot != null) {
                    applySnapshot(snapshot)
                    val current = snapshot.current
                    if (current == null ||
                        current.sessionId != sessionId ||
                        current.itemId != itemId ||
                        current.state == "ended"
                    ) {
                        missingPolls += 1
                        if (missingPolls >= gracePolls) {
                            return@withTimeoutOrNull TransferOutcome.TerminalFailure
                        }
                    } else {
                        missingPolls = 0
                        if (current.watchConfirmed ||
                            current.state == "playing" ||
                            current.state == "paused"
                        ) {
                            return@withTimeoutOrNull TransferOutcome.Confirmed
                        }
                    }
                }
                delay(pollMs)
            }
            @Suppress("UNREACHABLE_CODE")
            TransferOutcome.Unconfirmed
        }
        return outcome ?: TransferOutcome.Unconfirmed
    }

    private suspend fun awaitPendingPrepared(pendingId: String, deadlineMs: Long): ConnectSnapshot {
        if (_ui.value.snapshot?.pending?.pendingId != pendingId) {
            refreshSnapshot()
        }
        var latest: ConnectSnapshot? = _ui.value.snapshot
        while (true) {
            val pending = latest?.pending
            if (pending != null && pending.status == "prepared") return latest!!
            if (pending != null && (pending.status == "declined" || pending.status == "expired" || pending.status == "cancelled")) {
                throw ConnectApiException("EXPIRED", "The TV declined or closed the request.")
            }
            if (pending == null || (pending.pendingId != null && pending.pendingId != pendingId)) {
                throw ConnectApiException("EXPIRED", "The TV did not approve the request. Ask again.")
            }
            if (nowMs() > deadlineMs) {
                throw ConnectApiException("EXPIRED", "The TV did not answer in time.")
            }
            val remaining = (deadlineMs - nowMs()).coerceIn(250L, 20_000L)
            latest = waitForSnapshotOnce(remaining)
        }
    }

    private suspend fun ensureGeneration(receiver: ReceiverSummary, token: String): String {
        _ui.value.generation?.takeIf { it.isNotBlank() }?.let { return it }
        val snapshot = api.state(
            token,
            receiver.receiverId,
            if (_ui.value.mode == ConnectMode.Account) controllerId else null,
        )
        applySnapshot(snapshot)
        val generation = snapshot.generation
        if (generation.isBlank()) throw ConnectApiException("STALE_STATE", "This TV is not ready. Open Rooster TV on the TV and try again.")
        return generation
    }

    private suspend fun ensureInteractiveLease(
        receiver: ReceiverSummary,
        generation: String,
        token: String,
        allowRequestLease: Boolean = false,
    ): LeaseInfo {
        val existing = _ui.value.lease
        if (existing != null && existing.expiresAtMs > nowMs() + 2_000L &&
            (existing.kind == "interactive" || (allowRequestLease && existing.kind == "request"))
        ) return existing
        var pendingId: String? = null
        var deadline = nowMs() + 125_000L
        var requestOnly = false
        var attempts = 0
        while (attempts < 4) {
            attempts += 1
            val purpose = if (requestOnly) "request" else null
            val result = try {
                api.acquire(
                    token,
                    ConnectBodies.acquire(
                        receiverId = receiver.receiverId,
                        generation = generation,
                        controllerId = controllerId,
                        purpose = purpose,
                    ),
                )
            } catch (error: ConnectApiException) {
                // A guest on a busy TV is refused a full interactive lease. The service still
                // accepts a request-only lease, which the TV approval flow promotes on commit.
                if (!requestOnly && allowRequestLease && error.code == "NOT_ALLOWED") {
                    requestOnly = true
                    continue
                }
                throw error
            }
            if (result.status == "granted" && result.lease != null) {
                _ui.update {
                    it.copy(
                        lease = result.lease,
                        pendingStatus = null,
                        waitingForApproval = false,
                        error = null,
                    )
                }
                runCatching { refreshSnapshot() }
                return result.lease
            }
            if (result.status == "pending_local_decision") {
                pendingId = result.pendingId ?: pendingId
                deadline = result.expiresAtMs?.takeIf { it > nowMs() } ?: deadline
                _ui.update {
                    it.copy(
                        pendingStatus = "awaiting_consent",
                        waitingForApproval = true,
                        notice = "Waiting for approval on the TV.",
                        error = null,
                    )
                }
                if (pendingId == null) throw ConnectApiException("STALE_STATE", "The TV did not send a request ID.")
                awaitControlPrepared(pendingId, deadline)
                _ui.update { it.copy(waitingForApproval = false, pendingStatus = "prepared") }
            } else {
                throw ConnectApiException("STALE_STATE", "The TV did not grant control. Refresh and try again.")
            }
        }
        throw ConnectApiException("EXPIRED", "The TV did not approve control. Ask again.")
    }

    private suspend fun awaitControlPrepared(pendingId: String, deadlineMs: Long) {
        if (_ui.value.snapshot?.pending?.pendingId != pendingId) {
            refreshSnapshot()
        }
        var latest: ConnectSnapshot? = _ui.value.snapshot
        while (true) {
            val pending = latest?.pending
            if (pending != null && pending.status == "prepared") return
            if (pending != null && (pending.status == "declined" || pending.status == "expired" || pending.status == "cancelled")) {
                throw ConnectApiException("NOT_ALLOWED", "The TV declined control.")
            }
            if (pending == null) {
                // A decisions approval may be reflected without a pending block; try a fresh acquire.
                return
            }
            if (nowMs() > deadlineMs) throw ConnectApiException("EXPIRED", "The TV did not answer in time.")
            val remaining = (deadlineMs - nowMs()).coerceIn(250L, 20_000L)
            latest = waitForSnapshotOnce(remaining)
        }
    }

    /** Sends one remote key in the background so rapid D-pad presses are not blocked by busy. */
    fun pressRemote(key: String) {
        scope.launch {
            try {
                // One remote key at a time: rapid D-pad presses must not race lease setup.
                remoteMutex.withLock {
                    when (key) {
                        "play" -> setPlaying(true)
                        "pause" -> setPlaying(false)
                        "rewind" -> seekBy(-10_000L)
                        "forward" -> seekBy(10_000L)
                        "stop" -> stopPlayback()
                        "info" -> showInfo()
                        "infoOff" -> dismissInfo()
                        "live" -> goLive()
                        else -> navigate(key)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ConnectApiException) {
                _ui.update { state -> state.copy(error = error.message) }
            } catch (_: Throwable) {
                _ui.update { state -> state.copy(error = "The action could not be completed. Try again.") }
            }
        }
    }

    suspend fun sendCommand(action: String, args: JsonObject = JsonObject(emptyMap())) {
        val state = _ui.value
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = activeToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Sign in or pair with the TV.")
        val generation = ensureGeneration(receiver, token)
        val lease = ensureInteractiveLease(receiver, generation, token)
        val snapshot = _ui.value.snapshot
        val navigation = action in NAVIGATION_ACTIONS
        val expectedSessionId = if (navigation) null else snapshot?.current?.sessionId ?: state.activeSession?.sessionId
        val expectedItemId = if (navigation) null else snapshot?.current?.itemId ?: state.activeSession?.itemId
        if (!navigation && (expectedSessionId == null || expectedItemId == null)) {
            throw ConnectApiException("STALE_STATE", "Nothing is playing on the TV.")
        }
        val result = api.command(
            token,
            ConnectBodies.command(
                receiverId = receiver.receiverId,
                generation = generation,
                controllerId = controllerId,
                leaseId = lease.leaseId,
                action = action,
                args = args,
                expectedSessionId = expectedSessionId,
                expectedItemId = expectedItemId,
            ),
        )
        _ui.update {
            it.copy(
                lastCommand = "$action accepted" + (result.seq?.let { seq -> " (seq $seq)" } ?: ""),
                error = null,
            )
        }
        runCatching { refreshSnapshot() }
    }

    suspend fun setPlaying(playing: Boolean) = sendCommand(
        "setPlaying",
        buildJsonObject { put("playing", playing) },
    )

    suspend fun seekTo(positionMs: Long) {
        val snapshot = _ui.value.snapshot
        val target = positionMs.coerceAtLeast(0L)
        val duration = snapshot?.current?.durationMs
        val clamped = if (duration != null && duration > 0L) target.coerceAtMost(duration) else target
        sendCommand("seekTo", buildJsonObject { put("positionMs", clamped) })
        lastSeekTargetMs = clamped
        lastSeekSessionId = snapshot?.current?.sessionId
        lastSeekAtMs = nowMs()
    }

    suspend fun seekBy(deltaMs: Long) {
        val currentState = _ui.value.snapshot?.current
        val current = if (currentState != null && currentState.sessionId == lastSeekSessionId && nowMs() - lastSeekAtMs < 12_000L) {
            lastSeekTargetMs ?: currentState.positionMs
        } else {
            currentState?.positionMs ?: 0L
        }
        seekTo((current + deltaMs).coerceAtLeast(0L))
    }

    suspend fun stopPlayback() = sendCommand("stop", JsonObject(emptyMap()))

    suspend fun goLive() = sendCommand("goLive", JsonObject(emptyMap()))

    suspend fun cancelNext() = sendCommand("cancelNext", JsonObject(emptyMap()))

    suspend fun showInfo() = sendCommand("showInfo", JsonObject(emptyMap()))

    suspend fun dismissInfo() = sendCommand("dismissInfo", JsonObject(emptyMap()))

    suspend fun setAudioTrack(trackId: String) {
        if (trackId.isBlank() || trackId.length > 96) throw ConnectApiException("INVALID_REQUEST", "That audio track is not valid.")
        sendCommand("setAudioTrack", buildJsonObject { put("trackId", trackId) })
    }

    suspend fun setSubtitleTrack(trackId: String?) {
        if (trackId != null && (trackId.isBlank() || trackId.length > 96)) {
            throw ConnectApiException("INVALID_REQUEST", "That subtitle track is not valid.")
        }
        sendCommand(
            "setSubtitleTrack",
            buildJsonObject {
                if (trackId == null) put("trackId", JsonNull) else put("trackId", trackId)
            },
        )
    }

    suspend fun setRate(rate: Double) {
        if (!rate.isFinite() || rate < 0.25 || rate > 4.0) {
            throw ConnectApiException("INVALID_REQUEST", "Choose a speed between 0.25x and 4x.")
        }
        sendCommand("setRate", buildJsonObject { put("rate", rate) })
    }

    suspend fun setQuality(qualityId: String) {
        if (qualityId.isBlank() || qualityId.length > 96) {
            throw ConnectApiException("INVALID_REQUEST", "That quality is not valid.")
        }
        sendCommand("setQuality", buildJsonObject { put("qualityId", qualityId) })
    }

    suspend fun navigate(action: String) {
        if (action !in NAVIGATION_ACTIONS) throw ConnectApiException("INVALID_REQUEST", "That remote key is not valid.")
        sendCommand(action, buildJsonObject { put("screenRevision", 1) })
    }

    suspend fun blockThisPhoneOnReceiver() {
        val state = _ui.value
        if (state.mode != ConnectMode.Account) throw ConnectApiException("NOT_ALLOWED", "Leave guest mode first.")
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = accountToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Sign in again.")
        api.revoke(
            token,
            ConnectBodies.revoke(
                receiverId = receiver.receiverId,
                scope = "controller",
                controllerId = controllerId,
                targetControllerId = controllerId,
            ),
        )
        _ui.update {
            it.copy(
                controllerBlocked = true,
                lease = null,
                handoffEnabled = false,
                notice = "This phone is blocked on that TV.",
                error = null,
            )
        }
        runCatching { refreshDirectory() }
    }

    suspend fun endGuestSession() {
        val state = _ui.value
        if (state.mode != ConnectMode.Account) throw ConnectApiException("NOT_ALLOWED", "Only an account phone can end a guest session.")
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = accountToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Sign in again.")
        api.revoke(
            token,
            ConnectBodies.revoke(receiverId = receiver.receiverId, scope = "guest", controllerId = controllerId),
        )
        _ui.update { it.copy(notice = "Guest session ended. The TV now shows the Guest screen.", error = null) }
        runCatching { refreshSnapshot() }
    }

    suspend fun removeSelectedReceiver() {
        val state = _ui.value
        if (state.mode != ConnectMode.Account) throw ConnectApiException("NOT_ALLOWED", "Leave guest mode first.")
        val receiver = state.selectedReceiver ?: throw ConnectApiException("NO_EXACT_MATCH", "Choose a TV first.")
        val token = accountToken() ?: throw ConnectApiException("AUTH_REQUIRED", "Sign in again.")
        api.revoke(
            token,
            ConnectBodies.revoke(receiverId = receiver.receiverId, scope = "receiver", controllerId = controllerId),
        )
        _ui.update {
            it.copy(
                selectedReceiver = null,
                generation = null,
                lease = null,
                snapshot = null,
                activeSession = null,
                pendingStatus = null,
                waitingForApproval = false,
                handoffEnabled = false,
                notice = "TV removed from this account.",
                error = null,
            )
        }
        runCatching { refreshDirectory() }
    }

    /** Starts a single bounded state/lease observer for the visible Connect sheet. */
    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch {
            while (true) {
                val state = _ui.value
                if ((!state.sheetVisible && !state.remoteVisible) || state.selectedReceiver == null || activeToken() == null) {
                    kotlinx.coroutines.delay(1_000L)
                    continue
                }
                try {
                    // Renew guest leases too. A guest keeps one interactive lease, and an expired
                    // lease makes the stop command (sent when an open is not confirmed in time) fail.
                    // A lapsed lease is not an auth failure: drop it and keep the observer alive so
                    // a guest is not signed out and the next action simply acquires a new lease.
                    if (state.lease != null && (state.lease.expiresAtMs - nowMs()) < 25_000L) {
                        try {
                            renewLease()
                        } catch (error: ConnectApiException) {
                            if (error.code == "EXPIRED" || error.code == "STALE_STATE" || error.code == "NOT_ALLOWED") {
                                _ui.update { it.copy(lease = null) }
                            } else {
                                throw error
                            }
                        }
                    }
                    waitForSnapshotOnce(15_000L)
                } catch (error: ConnectApiException) {
                    if (error.code == "AUTH_REQUIRED" || error.code == "EXPIRED" || error.code == "NOT_ALLOWED") {
                        if (_ui.value.mode == ConnectMode.Guest) clearGuestState()
                        _ui.update { it.copy(lease = null, error = error.message) }
                        // Cancel only this observer job; a fresh pairing can already own observeJob.
                        coroutineContext[Job]?.cancel()
                        return@launch
                    }
                    kotlinx.coroutines.delay(1_000L)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    kotlinx.coroutines.delay(1_000L)
                }
            }
        }
    }

    fun stopObserving() {
        nextLookupJob?.cancel()
        observeJob?.cancel()
        observeJob = null
    }

    private fun activeToken(): String? =
        if (_ui.value.mode == ConnectMode.Guest) guestToken else accountToken()

    private fun clearGuestState() {
        guestToken = null
        guestSignedIn = false
        // A guest grant is single-session. When it ends, leave guest mode too, or the sheet
        // stays on a dead guest TV and every action fails with "Sign in or pair with the TV."
        _ui.update { state ->
            if (state.mode != ConnectMode.Guest) state else state.copy(
                mode = ConnectMode.Account,
                directory = emptyList(),
                selectedReceiver = null,
                generation = null,
                lease = null,
                snapshot = null,
                activeSession = null,
                pendingStatus = null,
                waitingForApproval = false,
                guestLabel = null,
                guestExpiresAtMs = null,
                remoteVisible = false,
                handoffEnabled = false,
            )
        }
    }

    private fun applySnapshot(snapshot: ConnectSnapshot) {
        _ui.update { state ->
            val previous = state.snapshot
            // A late response can carry an older snapshot than the one already shown.
            if (previous != null && previous.generation == snapshot.generation && snapshot.revision < previous.revision) {
                return@update state
            }
            val current = snapshot.current
            val session = if (current?.sessionId != null && current.itemId != null) {
                ConnectActiveSession(
                    receiverId = state.selectedReceiver?.receiverId ?: "",
                    sessionId = current.sessionId,
                    itemId = current.itemId,
                )
            } else if (snapshot.availability == "guest_gate" || snapshot.occupancyRevision == 0) {
                null
            } else {
                state.activeSession
            }
            state.copy(
                snapshot = snapshot,
                generation = snapshot.generation.takeIf { it.isNotBlank() } ?: state.generation,
                pendingStatus = snapshot.pending?.status ?: state.pendingStatus,
                activeSession = session,
                controllerBlocked = snapshot.availability == "blocked" || state.controllerBlocked,
            )
        }
    }
}

/**
 * A reinstall of the TV app creates a new receiver row; the old one stays offline forever and
 * looks like the same TV listed twice. When rows share name, platform and product, keep only
 * the best one unless every row of that group is online (two real TVs of the same model).
 */
internal fun collapseDuplicateReceivers(
    receivers: List<ReceiverSummary>,
    selectedId: String? = null,
): List<ReceiverSummary> {
    val groups = receivers.groupBy {
        Triple(
            it.name.trim().lowercase(),
            it.platform.trim().lowercase(),
            it.product.trim().lowercase(),
        )
    }
    val hidden = mutableSetOf<String>()
    for (group in groups.values) {
        if (group.size < 2 || group.all { it.status == "available" }) continue
        val keep = group.firstOrNull { it.receiverId == selectedId && it.status == "available" }
            ?: group.firstOrNull { it.status == "available" }
            ?: group.firstOrNull { it.receiverId == selectedId }
            ?: group.maxByOrNull { it.lastContactAtMs ?: it.lastUsedAtMs ?: 0L }
        group.forEach { if (it.receiverId != keep?.receiverId) hidden += it.receiverId }
    }
    return receivers.filter { it.receiverId !in hidden }
}

internal val NAVIGATION_ACTIONS = setOf("up", "down", "left", "right", "select", "back", "appHome")

private const val LEASE_MS = 45_000L
private const val TRANSFER_ATTEMPTS = 3
private const val STOP_RETRY_WINDOW_MS = 30_000L
private const val STOP_RETRY_DELAY_MS = 2_000L
private const val STOP_RETRY_WAIT_MS = 1_500L


// A cached successor or a prior lease alone cannot authorize the next item.
internal fun canConfirmConnectAdvance(
    current: ConnectCurrentState,
    lease: LeaseInfo,
    connectedControlsVisible: Boolean,
    autoplayEnabled: Boolean,
    nowMs: Long,
): Boolean {
    val intent = current.advanceIntent ?: return false
    return connectedControlsVisible && autoplayEnabled && !current.autoplaySuspended &&
        !intent.confirmed && current.state == "ended" && current.naturalEnded &&
        current.itemId == intent.itemId && lease.leaseId == intent.leaseId &&
        lease.expiresAtMs > nowMs && intent.expiresAtMs > nowMs
}
