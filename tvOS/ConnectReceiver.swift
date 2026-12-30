import Foundation
import SwiftUI

enum ConnectPhase: Equatable {
    case off, starting, ready, unavailable, revoked, unsupported
}

struct ConnectPairing: Identifiable, Equatable {
    let id: String
    let code: String
    let groups: [String]
    let qrHandle: String
    let expiresAtMs: Int

    var qrPayload: String {
        "https://roostertv.app/connect/pair?q=" + qrHandle
    }
}

@MainActor final class ConnectReceiver: ObservableObject {
    @Published var phase: ConnectPhase = .off
    @Published var receiverId = ""
    @Published var generation = ""
    @Published var presence = "offline"
    @Published var guestGate = false
    @Published var pairing: ConnectPairing?
    @Published var activePrompt: ConnectPrompt?
    @Published var queuedPrompts: [ConnectPrompt] = []
    @Published var playbackState = "idle"
    @Published var currentTitle: String?
    @Published var notice = ""
    @Published var lastError = ""
    @Published var receiverEnabled = true
    @Published var navigationHomeToken = UUID()
    @Published var backToken = UUID()

    weak var account: Account?
    let api: ConnectAPI
    let store: ConnectDeviceStore
    let resolver = ConnectTVSourceResolver()
    let lanPreview = ConnectLANPreviewReceiver()

    weak var activeContext: ConnectPlaybackContext?
    weak var activeAdapter: ConnectPlayerAdapter?

    var pollTask: Task<Void, Never>?
    var registrationTask: Task<Void, Never>?
    var pairingTask: Task<Void, Never>?
    var promptTask: Task<Void, Never>?
    var refreshTask: Task<Void, Never>?
    var retryTask: Task<Void, Never>?
    var cursor = 0
    var isForeground = true
    var bound = false
    var registering = false
    var registrationAttempts = 0
    var lastSnapshotRevision = -1
    var lastCredentials: ConnectCredentials?
    var processedReceipts: [(commandId: String, receipt: [String: Any])] = []
    var pendingAckCursor: Int?
    var pendingAckReceipts: [[String: Any]] = []
    var handledPrompts = Set<String>()
    var snapshotCurrent: [String: Any]?
    var snapshotOccupiedByGuest = false

    init(api: ConnectAPI = .shared, store: ConnectDeviceStore = .shared) {
        self.api = api
        self.store = store
        self.receiverEnabled = store.receiverEnabled
    }

    func nowMs() -> Int { Int(Date().timeIntervalSince1970 * 1000) }

    func bind(account: Account) {
        self.account = account
        account.lanConnect = lanPreview
        lanPreview.owner = self
        resolver.account = account
        guard !bound else { return }
        bound = true
        #if CONNECT_LAN_ONLY
        if isForeground { lanPreview.startIfEnabled() }
        return
        #endif
        if receiverEnabled && isForeground {
            registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
        }
    }

    func accountChanged() {
        guard bound, receiverEnabled, isForeground else { return }
        registrationTask?.cancel()
        registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
    }

    func setForeground(_ foreground: Bool) {
        #if CONNECT_LAN_ONLY
        isForeground = foreground
        if foreground { lanPreview.startIfEnabled() }
        else { lanPreview.stop(disarmAutoplay: false) }
        return
        #endif
        if !foreground { lanPreview.stop() }
        if foreground == isForeground {
            if foreground, receiverEnabled, phase == .off {
                registrationTask?.cancel()
                registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
            }
            return
        }
        isForeground = foreground
        if foreground {
            if receiverEnabled, phase != .revoked, phase != .unsupported {
                registrationTask?.cancel()
                registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
            }
        } else {
            stopPolling()
            retryTask?.cancel()
            Task { @MainActor [weak self] in
                await self?.cancelPairingCode()
                await self?.sendClose()
            }
            presence = "offline"
        }
    }

    func setReceiverEnabled(_ enabled: Bool) {
        store.receiverEnabled = enabled
        receiverEnabled = enabled
        if enabled {
            lastError = ""
            notice = ""
            if phase == .off || phase == .revoked || phase == .unsupported || phase == .unavailable {
                phase = .starting
                registrationTask?.cancel()
                registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
            }
        } else {
            stopPolling()
            retryTask?.cancel()
            promptTask?.cancel()
            phase = .off
            presence = "offline"
            pairing = nil
            activePrompt = nil
            queuedPrompts = []
            Task { @MainActor [weak self] in
                await self?.cancelPairingCode()
                await self?.sendClose()
            }
        }
    }

    func reconnect() {
        guard receiverEnabled else { return }
        lastError = ""
        notice = ""
        phase = .starting
        registrationTask?.cancel()
        registrationTask = Task { @MainActor [weak self] in await self?.startRegistration() }
    }

    private func appBuildId() -> String {
        let short = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1"
        return "tvos-" + short + "-" + build
    }

    private func capabilities() -> [String: Any] {
        [
            "actions": [
                "setPlaying", "seekTo", "goLive", "setAudioTrack", "setSubtitleTrack",
                "showInfo", "dismissInfo", "cancelNext", "stop"
            ],
            "navigation": ["back", "appHome"],
            "handoffKinds": ["handoff", "local"],
            "exactLookupKinds": ["live-channel"],
            "streamInfoFields": ["title", "position", "duration", "audio", "captions"],
            "engines": ["avplayer"]
        ]
    }

    func startRegistration() async {
        #if CONNECT_LAN_ONLY
        return
        #endif
        guard bound, receiverEnabled, isForeground, let account else { return }
        if registering { return }
        registering = true
        defer { registering = false }
        stopPolling()
        retryTask?.cancel()
        phase = .starting
        lastError = ""
        let installation = store.installation()
        let signedIn = account.connectSignedIn
        let accountToken = signedIn ? account.connectToken() : nil
        let body: [String: Any] = [
            "v": ConnectRules.protocolVersion,
            "requestId": ConnectRules.requestId("open"),
            "installationId": installation.installationId,
            "installationSecret": installation.installationSecret,
            "buildId": appBuildId(),
            "platform": "tvos",
            "product": "appletv",
            "edition": "full",
            "name": store.alias,
            "appVersion": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0",
            "capabilities": capabilities(),
            "foreground": isForeground
        ]
        do {
            let result = try await api.call("POST", "receivers/open", token: accountToken, body: body)
            guard isForeground, receiverEnabled else { return }
            guard let id = result["receiverId"] as? String, !id.isEmpty,
                  let generation = result["generation"] as? String, !generation.isEmpty,
                  let token = result["receiverToken"] as? String, !token.isEmpty else {
                throw ConnectAPIError(code: "UNAVAILABLE", message: "The Connect service returned an invalid receiver record.",
                                      status: 0, retryable: true, retryAfterMs: nil, operationId: nil)
            }
            let credentials = ConnectCredentials(receiverId: id, generation: generation, token: token)
            store.save(credentials)
            lastCredentials = credentials
            receiverId = id
            self.generation = generation
            cursor = 0
            lastSnapshotRevision = -1
            snapshotCurrent = nil
            processedReceipts = []
            pendingAckCursor = nil
            pendingAckReceipts = []
            handledPrompts = []
            activePrompt = nil
            queuedPrompts = []
            guestGate = (result["guestGate"] as? Bool) == true
            presence = "ready"
            phase = .ready
            registrationAttempts = 0
            lastError = ""
            await refreshSnapshot()
            startPolling()
        } catch let error as ConnectAPIError {
            if Task.isCancelled { return }
            if error.needsUpdate {
                phase = .unsupported
                lastError = error.message
                return
            }
            if error.isRevoked {
                phase = .revoked
                lastError = signedIn
                    ? "Sign in again on this Apple TV, then reconnect Rooster TV Connect."
                    : "This TV could not connect. Reconnect to get a new code."
                return
            }
            phase = .unavailable
            lastError = error.message
            scheduleRegistrationRetry(error.retryAfterMs)
        } catch is CancellationError {
            return
        } catch {
            phase = .unavailable
            lastError = "Rooster TV Connect could not reach the service. Check the network and retry."
            scheduleRegistrationRetry(nil)
        }
    }

    private func scheduleRegistrationRetry(_ retryAfterMs: Int?) {
        guard receiverEnabled, isForeground else { return }
        let delay = ConnectRules.backoffMs(attempt: registrationAttempts, retryAfterMs: retryAfterMs)
        registrationAttempts += 1
        retryTask?.cancel()
        retryTask = Task { @MainActor [weak self] in
            do { try await Task.sleep(nanoseconds: UInt64(delay) * 1_000_000) } catch { return }
            guard let self, self.receiverEnabled, self.isForeground, self.phase == .unavailable else { return }
            await self.startRegistration()
        }
    }

    func currentCredentials() -> ConnectCredentials? {
        if let lastCredentials { return lastCredentials }
        return store.credentials()
    }

    func stopPolling() {
        pollTask?.cancel()
        pollTask = nil
        pendingAckCursor = nil
        pendingAckReceipts = []
    }

    func refreshTaskStop() {
        refreshTask?.cancel()
        refreshTask = nil
    }

    func sendClose() async {
        guard let credentials = currentCredentials() else { return }
        let body: [String: Any] = [
            "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("close"),
            "receiverId": credentials.receiverId, "generation": credentials.generation
        ]
        _ = try? await api.call("POST", "receivers/close", token: credentials.token, body: body, timeout: 10)
    }

    func startPolling() {
        stopPolling()
        pollTask = Task { @MainActor [weak self] in
            var attempt = 0
            while !Task.isCancelled {
                guard let self, self.isForeground, self.receiverEnabled, self.phase == .ready else { break }
                guard let credentials = self.currentCredentials() else { break }
                self.presence = "ready"
                do {
                    try await self.flushPendingAck(credentials)
                    let result = try await self.api.call(
                        "POST", "inbox/wait", token: credentials.token,
                        body: [
                            "v": ConnectRules.protocolVersion, "receiverId": credentials.receiverId,
                            "generation": credentials.generation, "cursor": self.cursor,
                            "waitMs": ConnectRules.longPollMs
                        ],
                        timeout: 34
                    )
                    if Task.isCancelled { break }
                    attempt = 0
                    await self.handleInboxResult(result, credentials: credentials)
                } catch is CancellationError {
                    break
                } catch let error as ConnectAPIError {
                    if Task.isCancelled { break }
                    if error.isRevoked {
                        await self.handleRevoked()
                        break
                    }
                    if error.code == "OCCUPIED" {
                        do { try await Task.sleep(nanoseconds: 700_000_000) } catch { break }
                        continue
                    }
                    if error.code == "STALE_STATE" {
                        self.phase = .unavailable
                        self.lastError = "Another session replaced this receiver. Tap Reconnect."
                        self.presence = "stale"
                        break
                    }
                    self.presence = "stale"
                    let delay = ConnectRules.backoffMs(attempt: attempt, retryAfterMs: error.retryAfterMs)
                    attempt += 1
                    do { try await Task.sleep(nanoseconds: UInt64(delay) * 1_000_000) } catch { break }
                } catch {
                    if Task.isCancelled { break }
                    self.presence = "stale"
                    let delay = ConnectRules.backoffMs(attempt: attempt)
                    attempt += 1
                    do { try await Task.sleep(nanoseconds: UInt64(delay) * 1_000_000) } catch { break }
                }
            }
        }
    }

    private func handleInboxResult(_ result: [String: Any], credentials: ConnectCredentials) async {
        guard phase == .ready, generation == credentials.generation else { return }
        let serverCursor = ConnectRules.integer(result["cursor"]) ?? cursor
        if serverCursor > cursor { cursor = serverCursor }
        let rawCommands = result["commands"] as? [[String: Any]] ?? []
        let rawPrompts = result["prompts"] as? [[String: Any]] ?? []
        var lastSeq = cursor
        var receipts: [[String: Any]] = []
        for raw in rawCommands {
            guard let seq = ConnectRules.integer(raw["seq"]), seq > 0,
                  let commandId = raw["commandId"] as? String, !commandId.isEmpty else { continue }
            lastSeq = max(lastSeq, seq)
            if let cached = processedReceipts.first(where: { $0.commandId == commandId }) {
                receipts.append(cached.receipt)
                continue
            }
            let receipt: [String: Any]
            if let command = ConnectRules.command(from: raw) {
                receipt = await executeCommand(command)
            } else {
                receipt = [
                    "commandId": commandId, "status": "rejected",
                    "error": ["code": "INVALID_REQUEST", "message": "This TV does not support that action."]
                ]
            }
            rememberReceipt(commandId: commandId, receipt: receipt)
            receipts.append(receipt)
        }
        if !rawCommands.isEmpty, lastSeq > 0 {
            pendingAckCursor = lastSeq
            pendingAckReceipts = receipts
            try? await flushPendingAck(credentials)
        }
        for raw in rawPrompts {
            if let prompt = ConnectRules.prompt(from: raw) { enqueuePrompt(prompt) }
        }
        let stateRevision = ConnectRules.integer(result["stateRevision"])
        if let stateRevision, stateRevision != lastSnapshotRevision {
            await refreshSnapshot()
        }
    }

    private func rememberReceipt(commandId: String, receipt: [String: Any]) {
        processedReceipts.removeAll { $0.commandId == commandId }
        processedReceipts.append((commandId, receipt))
        if processedReceipts.count > 64 { processedReceipts.removeFirst(processedReceipts.count - 64) }
    }

    func flushPendingAck(_ credentials: ConnectCredentials) async throws {
        guard let seq = pendingAckCursor else { return }
        let body: [String: Any] = [
            "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("ack"),
            "receiverId": credentials.receiverId, "generation": credentials.generation,
            "cursor": seq, "results": pendingAckReceipts
        ]
        let result = try await api.call("POST", "inbox/ack", token: credentials.token, body: body, timeout: 12)
        if let confirmed = ConnectRules.integer(result["cursor"]), confirmed > cursor { cursor = confirmed }
        if let confirmed = ConnectRules.integer(result["cursor"]), confirmed >= seq {
            pendingAckCursor = nil
            pendingAckReceipts = []
        } else {
            cursor = max(cursor, seq)
            pendingAckCursor = nil
            pendingAckReceipts = []
        }
    }

    func refreshSnapshot() async {
        guard let credentials = currentCredentials(), phase == .ready || phase == .starting else { return }
        do {
            let encoded = credentials.receiverId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? credentials.receiverId
            let result = try await api.call("GET", "state/" + encoded, token: credentials.token, timeout: 12)
            let snapshot = result["snapshot"] as? [String: Any] ?? result
            applySnapshot(snapshot)
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() }
        } catch {
            // Keep the last confirmed state during a short network interruption.
        }
    }

    func applySnapshot(_ snapshot: [String: Any]) {
        let revision = ConnectRules.integer(snapshot["revision"]) ?? lastSnapshotRevision
        lastSnapshotRevision = max(lastSnapshotRevision, revision)
        if let gate = snapshot["guestGate"] as? Bool { guestGate = gate }
        snapshotOccupiedByGuest = (snapshot["occupiedBy"] as? String) == "guest"
        snapshotCurrent = snapshot["current"] as? [String: Any]
        if let current = snapshotCurrent, let context = activeContext,
           current["itemId"] as? String == context.itemId {
            if let next = current["next"] as? [String: Any] {
                context.next = ConnectNextItem(object: next)
            }
            if current["autoplaySuspended"] as? Bool == true {
                context.nextDismissed = true
                activeAdapter?.upNextCountdown = nil
            }
        }
        if let current = snapshotCurrent, let context = activeContext,
           let currentSession = current["sessionId"] as? String, currentSession == context.sessionId,
           let tracks = current["tracks"] as? [String: Any] {
            context.snapshotTracks = tracks
        }
        if guestGate, snapshotCurrent == nil, activeContext?.isGuest == true {
            closePlaybackForServerEnd(context: activeContext)
        } else if let current = snapshotCurrent, let context = activeContext, !context.endedByServer, !context.ended {
            let sessionId = current["sessionId"] as? String
            let itemId = current["itemId"] as? String
            if sessionId != context.sessionId || (itemId != nil && itemId != context.itemId) {
                closePlaybackForServerEnd(context: context)
            }
        } else if snapshotCurrent == nil, let context = activeContext, !context.endedByServer, !context.ended {
            let availability = snapshot["availability"] as? String
            if guestGate || context.isGuest || availability == "ready" || availability == "guest_gate" {
                closePlaybackForServerEnd(context: context)
            }
        }
    }

    func closePlaybackForServerEnd(context: ConnectPlaybackContext?) {
        guard let context else { return }
        context.endedByServer = true
        context.ended = true
        activeAdapter?.player?.pause()
        activeAdapter = nil
        activeContext = nil
        refreshTaskStop()
        playbackState = "idle"
        currentTitle = nil
        if let account, account.playing?.connect === context { account.playing = nil }
        if guestGate {
            // Clear private guest details immediately; the neutral Guest screen remains.
            snapshotCurrent = nil
        }
    }

    // ---- Local approval prompts -------------------------------------------

    private func promptKey(_ prompt: ConnectPrompt) -> String {
        prompt.pendingId + ":" + prompt.purpose + ":" + prompt.promptNonce
    }

    func enqueuePrompt(_ prompt: ConnectPrompt) {
        let key = promptKey(prompt)
        guard !handledPrompts.contains(key), nowMs() < prompt.expiresAtMs else { return }
        if prompt.requesterKind == "guest" || prompt.purpose == "hostSource" {
            pairing = nil
            pairingTask?.cancel()
        }
        if activePrompt?.id == prompt.id { return }
        if queuedPrompts.contains(where: { $0.id == prompt.id }) { return }
        queuedPrompts.append(prompt)
        presentNextPrompt()
    }

    func presentNextPrompt() {
        guard activePrompt == nil else { return }
        let now = nowMs()
        while !queuedPrompts.isEmpty {
            let next = queuedPrompts.removeFirst()
            if now < next.expiresAtMs, !handledPrompts.contains(promptKey(next)) {
                activePrompt = next
                schedulePromptExpiry(next)
                return
            }
            handledPrompts.insert(promptKey(next))
        }
    }

    private func schedulePromptExpiry(_ prompt: ConnectPrompt) {
        promptTask?.cancel()
        let remaining = max(0, prompt.expiresAtMs - nowMs())
        promptTask = Task { @MainActor [weak self] in
            do { try await Task.sleep(nanoseconds: UInt64(remaining) * 1_000_000) } catch { return }
            guard let self, self.activePrompt?.id == prompt.id else { return }
            self.handledPrompts.insert(self.promptKey(prompt))
            self.activePrompt = nil
            self.notice = "The request expired. The TV kept playing."
            self.presentNextPrompt()
        }
    }

    // Decisions come only from the local approval view. There is no code path
    // from a remote command, navigation key or replayed input to this method.
    func decide(_ prompt: ConnectPrompt, approve: Bool, pin: String? = nil) async -> Bool {
        let now = nowMs()
        guard ConnectRules.canApprove(prompt, pendingId: prompt.pendingId, purpose: prompt.purpose,
                                      nonce: prompt.promptNonce, localInput: true, nowMs: now),
              activePrompt?.id == prompt.id,
              let credentials = currentCredentials(), phase == .ready else {
            activePrompt = nil
            presentNextPrompt()
            return false
        }
        if prompt.purpose == "profileUnlock", approve {
            guard ConnectRules.canApproveProfileUnlock(prompt, localInput: true, pinProvided: !(pin ?? "").isEmpty),
                  let profileId = prompt.profileId, let pin, !pin.isEmpty else {
                notice = "Enter this profile's PIN on the TV. PIN digits never come from a phone."
                return false
            }
            guard let account, account.connectSignedIn else {
                notice = "Sign in on this TV to unlock this profile."
                return false
            }
            do {
                let unlocked = try await account.connectVerifyPin(profileId: profileId, pin: pin)
                guard unlocked else {
                    notice = "Incorrect profile PIN. Try again."
                    return false
                }
            } catch {
                notice = "The profile PIN could not be checked. Try again."
                return false
            }
        }
        let request = ConnectDecisionRequest(
            receiverId: credentials.receiverId, generation: credentials.generation,
            pendingId: prompt.pendingId, purpose: prompt.purpose, approve: approve,
            occupancyRevision: prompt.occupancyRevision, promptNonce: prompt.promptNonce,
            requestId: ConnectRules.requestId("decision")
        )
        do {
            _ = try await api.call("POST", "decisions", token: credentials.token, body: request.body(), timeout: 15)
            handledPrompts.insert(promptKey(prompt))
            activePrompt = nil
            promptTask?.cancel()
            presentNextPrompt()
            return true
        } catch let error as ConnectAPIError {
            if error.isRevoked {
                await handleRevoked()
                return false
            }
            notice = error.message
            if error.code == "EXPIRED" || error.code == "STALE_STATE" {
                handledPrompts.insert(promptKey(prompt))
                activePrompt = nil
                presentNextPrompt()
            }
            return false
        } catch {
            notice = "The decision could not be sent. Try again."
            return false
        }
    }

    func requestAppHome() {
        navigationHomeToken = UUID()
    }
}
