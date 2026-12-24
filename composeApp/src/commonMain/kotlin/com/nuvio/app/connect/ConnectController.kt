package com.nuvio.app.connect

import com.nuvio.app.features.watchprogress.WatchProgressClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Phone-side Connect controller. One instance lives at the app root, outside screens.
 * It owns the current target, lease, pending request and remote command identity.
 * Guest grants, media URLs and tokens stay in memory and never enter navigation state or logs.
 */
class ConnectController(
    private val api: ConnectClient,
    private val installations: ConnectInstallationStore,
    private val tokenProvider: suspend () -> String?,
    private val clock: () -> Long = { WatchProgressClock.nowEpochMs() },
    private val localPlaybackGate: ConnectLocalCutoverGate = ConnectLocalPlaybackGate,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    // Slow TVs and software decoders can take 20 s or more to show the first frame.
    private val confirmTimeoutMs: Long = 45_000L,
    private val observeIntervalMs: Long = OBSERVE_INTERVAL_MS,
) {
    private val _state = MutableStateFlow(ConnectUiState())
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

    private var generation: String? = null
    private var activeViewer: ConnectViewerContext? = null
    private var prepareRequestId: String? = null
    private var pendingViewer: ConnectViewerContext? = null
    private var pendingReceiverId: String? = null
    private var pendingPositionMs: Long? = null
    private var lease: ConnectLease? = null
    private var leaseReceiverId: String? = null
    private var leaseGeneration: String? = null
    private var leaseToken: String? = null
    private var leaseControllerId: String? = null
    private var pendingKind: String? = null
    private var pendingGeneration: String? = null
    private var pendingTransfer: PendingTransfer? = null
    private var stagedViewer: ConnectViewerContext? = null
    private var stagedItem: ConnectTransferItem? = null
    private var cutoverSessionId: String? = null
    /** Session that the TV must confirm; the phone stops it when confirmation does not arrive. */
    private var confirmingSessionId: String? = null
    /** TV that the snapshot in [ConnectUiState] belongs to. */
    private var snapshotReceiverId: String? = null
    private var observeJob: Job? = null

    private data class PendingTransfer(
        val item: ConnectTransferItem? = null,
        val localContent: ConnectTransferContent? = null,
        val previewTitle: String? = null,
        val viewerRef: String? = null,
    )

    private val controllerId: String get() = installations.loadOrCreate().controllerId

    fun openHost() {
        _state.value = _state.value.copy(hostOpen = true)
        startObserving()
    }

    fun closeHost() {
        _state.value = _state.value.copy(hostOpen = false)
        stopObserving()
    }

    suspend fun openHostAndLoadDevices() {
        _state.value = _state.value.copy(hostOpen = true)
        startObserving()
        loadDevices()
    }

    /**
     * One bounded observer while the Connect sheet is visible. It renews the remote lease before
     * it expires and refreshes the TV snapshot, so approval prompts, the TV's first frame and
     * remote state arrive without a manual tap. A lease or network error is left for the next
     * tick or the next explicit action; it never drops a guest grant or stops the observer.
     */
    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch {
            while (_state.value.hostOpen) {
                delay(observeIntervalMs.coerceAtLeast(1L))
                if (!_state.value.hostOpen) break
                observeOnce()
            }
        }
    }

    private fun stopObserving() {
        observeJob?.cancel()
        observeJob = null
    }

    private suspend fun observeOnce() {
        if (_state.value.busy) return
        val target = _state.value.selectedReceiverId ?: return
        val context = pendingViewer ?: activeViewer ?: return
        if (!context.valid) return
        if (lease != null) {
            try {
                renewLeaseIfNeeded(context, reportErrors = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // The lease was dropped; the next explicit action acquires a new one.
            }
        }
        if (_state.value.pendingId != null) {
            refreshPending(context, reportErrors = false)
        } else {
            refreshSnapshot(context, target, reportErrors = false)
        }
    }

    /** Keep a verified item and viewer for the host sheet so the user can pick a TV, then send or cast. */
    suspend fun stageTransfer(viewer: ConnectViewerContext, item: ConnectTransferItem) {
        if (!viewer.valid) {
            fail("NOT_ALLOWED", "Profile is not verified.")
            return
        }
        stagedViewer = viewer
        stagedItem = item
        _state.value = _state.value.copy(
            hostOpen = true,
            stagedTitle = item.previewTitle ?: "Selected item",
            stagedCanHandoff = item.mediaRef != null || item.mediaSource != null,
            error = null,
            errorCode = null,
            phase = ConnectPhase.Idle,
        )
        startObserving()
        if (!_state.value.isGuest) loadDevices()
    }

    fun clearStaged() {
        stagedViewer = null
        stagedItem = null
        _state.value = _state.value.copy(stagedTitle = null, stagedCanHandoff = false)
    }

    suspend fun sendStagedHandoff() {
        val viewer = stagedViewer ?: return
        val item = stagedItem ?: return
        sendHandoff(viewer, item)
        if (_state.value.phase !is ConnectPhase.Failed) clearStaged()
    }

    suspend fun playStagedUsingTv() {
        val viewer = stagedViewer ?: return
        val item = stagedItem ?: return
        playUsingTv(viewer, item.content, item.previewTitle, viewerRef = item.mediaRef?.takeIf { viewer.isGuest })
        if (_state.value.phase !is ConnectPhase.Failed) clearStaged()
    }

    suspend fun loadDevices() {
        val token = tokenProvider()
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return
        }
        _state.value = _state.value.copy(phase = ConnectPhase.Loading, busy = true, error = null, errorCode = null)
        try {
            val devices = api.listReceivers(token, controllerId)
                .sortedWith(compareBy<ConnectDevice> { if (it.available) 0 else 1 }.thenBy { it.name.lowercase() })
            val selected = _state.value.selectedReceiverId?.takeIf { id -> devices.any { it.receiverId == id } }
            _state.value = _state.value.copy(
                devices = devices,
                selectedReceiverId = selected,
                phase = if (_state.value.isGuest) ConnectPhase.Idle else ConnectPhase.DevicesReady,
                busy = false,
                error = null,
                errorCode = null,
            )
        } catch (error: Throwable) {
            failFrom(error)
        }
    }

    fun selectReceiver(receiverId: String) {
        _state.value = _state.value.copy(selectedReceiverId = receiverId, error = null, errorCode = null)
    }

    /** Claims a TV code. The returned grant is kept only in memory. */
    suspend fun pairAsGuest(rawCode: String, visitorAccountToken: String? = null) {
        val code = normalizeGuestCode(rawCode)
        if (code == null) {
            fail("EXPIRED", CONNECT_GENERIC_CODE_ERROR)
            return
        }
        _state.value = _state.value.copy(busy = true, phase = ConnectPhase.Loading, error = null, errorCode = null)
        try {
            val token = visitorAccountToken ?: tokenProvider()
            val grant = api.claimGuestCode(token, installations.loadOrCreate(), code)
            generation = grant.generation
            _state.value = _state.value.copy(
                guest = grant,
                selectedReceiverId = grant.receiverId,
                busy = false,
                phase = ConnectPhase.Idle,
                devices = emptyList(),
                error = null,
                errorCode = null,
            )
        } catch (error: Throwable) {
            failFrom(error)
        }
    }

    /** Member Send this stream. Starts or prepares one item under the verified phone profile. */
    suspend fun sendHandoff(viewer: ConnectViewerContext, item: ConnectTransferItem, receiverId: String? = null) {
        beginTransfer(viewer, receiverId, PendingTransfer(item = item))
    }

    /** Member or guest Play using TV. Members keep the TV profile; a guest needs local host source approval. */
    suspend fun playUsingTv(
        viewer: ConnectViewerContext,
        content: ConnectTransferContent,
        previewTitle: String? = null,
        receiverId: String? = null,
        viewerRef: String? = null,
    ) {
        beginTransfer(
            viewer,
            receiverId,
            PendingTransfer(localContent = content, previewTitle = previewTitle, viewerRef = viewerRef),
        )
    }

    /** Member asks to take remote control of a TV that already has a playback owner. */
    suspend fun requestControl(
        viewer: ConnectViewerContext? = null,
        receiverId: String? = null,
    ) {
        val context = viewer ?: activeViewer ?: stagedViewer ?: return
        if (!context.valid) {
            fail("NOT_ALLOWED", "Profile is not verified.")
            return
        }
        val target = receiverId ?: _state.value.selectedReceiverId
        if (target.isNullOrBlank()) {
            fail("NO_EXACT_MATCH", "Choose a TV first.")
            return
        }
        val token = tokenFor(context)
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return
        }
        _state.value = _state.value.copy(busy = true, phase = ConnectPhase.Loading, error = null, errorCode = null)
        try {
            val snapshot = snapshotFor(api.getState(token, target, controllerId), target)
            if (snapshot.generation.isBlank()) throw ConnectException("STALE_STATE", ConnectJson.errorMessage("STALE_STATE"), 409)
            generation = snapshot.generation
            val acquired = api.acquireControl(token, target, snapshot.generation, controllerId)
            if (acquired.status == "pending_local_decision" || acquired.lease == null) {
                pendingKind = "control"
                pendingViewer = context
                pendingReceiverId = target
                pendingGeneration = snapshot.generation
                pendingTransfer = null
                _state.value = _state.value.copy(
                    busy = false,
                    selectedReceiverId = target,
                    pendingId = acquired.pendingId,
                    snapshot = snapshot,
                    pendingPurpose = acquired.requiredApprovals.firstOrNull(),
                    phase = ConnectPhase.WaitingForApproval(acquired.pendingId ?: "", acquired.requiredApprovals),
                    remote = _state.value.remote.copy(pendingApprovals = acquired.requiredApprovals),
                )
                return
            }
            rememberLease(acquired.lease, target, snapshot.generation, token)
            // The new lease belongs to this viewer; the remote session uses it from here on.
            activeViewer = context
            pendingKind = null
            pendingViewer = null
            pendingReceiverId = null
            _state.value = _state.value.copy(
                busy = false,
                selectedReceiverId = target,
                snapshot = snapshot,
                pendingId = null,
                pendingPurpose = null,
                phase = if (snapshot.current != null) ConnectPhase.Playing else ConnectPhase.Idle,
                error = null,
                errorCode = null,
            )
        } catch (error: Throwable) {
            // A failed re-acquire must not wipe a remote session that is already connected.
            failFrom(error)
        }
    }

    private suspend fun beginTransfer(
        viewer: ConnectViewerContext,
        requestedReceiverId: String?,
        transfer: PendingTransfer,
    ) {
        if (!viewer.valid) {
            fail("NOT_ALLOWED", "Profile is not verified.")
            return
        }
        val target = requestedReceiverId ?: _state.value.selectedReceiverId
        if (target.isNullOrBlank()) {
            fail("NO_EXACT_MATCH", "Choose a TV first.")
            return
        }
        val token = tokenFor(viewer)
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return
        }
        if (localPlaybackGate.isReleasedForTv) {
            restoreLocalCutover()
            _state.value = _state.value.copy(localCutoverActive = false)
        }
        _state.value = _state.value.copy(busy = true, phase = ConnectPhase.Loading, error = null, errorCode = null)
        try {
            prepareAndCommitTransfer(token, target, viewer, transfer)
        } catch (error: Throwable) {
            activeViewer = null
            failFrom(error)
        }
    }

    /**
     * Prepares and commits the transfer with a fresh snapshot per attempt. The TV and its observers
     * change state while a request waits, and older servers answered a commit with STALE_STATE
     * ("The TV state changed. Ask again.") for any state revision bump. The phone cannot avoid
     * that, so prepare and commit are tried up to [TRANSFER_ATTEMPTS] times. A retry drops the old
     * pending request, takes a fresh snapshot and prepares again with the TV's occupancy revision.
     */
    private suspend fun prepareAndCommitTransfer(
        token: String,
        target: String,
        viewer: ConnectViewerContext,
        transfer: PendingTransfer,
        startAttempt: Int = 1,
    ) {
        var attempt = startAttempt - 1
        var ready = transfer
        activeViewer = null
        while (attempt < TRANSFER_ATTEMPTS) {
            attempt += 1
            val snapshot = snapshotFor(api.getState(token, target, controllerId), target)
            if (snapshot.generation.isBlank()) {
                throw ConnectException("STALE_STATE", ConnectJson.errorMessage("STALE_STATE"), 409)
            }
            generation = snapshot.generation
            val leaseCheck = ensureInteractiveLease(token, target, snapshot.generation)
            val newLease = leaseCheck.lease
            if (newLease == null) {
                // The TV must approve control first.
                val acquired = leaseCheck.pending
                    ?: throw ConnectException("STALE_STATE", ConnectJson.errorMessage("STALE_STATE"), 409)
                pendingKind = "acquire"
                pendingViewer = viewer
                pendingReceiverId = target
                pendingGeneration = snapshot.generation
                pendingTransfer = ready
                pendingPositionMs = ready.item?.positionMs
                prepareRequestId = null
                _state.value = _state.value.copy(
                    busy = false,
                    selectedReceiverId = target,
                    snapshot = snapshot,
                    pendingId = acquired.pendingId,
                    pendingPurpose = acquired.requiredApprovals.firstOrNull(),
                    phase = ConnectPhase.WaitingForApproval(acquired.pendingId ?: "", acquired.requiredApprovals),
                    remote = _state.value.remote.copy(pendingApprovals = acquired.requiredApprovals),
                    error = null,
                    errorCode = null,
                )
                return
            }
            rememberLease(newLease, target, snapshot.generation, token)
            ready = ensureTransferMediaRef(token, target, snapshot.generation, viewer, ready)
            pendingTransfer = ready
            pendingPositionMs = ready.item?.positionMs
            val prepared = try {
                prepareTransfer(token, target, snapshot.generation, snapshot, viewer, newLease.leaseId, ready)
            } catch (error: Throwable) {
                if (isStaleState(error) && attempt < TRANSFER_ATTEMPTS) {
                    runCatching { refreshSnapshot(viewer, target) }
                    continue
                }
                throw error
            }
            pendingViewer = viewer
            pendingReceiverId = target
            pendingGeneration = snapshot.generation
            prepareRequestId = null
            if (prepared.status == "prepared") {
                try {
                    finishPreparedTransfer(token, target, snapshot.generation, snapshot, viewer, newLease.leaseId, prepared)
                    return
                } catch (error: Throwable) {
                    if (isStaleState(error) && attempt < TRANSFER_ATTEMPTS) {
                        // The prepared request was replaced or the occupancy changed. Drop it and retry.
                        runCatching {
                            api.cancelSession(token, target, snapshot.generation, controllerId, newLease.leaseId, prepared.pendingId)
                        }
                        pendingPlayerSetup()
                        runCatching { refreshSnapshot(viewer, target) }
                        continue
                    }
                    throw error
                }
            }
            pendingKind = "item"
            _state.value = _state.value.copy(
                busy = false,
                selectedReceiverId = target,
                snapshot = snapshot,
                pendingId = prepared.pendingId,
                pendingPurpose = prepared.requiredApprovals.firstOrNull(),
                phase = ConnectPhase.WaitingForApproval(prepared.pendingId, prepared.requiredApprovals),
                remote = _state.value.remote.copy(pendingApprovals = prepared.requiredApprovals),
                error = null,
                errorCode = null,
            )
            return
        }
    }

    /**
     * Returns the usable interactive lease, or the acquire result when the TV must approve control
     * first. A lease that is still valid is reused without another request.
     */
    private suspend fun ensureInteractiveLease(token: String, target: String, generationValue: String): LeaseCheck {
        val existing = lease
        if (existing != null && existing.kind == "interactive" && existing.expiresAtMs > clock() + 2_000L &&
            leaseReceiverId == target && leaseGeneration == generationValue && leaseToken == token
        ) {
            return LeaseCheck(existing)
        }
        val acquired = api.acquireControl(token, target, generationValue, controllerId)
        val granted = acquired.lease?.takeIf { acquired.status != "pending_local_decision" }
        return if (granted != null) LeaseCheck(granted) else LeaseCheck(null, acquired)
    }

    private fun isStaleState(error: Throwable): Boolean =
        error is ConnectException && error.code == "STALE_STATE"

    private data class LeaseCheck(val lease: ConnectLease?, val pending: ConnectAcquireResult? = null)

    private suspend fun ensureTransferMediaRef(
        token: String,
        target: String,
        generationValue: String,
        viewer: ConnectViewerContext,
        transfer: PendingTransfer,
    ): PendingTransfer {
        val item = transfer.item ?: return transfer
        val existing = item.mediaRef?.takeIf { it.isNotBlank() }
        val source = item.mediaSource
        if (existing != null) return transfer
        if (source == null) {
            throw ConnectException(
                "INVALID_REQUEST",
                "Pick a stream on the phone first, then send it to the TV.",
                400,
            )
        }
        val reference = api.registerMediaReference(
            token = token,
            receiverId = target,
            generation = generationValue,
            controllerId = controllerId,
            content = item.content,
            source = source,
            isGuest = viewer.isGuest,
        )
        return transfer.copy(item = item.copy(mediaRef = reference.mediaRef, mediaSource = null))
    }

    private suspend fun prepareTransfer(
        token: String,
        target: String,
        generationValue: String,
        snapshot: ConnectStateSnapshot,
        viewer: ConnectViewerContext,
        leaseId: String,
        transfer: PendingTransfer,
    ): ConnectPrepareResult {
        val item = transfer.item
        return if (item != null) {
            api.prepareHandoff(
                token = token,
                receiverId = target,
                generation = generationValue,
                controllerId = controllerId,
                leaseId = leaseId,
                viewer = viewer,
                occupancyRevision = snapshot.occupancyRevision,
                item = item,
            )
        } else {
            api.prepareLocal(
                token = token,
                receiverId = target,
                generation = generationValue,
                controllerId = controllerId,
                leaseId = leaseId,
                viewer = viewer,
                occupancyRevision = snapshot.occupancyRevision,
                content = transfer.localContent ?: ConnectTransferContent(kind = "movie"),
                previewTitle = transfer.previewTitle,
                viewerRef = transfer.viewerRef,
            )
        }
    }

    private suspend fun finishPreparedTransfer(
        token: String,
        target: String,
        generationValue: String,
        snapshot: ConnectStateSnapshot,
        viewer: ConnectViewerContext,
        leaseId: String,
        prepared: ConnectPrepareResult,
    ) {
        val revision = prepared.stateRevision
        commitWithCutover(
            token = token,
            target = target,
            viewer = viewer,
            generationValue = generationValue,
            leaseId = leaseId,
            pendingId = prepared.pendingId,
            stateRevision = revision,
            positionMs = pendingPositionMs,
        )
        pendingKind = null
        pendingViewer = null
        pendingReceiverId = null
        pendingTransfer = null
        pendingGeneration = null
        pendingPositionMs = null
        activeViewer = viewer
        _state.value = _state.value.copy(
            busy = false,
            selectedReceiverId = target,
            pendingId = null,
            pendingPurpose = null,
            snapshot = snapshot.copy(revision = revision),
            phase = ConnectPhase.Playing,
            remote = _state.value.remote.copy(pendingApprovals = emptyList()),
            error = null,
            errorCode = null,
            localCutoverActive = localPlaybackGate.isReleasedForTv,
        )
        refreshSnapshot(viewer, target)
    }

    /**
     * Stops local playback only at the commit boundary. If the commit call fails, local playback
     * resumes immediately. If the TV later ends the session before first frame, [refreshSnapshot]
     * restores it too.
     */
    private suspend fun commitWithCutover(
        token: String,
        target: String,
        viewer: ConnectViewerContext,
        generationValue: String,
        leaseId: String,
        pendingId: String,
        stateRevision: Long,
        positionMs: Long?,
    ): JsonObject {
        val released = localPlaybackGate.releaseForCutover()
        val committed = try {
            api.commitSession(
                token = token,
                receiverId = target,
                generation = generationValue,
                controllerId = controllerId,
                leaseId = leaseId,
                pendingId = pendingId,
                stateRevision = stateRevision,
                positionMs = positionMs,
            )
        } catch (error: Throwable) {
            if (released) localPlaybackGate.restoreAfterFailure()
            throw error
        }
        val sessionId = committed.string("sessionId")
        if (released) {
            cutoverSessionId = sessionId
            _state.value = _state.value.copy(localCutoverActive = true)
        }
        if (!sessionId.isNullOrBlank()) {
            // Every committed open must be confirmed by the TV or stopped, with or without a local player.
            confirmingSessionId = sessionId
            launchCutoverTimeout(
                token = token,
                target = target,
                viewer = viewer,
                generationValue = generationValue,
                leaseId = leaseId,
                sessionId = sessionId,
                itemId = committed.string("itemId").orEmpty(),
            )
        }
        return committed
    }

    private fun restoreLocalCutover(): Boolean {
        if (!localPlaybackGate.isReleasedForTv) return false
        cutoverSessionId = null
        return localPlaybackGate.restoreAfterFailure()
    }

    /**
     * Limits how long a committed transfer may stay unconfirmed. When the TV has not confirmed the
     * session within [confirmTimeoutMs], the TV did not play the item: the phone sends a stop for
     * it, restores local playback and keeps sending the stop until the TV ends the session.
     */
    private fun launchCutoverTimeout(
        token: String,
        target: String,
        viewer: ConnectViewerContext,
        generationValue: String,
        leaseId: String,
        sessionId: String,
        itemId: String,
    ) {
        scope.launch {
            delay(confirmTimeoutMs.coerceAtLeast(1L))
            if (confirmingSessionId != sessionId) return@launch
            // A confirmation can arrive while the screen does not poll. Check the TV before
            // stopping. A failed check is retried briefly and never stops a session the TV may
            // already be playing.
            var snapshot: ConnectStateSnapshot? = null
            for (attempt in 0 until CONFIRM_SNAPSHOT_ATTEMPTS) {
                snapshot = fetchSnapshot(token, target)
                if (snapshot != null) break
                if (attempt < CONFIRM_SNAPSHOT_ATTEMPTS - 1) delay(CONFIRM_SNAPSHOT_RETRY_MS)
            }
            if (snapshot != null) applySnapshot(snapshot, target)
            if (confirmingSessionId != sessionId) return@launch
            if (snapshot == null) {
                val message = "Could not check the TV. Playback was not stopped."
                _state.value = _state.value.copy(
                    phase = ConnectPhase.Failed(message, "UNAVAILABLE"),
                    error = message,
                    errorCode = "UNAVAILABLE",
                )
                return@launch
            }
            handleUnconfirmedTransfer(token, target, viewer, generationValue, leaseId, sessionId, itemId)
        }
    }

    private suspend fun fetchSnapshot(token: String, target: String): ConnectStateSnapshot? =
        try {
            api.getState(token, target, controllerId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    /** The TV did not confirm playback in time: stop the unconfirmed item and restore the phone player. */
    private suspend fun handleUnconfirmedTransfer(
        token: String,
        target: String,
        viewer: ConnectViewerContext,
        generationValue: String,
        leaseId: String,
        sessionId: String,
        itemId: String,
    ) {
        if (confirmingSessionId != sessionId) return
        val activeLease = usableLeaseId(leaseId)
        val stopGeneration = leaseGeneration?.takeIf { it.isNotBlank() } ?: generationValue
        runCatching { sendStopCommand(token, target, stopGeneration, activeLease, sessionId, itemId) }
        confirmingSessionId = null
        val restored = restoreLocalCutover()
        val message = if (restored) {
            "The TV did not confirm playback. Local playback was restored."
        } else {
            "The TV did not confirm playback. Pick the item again."
        }
        _state.value = _state.value.copy(
            phase = ConnectPhase.Failed(message, "UNAVAILABLE"),
            error = message,
            errorCode = "UNAVAILABLE",
            localCutoverActive = localPlaybackGate.isReleasedForTv,
        )
        launchStopRetries(token, target, viewer, stopGeneration, activeLease, sessionId, itemId)
    }

    /**
     * A stop command lives 5 s on the server. A slow TV can be between inbox polls when the first
     * stop is sent, so the stop is sent again with a new command until the TV ends the session,
     * the service says the session is stale or gone, or the retry window closes.
     */
    private fun launchStopRetries(
        token: String,
        target: String,
        viewer: ConnectViewerContext,
        generationValue: String,
        leaseId: String,
        sessionId: String,
        itemId: String,
    ) {
        scope.launch {
            val deadline = clock() + STOP_RETRY_WINDOW_MS
            while (clock() < deadline) {
                delay(STOP_RETRY_DELAY_MS)
                if (!isActiveConnectToken(viewer, token)) return@launch
                val stopGeneration = leaseGeneration?.takeIf { it.isNotBlank() } ?: generationValue
                val result = runCatching {
                    sendStopCommand(token, target, stopGeneration, usableLeaseId(leaseId), sessionId, itemId)
                }
                val failure = result.exceptionOrNull()
                if (failure is ConnectException && failure.code in stopRetryStopCodes) {
                    return@launch
                }
                if (failure == null) {
                    val ended = try {
                        val wait = api.waitState(
                            token = token,
                            receiverId = target,
                            lastRevision = _state.value.snapshot?.revision ?: 0L,
                            waitMs = STOP_RETRY_WAIT_MS,
                            controllerId = controllerId,
                        )
                        if (!isOlderSnapshot(wait, target)) {
                            if (wait.generation.isNotBlank()) generation = wait.generation
                            snapshotReceiverId = target
                            _state.value = _state.value.copy(snapshot = wait)
                        }
                        val current = (_state.value.snapshot ?: wait).current
                        current == null || current.sessionId != sessionId || current.itemId != itemId || current.state == "ended"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: ConnectException) {
                        if (error.code in stopRetryStopCodes) return@launch
                        false
                    } catch (_: Throwable) {
                        false
                    }
                    if (ended) return@launch
                }
            }
        }
    }

    private suspend fun sendStopCommand(
        token: String,
        target: String,
        generationValue: String,
        leaseId: String,
        sessionId: String,
        itemId: String,
    ) {
        api.sendCommand(
            token = token,
            receiverId = target,
            generation = generationValue,
            controllerId = controllerId,
            leaseId = leaseId,
            action = "stop",
            args = buildJsonObject { },
            expectedSessionId = sessionId,
            expectedItemId = itemId,
        )
    }

    /** Uses the current lease while it is still valid, or the lease that started the transfer. */
    private fun usableLeaseId(fallback: String): String {
        val current = lease ?: return fallback
        return if (current.kind == "interactive" && current.expiresAtMs > clock() + 1_000L) current.leaseId else fallback
    }

    private suspend fun isActiveConnectToken(viewer: ConnectViewerContext, token: String): Boolean =
        if (viewer.isGuest) {
            val guest = _state.value.guest ?: viewer.guest
            guest?.grantToken == token
        } else {
            tokenProvider() == token
        }

    /** True when a snapshot of the same TV generation is older than the one already shown for that TV. */
    private fun isOlderSnapshot(snapshot: ConnectStateSnapshot, target: String): Boolean {
        val previous = _state.value.snapshot ?: return false
        if (snapshotReceiverId != target) return false
        return previous.generation == snapshot.generation && snapshot.revision < previous.revision
    }

    /** A late response must not replace a newer snapshot of the same TV; records the snapshot's TV. */
    private fun snapshotFor(snapshot: ConnectStateSnapshot, target: String): ConnectStateSnapshot {
        if (isOlderSnapshot(snapshot, target)) return _state.value.snapshot ?: snapshot
        snapshotReceiverId = target
        return snapshot
    }

    /**
     * Call when the TV may have decided (or on a visible-screen tick). Commits only a prepared pending
     * request with a fresh stateRevision. Declined, expired or replaced requests clear the local pending.
     */
    suspend fun refreshPending(
        viewer: ConnectViewerContext? = pendingViewer ?: activeViewer,
        reportErrors: Boolean = true,
    ) {
        val pendingId = _state.value.pendingId ?: return
        val target = pendingReceiverId ?: _state.value.selectedReceiverId ?: return
        val context = viewer ?: return
        if (!context.valid) return
        if (pendingViewer != null && pendingViewer?.generation != context.generation) return
        val token = tokenFor(context) ?: return
        try {
            val snapshot = api.getState(token, target, controllerId)
            if (snapshot.generation.isNotBlank()) generation = snapshot.generation
            // A late response can carry an older snapshot than the one already shown.
            if (isOlderSnapshot(snapshot, target)) return
            snapshotReceiverId = target
            val kind = pendingKind
            if (snapshot.pendingId == pendingId && snapshot.pendingStatus == "prepared") {
                if (kind == "acquire" || kind == "control") {
                    // The TV approved a control transfer. Acquire consumes the approval once.
                    val acquired = api.acquireControl(
                        token = token,
                        receiverId = target,
                        generation = snapshot.generation.ifBlank { pendingGeneration ?: requireGeneration() },
                        controllerId = controllerId,
                    )
                    val newLease = acquired.lease
                    if (newLease != null) {
                        rememberLease(
                            newLease,
                            target,
                            snapshot.generation.ifBlank { pendingGeneration ?: requireGeneration() },
                            token,
                        )
                        if (kind == "control") {
                            pendingKind = null
                            pendingPlayerSetup()
                            activeViewer = context
                            _state.value = _state.value.copy(
                                pendingId = null,
                                pendingPurpose = null,
                                snapshot = snapshot,
                                phase = if (snapshot.current != null) ConnectPhase.Playing else ConnectPhase.Idle,
                                remote = _state.value.remote.copy(pendingApprovals = emptyList()),
                                error = null,
                                errorCode = null,
                            )
                            refreshSnapshot(context, target)
                        } else {
                            val transfer = pendingTransfer
                            if (transfer == null) {
                                pendingPlayerSetup()
                                _state.value = _state.value.copy(pendingId = null, pendingPurpose = null, phase = ConnectPhase.Idle)
                            } else {
                                // Control is granted. Prepare and commit with fresh state; a stale
                                // answer starts over with a new prepare.
                                pendingKind = null
                                pendingViewer = context
                                pendingReceiverId = target
                                pendingGeneration = snapshot.generation.ifBlank { pendingGeneration ?: requireGeneration() }
                                prepareAndCommitTransfer(token, target, context, transfer)
                            }
                        }
                        return
                    }
                    _state.value = _state.value.copy(snapshot = snapshot)
                    return
                }
                val activeLease = requireLease()
                val generationValue = snapshot.generation.ifBlank { requireGeneration() }
                try {
                    commitWithCutover(
                        token = token,
                        target = target,
                        viewer = context,
                        generationValue = generationValue,
                        leaseId = activeLease.leaseId,
                        pendingId = pendingId,
                        stateRevision = snapshot.revision,
                        positionMs = pendingPositionMs,
                    )
                } catch (error: Throwable) {
                    val transfer = pendingTransfer
                    if (isStaleState(error) && transfer != null) {
                        // The prepared request was replaced or the occupancy changed: drop it and retry.
                        runCatching {
                            api.cancelSession(token, target, generationValue, controllerId, activeLease.leaseId, pendingId)
                        }
                        pendingKind = null
                        pendingPlayerSetup()
                        _state.value = _state.value.copy(pendingId = null, pendingPurpose = null)
                        prepareAndCommitTransfer(token, target, context, transfer, startAttempt = 2)
                        return
                    }
                    throw error
                }
                pendingKind = null
                pendingPlayerSetup()
                activeViewer = context
                _state.value = _state.value.copy(
                    pendingId = null,
                    pendingPurpose = null,
                    snapshot = snapshot,
                    phase = ConnectPhase.Playing,
                    remote = _state.value.remote.copy(pendingApprovals = emptyList()),
                    error = null,
                    errorCode = null,
                    localCutoverActive = localPlaybackGate.isReleasedForTv,
                )
                refreshSnapshot(context, target)
            } else if (snapshot.pendingId == pendingId && snapshot.pendingStatus == "awaiting_consent") {
                _state.value = _state.value.copy(snapshot = snapshot)
            } else {
                pendingKind = null
                pendingPlayerSetup()
                _state.value = _state.value.copy(
                    pendingId = null,
                    pendingPurpose = null,
                    snapshot = snapshot,
                    phase = when {
                        snapshot.current != null && activeViewer != null -> ConnectPhase.Playing
                        snapshot.current != null && lease != null -> ConnectPhase.Playing
                        snapshot.guestGate -> ConnectPhase.GuestGate
                        else -> ConnectPhase.Idle
                    },
                    remote = _state.value.remote.copy(pendingApprovals = emptyList()),
                    error = "The request is no longer waiting.",
                )
                // A dismissed control prompt leaves no active viewer; a prepared request still owns its viewer.
                if (kind == "acquire" || kind == "control") {
                    activeViewer = null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (reportErrors) failFrom(error)
        }
    }

    private fun pendingPlayerSetup() {
        pendingViewer = null
        pendingReceiverId = null
        pendingGeneration = null
        pendingTransfer = null
        pendingPositionMs = null
    }

    suspend fun refreshSnapshot(
        viewer: ConnectViewerContext? = activeViewer,
        receiverId: String? = _state.value.selectedReceiverId,
        reportErrors: Boolean = true,
    ) {
        val target = receiverId ?: return
        val context = viewer ?: return
        val token = tokenFor(context) ?: return
        try {
            val snapshot = api.getState(token, target, controllerId)
            applySnapshot(snapshot, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (reportErrors) failFrom(error)
        }
    }

    /** Applies one loaded snapshot with the order guard and the confirmation / cutover handling. */
    private fun applySnapshot(snapshot: ConnectStateSnapshot, target: String) {
        if (snapshot.generation.isNotBlank()) generation = snapshot.generation
        // A late response can carry an older snapshot than the one already shown.
        if (isOlderSnapshot(snapshot, target)) return
        snapshotReceiverId = target
        val current = snapshot.current
        if (confirmingSessionId != null) {
            val key = confirmingSessionId
            val stillOpening = current != null && current.sessionId == key &&
                !current.watchConfirmed &&
                current.state != "playing" && current.state != "paused" && current.state != "buffering"
            if (!stillOpening) confirmingSessionId = null
        }
        if (localPlaybackGate.isReleasedForTv) {
            val ownsCutover = cutoverSessionId == null || current?.sessionId == cutoverSessionId
            if (current?.watchConfirmed == true && ownsCutover) {
                localPlaybackGate.finishTvOwnership()
                cutoverSessionId = null
            } else if (cutoverSessionId != null && (current == null || current.sessionId != cutoverSessionId)) {
                val restored = restoreLocalCutover()
                val message = if (restored) {
                    "The TV did not start playback. Local playback was restored."
                } else {
                    "The TV did not start playback. Pick the item again."
                }
                _state.value = _state.value.copy(
                    snapshot = snapshot,
                    selectedReceiverId = target,
                    phase = ConnectPhase.Failed(message, "STALE_STATE"),
                    error = message,
                    errorCode = "STALE_STATE",
                    localCutoverActive = false,
                )
                return
            }
        }
        val phase = when {
            _state.value.pendingId != null && snapshot.pendingId == _state.value.pendingId -> _state.value.phase
            snapshot.current != null -> ConnectPhase.Playing
            snapshot.guestGate -> ConnectPhase.GuestGate
            else -> ConnectPhase.Idle
        }
        _state.value = _state.value.copy(
            snapshot = snapshot,
            selectedReceiverId = target,
            phase = phase,
            localCutoverActive = localPlaybackGate.isReleasedForTv,
        )
    }

    /** Poll target used while a committed handoff is waiting for the TV's first frame. */
    suspend fun refreshActiveSnapshot() {
        val viewer = activeViewer ?: return
        refreshSnapshot(viewer, _state.value.selectedReceiverId)
    }

    suspend fun renewLeaseIfNeeded(viewer: ConnectViewerContext? = activeViewer, reportErrors: Boolean = true) {
        val current = lease ?: return
        val now = clock()
        if (current.expiresAtMs - now > current.renewAfterMs) return
        val token = viewer?.let { tokenFor(it) } ?: leaseToken ?: return
        val contextViewer = viewer ?: activeViewer ?: return
        if (!contextViewer.valid) return
        try {
            val result = api.renewControl(
                token = token,
                receiverId = leaseReceiverId ?: return,
                generation = leaseGeneration ?: return,
                controllerId = leaseControllerId ?: controllerId,
                leaseId = current.leaseId,
            )
            result.lease?.let { renewed ->
                lease = renewed
                _state.value = _state.value.copy(
                    remote = _state.value.remote.copy(leaseExpiresAtMs = renewed.expiresAtMs),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (error is ConnectException && (error.code == "STALE_STATE" || error.code == "EXPIRED" || error.code == "AUTH_REQUIRED")) {
                lease = null
                _state.value = _state.value.copy(remote = _state.value.remote.copy(leaseId = null, leaseExpiresAtMs = null))
            }
            if (reportErrors) failFrom(error)
        }
    }

    suspend fun sendCommand(
        viewer: ConnectViewerContext? = activeViewer,
        action: String,
        args: JsonObject = buildJsonObject { },
        expectedSessionId: String? = _state.value.snapshot?.current?.sessionId?.takeIf { action !in ConnectNavigationActions },
        expectedItemId: String? = _state.value.snapshot?.current?.itemId?.takeIf { action !in ConnectNavigationActions },
    ): ConnectCommandReceipt? {
        val currentViewer = viewer ?: activeViewer
        if (currentViewer == null || currentViewer.generation != activeViewer?.generation) {
            fail("NOT_ALLOWED", "This remote session belongs to another profile or request.")
            return null
        }
        val token = tokenFor(currentViewer)
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return null
        }
        val activeLease = lease
        if (activeLease == null) {
            fail("STALE_STATE", "The remote connection is no longer active.")
            return null
        }
        if (action !in ConnectNavigationActions && (expectedSessionId.isNullOrBlank() || expectedItemId.isNullOrBlank())) {
            fail("STALE_STATE", "Nothing is playing on the TV.")
            return null
        }
        return try {
            val receipt = api.sendCommand(
                token = token,
                receiverId = leaseReceiverId ?: _state.value.selectedReceiverId ?: return null,
                generation = leaseGeneration ?: requireGeneration(),
                controllerId = leaseControllerId ?: controllerId,
                leaseId = activeLease.leaseId,
                action = action,
                args = args,
                expectedSessionId = expectedSessionId,
                expectedItemId = expectedItemId,
            )
            _state.value = _state.value.copy(
                remote = _state.value.remote.copy(lastCommandSeq = receipt.seq, lastCommandId = receipt.commandId),
                error = null,
                errorCode = null,
            )
            receipt
        } catch (error: Throwable) {
            if (error is ConnectException && error.code in connectLeaseLossCodes) {
                clearLease()
                _state.value = _state.value.copy(
                    remote = _state.value.remote.copy(leaseId = null, leaseExpiresAtMs = null, pendingApprovals = emptyList()),
                )
                // Refetch instead of retrying the stale command.
                refreshSnapshot(currentViewer, _state.value.selectedReceiverId)
            }
            failFrom(error)
            null
        }
    }

    suspend fun setPlaying(playing: Boolean, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "setPlaying", buildJsonObject { put("playing", playing) })

    suspend fun seekTo(positionMs: Long, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "seekTo", buildJsonObject { put("positionMs", positionMs.coerceAtLeast(0)) })

    suspend fun goLive(viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "goLive", buildJsonObject { })

    suspend fun stopPlayback(viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "stop", buildJsonObject { })

    suspend fun setAudioTrack(trackId: String, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "setAudioTrack", buildJsonObject { put("trackId", trackId) })

    suspend fun setSubtitleTrack(trackId: String?, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "setSubtitleTrack", buildJsonObject {
            if (trackId == null) put("trackId", JsonNull) else put("trackId", trackId)
        })

    suspend fun showInfo(viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "showInfo", buildJsonObject { })

    suspend fun dismissInfo(viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "dismissInfo", buildJsonObject { })

    suspend fun cancelNext(viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "cancelNext", buildJsonObject { })

    suspend fun setQuality(qualityId: String, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "setQuality", buildJsonObject { put("qualityId", qualityId) })

    suspend fun setRate(rate: Double, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? =
        sendCommand(viewer, "setRate", buildJsonObject { put("rate", rate.coerceIn(0.25, 4.0)) })

    suspend fun navigate(direction: String, viewer: ConnectViewerContext? = activeViewer): ConnectCommandReceipt? {
        if (direction !in ConnectNavigationActions) {
            fail("INVALID_REQUEST", "This remote key is not supported.")
            return null
        }
        val screenRevision = _state.value.snapshot?.revision ?: 0L
        return sendCommand(viewer, direction, buildJsonObject { put("screenRevision", screenRevision) }, null, null)
    }

    /** Cancels a waiting request on the phone side so it cannot open video later. */
    suspend fun cancelPending(viewer: ConnectViewerContext? = pendingViewer ?: activeViewer) {
        val pendingId = _state.value.pendingId
        val target = pendingReceiverId ?: _state.value.selectedReceiverId
        val context = viewer
        if (pendingId != null && pendingKind == "item" && context != null && target != null && context.valid) {
            val token = tokenFor(context)
            val activeLease = lease
            if (!token.isNullOrBlank() && activeLease != null) {
                runCatching {
                    api.cancelSession(
                        token = token,
                        receiverId = target,
                        generation = pendingGeneration ?: leaseGeneration ?: requireGeneration(),
                        controllerId = controllerId,
                        leaseId = activeLease.leaseId,
                        pendingId = pendingId,
                    )
                }
            }
        }
        pendingKind = null
        pendingPlayerSetup()
        prepareRequestId = null
        _state.value = _state.value.copy(
            pendingId = null,
            pendingPurpose = null,
            phase = ConnectPhase.Idle,
            remote = _state.value.remote.copy(pendingApprovals = emptyList()),
        )
    }

    /** Account owner ends any current guest authority on a selected TV. */
    suspend fun endGuestSession(receiverId: String? = _state.value.selectedReceiverId): Boolean {
        val target = receiverId ?: return false
        val token = tokenProvider()
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return false
        }
        return try {
            api.revokeAccess(
                token = token,
                receiverId = target,
                controllerId = controllerId,
                scope = "guest",
            )
            refreshSnapshot(activeViewer, target)
            true
        } catch (error: Throwable) {
            failFrom(error)
            false
        }
    }

    /** Account owner removes the TV from the directory and revokes its tokens. */
    suspend fun removeReceiver(receiverId: String? = _state.value.selectedReceiverId): Boolean {
        val target = receiverId ?: return false
        val token = tokenProvider()
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return false
        }
        return try {
            api.revokeAccess(
                token = token,
                receiverId = target,
                controllerId = controllerId,
                scope = "receiver",
            )
            if (_state.value.selectedReceiverId == target) {
                _state.value = _state.value.copy(selectedReceiverId = null)
            }
            loadDevices()
            true
        } catch (error: Throwable) {
            failFrom(error)
            false
        }
    }

    /** Account owner blocks one controller from this TV. */
    suspend fun blockController(targetControllerId: String, receiverId: String? = _state.value.selectedReceiverId): Boolean {
        val target = receiverId ?: return false
        val token = tokenProvider()
        if (token.isNullOrBlank()) {
            fail("AUTH_REQUIRED", CONNECT_AUTH_REQUIRED_MESSAGE)
            return false
        }
        return try {
            api.revokeAccess(
                token = token,
                receiverId = target,
                controllerId = controllerId,
                scope = "controller",
                targetControllerId = targetControllerId,
            )
            refreshSnapshot(activeViewer, target)
            true
        } catch (error: Throwable) {
            failFrom(error)
            false
        }
    }

    /** Releases the controller lease. Independent TV playback continues. */
    suspend fun disconnectPhone(viewer: ConnectViewerContext? = activeViewer) {
        val activeLease = lease ?: return
        val context = viewer ?: activeViewer ?: return
        val token = tokenFor(context)
        try {
            if (!token.isNullOrBlank()) {
                api.releaseControl(
                    token = token,
                    receiverId = leaseReceiverId ?: _state.value.selectedReceiverId ?: return,
                    generation = leaseGeneration ?: return,
                    controllerId = leaseControllerId ?: controllerId,
                    leaseId = activeLease.leaseId,
                )
            }
        } catch (error: Throwable) {
            failFrom(error)
        } finally {
            restoreLocalCutover()
            clearLease()
            activeViewer = null
            pendingKind = null
            pendingPlayerSetup()
            prepareRequestId = null
            _state.value = _state.value.copy(
                phase = ConnectPhase.Idle,
                remote = ConnectRemoteState(),
                pendingId = null,
                pendingPurpose = null,
                localCutoverActive = false,
            )
        }
    }

    /** Drops all temporary guest authority and private state from the phone. */
    fun clearGuest() {
        restoreLocalCutover()
        confirmingSessionId = null
        clearLease()
        activeViewer = null
        pendingKind = null
        pendingPlayerSetup()
        stagedViewer = null
        stagedItem = null
        prepareRequestId = null
        generation = null
        _state.value = ConnectUiState()
    }

    /** Sign-out or account change: revoke local references immediately. The installation ID remains. */
    fun onAccountChanged() {
        clearGuest()
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null, errorCode = null)
    }

    /** Current verified viewer for remote commands, if a transfer owns the lease. */
    fun activeViewerOrNull(): ConnectViewerContext? = activeViewer

    private suspend fun tokenFor(viewer: ConnectViewerContext): String? {
        val guest = viewer.guest ?: _state.value.guest
        return if (viewer.isGuest && guest != null) guest.grantToken else tokenProvider()
    }

    private fun rememberLease(value: ConnectLease, receiverId: String, generationValue: String, token: String) {
        lease = value
        leaseReceiverId = receiverId
        leaseGeneration = generationValue
        leaseToken = token
        leaseControllerId = controllerId
        _state.value = _state.value.copy(
            remote = _state.value.remote.copy(leaseId = value.leaseId, leaseExpiresAtMs = value.expiresAtMs),
        )
    }

    private fun clearLease() {
        lease = null
        leaseReceiverId = null
        leaseGeneration = null
        leaseToken = null
        leaseControllerId = null
    }

    private fun requireLease(): ConnectLease {
        val current = lease ?: throw ConnectException("STALE_STATE", "The remote connection is no longer active.", 409)
        if (current.expiresAtMs <= clock()) {
            clearLease()
            throw ConnectException("EXPIRED", "The remote connection expired. Reconnect.", 410)
        }
        return current
    }

    private fun requireGeneration(): String =
        generation ?: throw ConnectException("STALE_STATE", "The TV state changed. Refresh and try again.", 409)

    private fun fail(code: String, message: String) {
        val phase = if (code == "AUTH_REQUIRED") ConnectPhase.Idle else ConnectPhase.Failed(message, code)
        _state.value = _state.value.copy(phase = phase, busy = false, error = message, errorCode = code)
    }

    private companion object {
        val connectLeaseLossCodes = setOf("STALE_STATE", "EXPIRED", "OCCUPIED", "AUTH_REQUIRED")
        val stopRetryStopCodes = setOf("STALE_STATE", "EXPIRED", "NOT_ALLOWED", "AUTH_REQUIRED")
    }

    private fun failFrom(error: Throwable) {
        val (code, message) = connectRedactedError(error)
        _state.value = _state.value.copy(
            busy = false,
            phase = ConnectPhase.Failed(message, code),
            error = message,
            errorCode = code,
        )
    }
}

private const val TRANSFER_ATTEMPTS = 3
private const val STOP_RETRY_WINDOW_MS = 30_000L
private const val STOP_RETRY_DELAY_MS = 2_000L
private const val STOP_RETRY_WAIT_MS = 1_500L
private const val OBSERVE_INTERVAL_MS = 2_000L
private const val CONFIRM_SNAPSHOT_ATTEMPTS = 3
private const val CONFIRM_SNAPSHOT_RETRY_MS = 750L
