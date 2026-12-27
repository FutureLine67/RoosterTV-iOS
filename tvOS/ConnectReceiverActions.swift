import Foundation
import AVFoundation
import SwiftUI

extension ConnectReceiver {
    func receipt(_ commandId: String, _ status: String, result: [String: Any]? = nil, error: [String: Any]? = nil) -> [String: Any] {
        var out: [String: Any] = ["commandId": commandId, "status": status]
        if let result { out["result"] = result }
        if let error { out["error"] = error }
        return out
    }

    func failed(_ commandId: String, _ code: String, _ message: String, result: [String: Any]? = nil) -> [String: Any] {
        receipt(commandId, "failed", result: result, error: ["code": code, "message": ConnectRules.sanitizedDisplay(message, limit: 200) ?? "The TV could not do that."])
    }

    func executeCommand(_ command: ConnectCommand) async -> [String: Any] {
        let now = nowMs()
        if command.action == "openItem" {
            return await openItemCommand(command)
        }
        if ConnectRules.navigationActions.contains(command.action) {
            if command.action == "back" || command.action == "appHome" {
                if let adapter = activeAdapter, await adapter.handleNavigation(command.action) {
                    return receipt(command.commandId, "applied")
                }
                if let context = activeContext {
                    await finishPlayback(context: context, reason: "closed", positionMs: context.lastPositionMs,
                                         durationMs: context.lastDurationMs, state: "paused")
                }
                if command.action == "appHome" {
                    requestAppHome()
                } else {
                    backToken = UUID()
                }
                return receipt(command.commandId, "applied")
            }
            return failed(command.commandId, "NOT_ALLOWED", "This TV does not support that key.")
        }
        guard let adapter = activeAdapter else {
            return failed(command.commandId, "STALE_STATE", "The TV is not playing anything.")
        }
        var raw = await adapter.execute(command, nowMs: now)
        raw["commandId"] = command.commandId
        return raw
    }

    // ---- Opening media and event reporting --------------------------------

    func openItemCommand(_ command: ConnectCommand) async -> [String: Any] {
        let args = command.args
        guard let sessionId = args["sessionId"] as? String, !sessionId.isEmpty,
              let itemId = args["itemId"] as? String, !itemId.isEmpty else {
            return failed(command.commandId, "INVALID_REQUEST", "The item request is not valid.")
        }
        guard let mode = args["mode"] as? String, mode == "handoff" || mode == "local",
              let content = args["content"] as? [String: Any] else {
            return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                    code: "INVALID_REQUEST", message: "The item request is not valid.")
        }
        guard let credentials = currentCredentials(), phase == .ready else {
            return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                    code: "UNAVAILABLE", message: "Connect is not ready.")
        }
        let sourceMode = args["sourceMode"] as? String ?? (mode == "handoff" ? "phone" : "tv")
        let ownerKind = args["ownerKind"] as? String ?? ((args["guest"] as? Bool) == true ? "guest" : "member")
        guard ownerKind == "member" || ownerKind == "guest" else {
            return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                    code: "INVALID_REQUEST", message: "The item owner is not valid.")
        }
        let guest = ownerKind == "guest"
        if guestGate && ownerKind == "member" {
            return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                    code: "NOT_ALLOWED", message: "Choose a profile on this TV first.")
        }
        let viewerRef = args["viewerRef"] as? String
        let next = (args["next"] as? [String: Any]).flatMap { ConnectNextItem(object: $0) }
        // Only a member session may carry or activate an account profile index.
        let profileHint = ownerKind == "member" ? ConnectRules.integer(args["profileId"]) : nil

        // The server already retired any replaced session. Stop local playback
        // without sending a second end for the old session.
        if let old = activeContext, old.sessionId != sessionId || old.itemId != itemId {
            old.endedByServer = true
            old.ended = true
            activeAdapter?.player?.pause()
            activeAdapter = nil
            activeContext = nil
            refreshTaskStop()
            if let account, account.playing?.connect === old { account.playing = nil }
        }

        var descriptor: ConnectMediaDescriptor
        var mediaAccessId: String?
        var refreshAfterMs = 30_000
        if mode == "handoff" {
            guard let transferRef = args["transferRef"] as? String, !transferRef.isEmpty else {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "INVALID_REQUEST", message: "The TV did not get a media reference.")
            }
            do {
                let result = try await api.call(
                    "POST", "media/redeem", token: credentials.token,
                    body: [
                        "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("redeem"),
                        "receiverId": credentials.receiverId, "generation": credentials.generation,
                        "sessionId": sessionId, "itemId": itemId, "transferRef": transferRef
                    ],
                    timeout: 20
                )
                guard let raw = result["descriptor"] as? [String: Any] else { throw ConnectMediaFailure.unsafe }
                descriptor = try ConnectMediaPolicy.validate(raw, guest: guest)
                mediaAccessId = result["mediaAccessId"] as? String
                let expires = ConnectRules.integer(result["expiresAtMs"]) ?? descriptor.expiresAtMs
                refreshAfterMs = ConnectRules.integer(result["refreshAfterMs"])
                    ?? max(5_000, min(60_000, (expires - nowMs()) / 2))
            } catch let error as ConnectAPIError {
                if error.isRevoked { await handleRevoked(); return failed(command.commandId, error.code, error.message) }
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: error.code, message: error.message)
            } catch {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "UNSUPPORTED_MEDIA", message: ConnectMediaFailure.unsafe.localizedDescription)
            }
        } else {
            do {
                descriptor = try await resolver.resolve(content: content, guest: guest)
            } catch let error as ConnectLocalResolveError {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "NO_EXACT_MATCH", message: error.localizedDescription)
            } catch {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "UNSUPPORTED_MEDIA", message: ConnectMediaFailure.unsafe.localizedDescription)
            }
        }

        // The media descriptor and current snapshot carry the initial position
        // and verified profile binding supplied by the commit.
        var initial: [String: Any]?
        do {
            let encoded = credentials.receiverId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? credentials.receiverId
            let stateResult = try await api.call("GET", "state/" + encoded, token: credentials.token, timeout: 12)
            let snapshot = (stateResult["snapshot"] as? [String: Any]) ?? stateResult
            if let current = snapshot["current"] as? [String: Any] {
                if let currentSession = current["sessionId"] as? String, currentSession != sessionId {
                    return failed(command.commandId, "STALE_STATE", "The TV is on another item. Refresh first.")
                }
                if current["sessionId"] as? String == sessionId { initial = current }
            } else if mode == "handoff" {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "STALE_STATE", message: "That item is no longer active.")
            }
            if let gate = snapshot["guestGate"] as? Bool { guestGate = gate }
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked(); return failed(command.commandId, error.code, error.message) }
        } catch {
            // The open can continue with the command arguments and zero start position.
        }

        let profileId: Int? = {
            guard ownerKind == "member" else { return nil }
            if mode == "local" {
                // Play using TV keeps the TV's active profile. Report it with
                // events so the server writes history to that TV profile.
                let active = account?.profile ?? 0
                return active > 0 ? active : nil
            }
            return profileHint ?? ConnectRules.integer(initial?["profileId"])
        }()
        let snapshotPositionMs = ConnectRules.integer(initial?["positionMs"])
            ?? ConnectRules.integer(args["positionMs"]) ?? 0
        let startPositionMs = mode == "local" ? 0 : max(0, snapshotPositionMs)
        let snapshotPreview = (args["preview"] as? [String: Any]) ?? (initial?["preview"] as? [String: Any])

        if ownerKind == "member", mode == "handoff", let profileId, profileId > 0,
           let account, account.connectSignedIn {
            if account.profiles.isEmpty { try? await account.refreshProfiles() }
            let exists = account.profiles.contains { ConnectRules.integer($0["profileIndex"]) == profileId }
            guard exists else {
                return await rejectOpen(command.commandId, sessionId: sessionId, itemId: itemId,
                                        code: "NO_EXACT_MATCH", message: "The phone profile is no longer on this account.")
            }
        }

        let context = ConnectPlaybackContext(
            sessionId: sessionId, itemId: itemId, mode: mode, sourceMode: sourceMode,
            ownerKind: ownerKind, viewerRef: viewerRef, profileId: profileId,
            content: content, preview: snapshotPreview, next: next,
            startPositionMs: startPositionMs, descriptor: descriptor,
            mediaAccessId: mediaAccessId, refreshAfterMs: max(5_000, min(60_000, refreshAfterMs)),
            receiver: self, account: account
        )
        context.snapshotTracks = initial?["tracks"] as? [String: Any]
        activeContext = context
        activeAdapter = nil
        playbackState = "opening"
        currentTitle = context.title ?? (guest ? "Guest" : nil)
        lastError = ""
        notice = ""
        if guest {
            pairing = nil
            pairingTask?.cancel()
        }
        let item = Playing(url: descriptor.url, connect: context)
        account?.playing = item
        startMediaRefresh(context: context)
        return receipt(command.commandId, "applied", result: ["sessionId": sessionId, "itemId": itemId, "state": "opening"])
    }

    func rejectOpen(_ commandId: String, sessionId: String, itemId: String, code: String,
                    message: String, positionMs: Int = 0) async -> [String: Any] {
        let now = nowMs()
        let finalPosition = max(0, positionMs)
        // A committed session must not remain opening when exact lookup, media
        // redemption or player readiness fails on this TV.
        _ = await reportEvent(
            context: nil, event: "error", state: "ended", positionMs: finalPosition, durationMs: nil,
            seekable: nil, trackRevision: nil, audioTrackId: nil, subtitleTrackId: nil,
            appliedCommandId: nil, observedAtMs: now, forcedSessionId: sessionId, forcedItemId: itemId
        )
        await sendEnd(sessionId: sessionId, itemId: itemId, reason: "error", positionMs: finalPosition,
                      durationMs: nil, state: "ended")
        notice = ConnectRules.sanitizedDisplay(message, limit: 200) ?? "The TV could not open that item."
        return failed(commandId, code, message)
    }

    @discardableResult
    func reportEvent(context: ConnectPlaybackContext?, event: String, state: String, positionMs: Int,
                     durationMs: Int?, seekable: Bool?, trackRevision: Int?, audioTrackId: String?,
                     subtitleTrackId: String?, appliedCommandId: String?, observedAtMs: Int?,
                     forcedSessionId: String? = nil, forcedItemId: String? = nil) async -> Bool {
        guard let credentials = currentCredentials() else { return false }
        let sessionId = forcedSessionId ?? context?.sessionId
        let itemId = forcedItemId ?? context?.itemId
        guard let sessionId, let itemId else { return false }
        if let context {
            guard activeContext === context, !context.ended, !context.endedByServer, !context.finishSent else { return false }
        }
        guard ConnectRules.isValidEvent(name: event, state: state) else { return false }
        let now = nowMs()
        let seq: Int
        let observed: Int
        if let context {
            seq = context.eventSeq + 1
            observed = max(context.lastObservedAtMs, min(observedAtMs ?? now, now))
            // Reserve the sequence and observation time before awaiting the network
            // so two player callbacks cannot send the same event number.
            context.eventSeq = seq
            context.lastObservedAtMs = observed
        } else {
            seq = 1
            observed = min(observedAtMs ?? now, now)
        }
        var body: [String: Any] = [
            "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("ev"),
            "receiverId": credentials.receiverId, "generation": credentials.generation,
            "sessionId": sessionId, "itemId": itemId, "eventSeq": seq,
            "state": state, "event": event, "observedAtMs": max(1, observed),
            "positionMs": max(0, positionMs)
        ]
        if let durationMs { body["durationMs"] = max(0, durationMs) }
        if let seekable { body["seekable"] = seekable }
        if let trackRevision { body["trackRevision"] = max(0, trackRevision) }
        if let audioTrackId { body["audioTrackId"] = audioTrackId }
        if let subtitleTrackId {
            body["subtitleTrackId"] = subtitleTrackId
        } else if event == "trackChanged" {
            body["subtitleTrackId"] = NSNull()
        }
        if let tracks = context?.lastTracks {
            body["tracks"] = tracks
        } else if let tracks = context?.snapshotTracks {
            body["tracks"] = tracks
        }
        if let context,
           let profileId = ConnectProfileRules.eventProfileId(
               ownerKind: context.ownerKind, mode: context.mode,
               sourceMode: context.sourceMode, tvProfileId: context.profileId
           ) {
            body["profileId"] = profileId
        }
        if let appliedCommandId { body["appliedCommandId"] = appliedCommandId }
        do {
            let result = try await api.call("POST", "events", token: credentials.token, body: body, timeout: 12)
            if let context {
                context.lastState = state
                context.lastPositionMs = max(0, positionMs)
                if let durationMs { context.lastDurationMs = durationMs }
                if let trackRevision { context.lastTrackRevision = trackRevision }
                if let audioTrackId { context.lastAudioTrackId = audioTrackId }
                if event == "trackChanged" {
                    context.lastSubtitleTrackId = subtitleTrackId
                } else if let subtitleTrackId {
                    context.lastSubtitleTrackId = subtitleTrackId
                }
                if event == "firstFrame", (result["watchConfirmed"] as? Bool) == true {
                    context.confirmed = true
                }
            }
            return true
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() }
            return false
        } catch {
            return false
        }
    }

    func firstFrameConfirmed(context: ConnectPlaybackContext) async {
        guard activeContext === context else { return }
        playbackState = "playing"
        // Profile selection is committed only now, after confirmed playback.
        // Guests never activate a host profile; failed opens never change one.
        if let profileId = ConnectProfileRules.activationProfileId(
            ownerKind: context.ownerKind, mode: context.mode,
            profileId: context.profileId, confirmed: context.confirmed
        ), let account, account.connectSignedIn {
            if account.profiles.isEmpty { try? await account.refreshProfiles() }
            if !account.connectActivateLocalProfile(profileId) {
                notice = "That phone profile is no longer available on this TV."
                await finishPlayback(context: context, reason: "error", positionMs: context.lastPositionMs,
                                     durationMs: context.lastDurationMs, state: "ended")
            }
        }
    }

    // ---- Ending, advancing and renewing ------------------------------------

    func sendEnd(sessionId: String, itemId: String?, reason: String, positionMs: Int,
                 durationMs: Int?, state: String?) async -> [String: Any]? {
        guard let credentials = currentCredentials() else { return nil }
        let now = nowMs()
        var final: [String: Any] = ["positionMs": max(0, positionMs), "observedAtMs": now]
        if let durationMs, durationMs > 0 { final["durationMs"] = durationMs }
        if let state { final["state"] = state }
        var body: [String: Any] = [
            "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("end"),
            "receiverId": credentials.receiverId, "generation": credentials.generation,
            "sessionId": sessionId, "reason": reason, "final": final
        ]
        if let itemId { body["itemId"] = itemId }
        do {
            let result = try await api.call("POST", "sessions/end", token: credentials.token, body: body, timeout: 12)
            if let gate = result["guestGate"] as? Bool {
                guestGate = gate
                if gate { snapshotCurrent = nil }
            }
            return result
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() }
            return nil
        } catch {
            return nil
        }
    }

    func finishPlayback(context: ConnectPlaybackContext, reason: String, positionMs: Int?,
                        durationMs: Int?, state: String?) async {
        guard !context.finishSent else { return }
        context.finishSent = true
        context.ended = true
        if activeContext === context {
            activeContext = nil
            activeAdapter = nil
            refreshTaskStop()
            playbackState = "idle"
            currentTitle = nil
            if let account, account.playing?.connect === context { account.playing = nil }
        }
        _ = await sendEnd(
            sessionId: context.sessionId, itemId: context.itemId, reason: reason,
            positionMs: positionMs ?? context.lastPositionMs, durationMs: durationMs ?? context.lastDurationMs,
            state: state
        )
        if guestGate, context.isGuest {
            snapshotCurrent = nil
            currentTitle = nil
        }
    }

    // The sender approves a fresh one-use intent at the actual end. Cached next
    // metadata and the receiver heartbeat never authorize automatic playback.
    func advanceAfterNaturalEnd(context: ConnectPlaybackContext) async -> Bool {
        guard context.content["kind"] as? String == "episode", !context.nextDismissed,
              !ConnectNextRules.requiresLocalConsent(ownerKind: context.ownerKind, sourceMode: context.sourceMode),
              let credentials = currentCredentials() else { return false }
        do {
            for seconds in stride(from: 15, through: 1, by: -1) {
                guard activeContext === context, isForeground, !context.nextDismissed,
                      !context.endedByServer, !Task.isCancelled else { return false }
                let encoded = credentials.receiverId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? credentials.receiverId
                let result = try await api.call("GET", "state/" + encoded, token: credentials.token, timeout: 4)
                let snapshot = result["snapshot"] as? [String: Any] ?? result
                applySnapshot(snapshot)
                guard let current = snapshot["current"] as? [String: Any],
                      current["itemId"] as? String == context.itemId,
                      current["naturalEnded"] as? Bool == true,
                      current["autoplaySuspended"] as? Bool != true else { return false }
                activeAdapter?.upNextCountdown = seconds
                try await Task.sleep(nanoseconds: 1_000_000_000)
            }
            guard let next = context.next else {
                notice = "No next stream is ready. Reconnect your phone or choose an episode."
                return false
            }
            let body: [String: Any] = [
                "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("advance-intent"),
                "receiverId": credentials.receiverId, "generation": credentials.generation,
                "sessionId": context.sessionId, "itemId": context.itemId, "nextRef": next.ref
            ]
            let intent = try await api.call("POST", "sessions/advance-intent", token: credentials.token, body: body, timeout: 4)
            guard let intentId = intent["intentId"] as? String,
                  let expiry = ConnectRules.integer(intent["expiresAtMs"]) else { return false }
            while nowMs() < expiry {
                guard activeContext === context, isForeground, !context.nextDismissed,
                      !context.endedByServer, !Task.isCancelled else { return false }
                let encoded = credentials.receiverId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? credentials.receiverId
                let result = try await api.call("GET", "state/" + encoded, token: credentials.token, timeout: 4)
                let snapshot = result["snapshot"] as? [String: Any] ?? result
                applySnapshot(snapshot)
                guard let current = snapshot["current"] as? [String: Any],
                      current["itemId"] as? String == context.itemId,
                      current["naturalEnded"] as? Bool == true,
                      current["autoplaySuspended"] as? Bool != true else { return false }
                if let confirmed = current["advanceIntent"] as? [String: Any],
                   ConnectNextRules.confirmedAutomaticIntent(
                       currentItemId: context.itemId, snapshotItemId: current["itemId"] as? String,
                       suspended: current["autoplaySuspended"] as? Bool == true,
                       expectedIntentId: intentId, confirmedIntentId: confirmed["intentId"] as? String,
                       confirmed: confirmed["confirmed"] as? Bool == true,
                       expiresAtMs: expiry, nowMs: nowMs()) {
                    await advance(context: context, next: next, intentId: intentId)
                    return activeContext !== context
                }
                try await Task.sleep(nanoseconds: 200_000_000)
            }
        } catch {
            notice = "Autoplay paused. Reconnect your phone or choose Play next."
        }
        activeAdapter?.upNextCountdown = nil
        return false
    }

    func advance(context: ConnectPlaybackContext, next: ConnectNextItem, localConsent: Bool = false, intentId: String? = nil) async {
        guard activeContext === context, !context.finishSent, let credentials = currentCredentials() else { return }
        guard ConnectNextRules.canAdvance(localInput: localConsent, ownerKind: context.ownerKind, sourceMode: context.sourceMode) else {
            notice = "Confirm Play next on the TV first."
            return
        }
        var successor: [String: Any] = ["content": next.content, "positionMs": 0]
        if let preview = next.preview { successor["preview"] = preview }
        var body: [String: Any] = [
            "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("advance"),
            "receiverId": credentials.receiverId, "generation": credentials.generation,
            "sessionId": context.sessionId, "itemId": context.itemId,
            "nextRef": next.ref, "successor": successor
        ]
        if localConsent { body["localConsent"] = true }
        else {
            guard let intentId, !intentId.isEmpty else { return }
            body["intentId"] = intentId
        }
        var advanced = false
        do {
            let result = try await api.call("POST", "sessions/advance", token: credentials.token, body: body, timeout: 15)
            advanced = true
            guard activeContext === context, isForeground else { return }
            guard let newItemId = result["itemId"] as? String, !newItemId.isEmpty,
                  let transferRef = result["transferRef"] as? String, !transferRef.isEmpty else {
                throw ConnectAPIError(code: "UNAVAILABLE", message: "The next item is not ready.", status: 0,
                                      retryable: true, retryAfterMs: nil, operationId: nil)
            }
            let redeemed = try await api.call(
                "POST", "media/redeem", token: credentials.token,
                body: [
                    "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("redeem"),
                    "receiverId": credentials.receiverId, "generation": credentials.generation,
                    "sessionId": context.sessionId, "itemId": newItemId, "transferRef": transferRef
                ],
                timeout: 20
            )
            guard let raw = redeemed["descriptor"] as? [String: Any] else { throw ConnectMediaFailure.unsafe }
            let descriptor = try ConnectMediaPolicy.validate(raw, guest: context.isGuest)
            activeAdapter?.player?.pause()
            activeAdapter = nil
            if let account, account.playing?.connect === context { account.playing = nil }
            context.endedByServer = true
            context.ended = true
            context.finishSent = true
            refreshTaskStop()
            let refreshMs = max(5_000, min(60_000, ConnectRules.integer(redeemed["refreshAfterMs"]) ?? 30_000))
            let nextContext = ConnectPlaybackContext(
                sessionId: context.sessionId, itemId: newItemId, mode: context.mode,
                sourceMode: context.sourceMode, ownerKind: context.ownerKind, viewerRef: context.viewerRef,
                profileId: context.profileId, content: next.content, preview: next.preview, next: nil,
                startPositionMs: 0, descriptor: descriptor,
                mediaAccessId: redeemed["mediaAccessId"] as? String, refreshAfterMs: refreshMs,
                receiver: self, account: account
            )
            activeContext = nextContext
            activeAdapter = nil
            playbackState = "opening"
            currentTitle = nextContext.title
            notice = ""
            account?.playing = Playing(url: descriptor.url, connect: nextContext)
            startMediaRefresh(context: nextContext)
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked(); return }
            notice = "Waiting for the next episode. Send it again from your phone or choose an item on the TV."
            if advanced {
                context.endedByServer = true
                context.ended = true
                context.finishSent = true
                if activeContext === context {
                    activeAdapter?.player?.pause()
                    activeAdapter = nil
                    activeContext = nil
                    refreshTaskStop()
                    playbackState = "idle"
                    currentTitle = nil
                    if let account, account.playing?.connect === context { account.playing = nil }
                }
                _ = await sendEnd(sessionId: context.sessionId, itemId: nil, reason: "error",
                                  positionMs: context.lastPositionMs, durationMs: context.lastDurationMs, state: "ended")
            }
        } catch {
            notice = "Waiting for the next episode. Send it again from your phone or choose an item on the TV."
            if advanced {
                context.endedByServer = true
                context.ended = true
                context.finishSent = true
                if activeContext === context {
                    activeAdapter?.player?.pause()
                    activeAdapter = nil
                    activeContext = nil
                    refreshTaskStop()
                    playbackState = "idle"
                    currentTitle = nil
                    if let account, account.playing?.connect === context { account.playing = nil }
                }
                _ = await sendEnd(sessionId: context.sessionId, itemId: nil, reason: "error",
                                  positionMs: context.lastPositionMs, durationMs: context.lastDurationMs, state: "ended")
            }
        }
    }

    func startMediaRefresh(context: ConnectPlaybackContext) {
        guard context.mediaAccessId != nil else { return }
        refreshTaskStop()
        refreshTask = Task { @MainActor [weak self, weak context] in
            while !Task.isCancelled {
                guard let self, let context else { return }
                let delayMs = max(5_000, min(60_000, context.refreshAfterMs))
                do { try await Task.sleep(nanoseconds: UInt64(delayMs) * 1_000_000) } catch { return }
                guard self.activeContext === context, !context.ended, !context.endedByServer, !context.finishSent else { return }
                guard let credentials = self.currentCredentials() else { return }
                guard let accessId = context.mediaAccessId else { continue }
                var success = false
                var revoked = false
                for attempt in 0..<2 {
                    do {
                        let result = try await self.api.call(
                            "POST", "media/refresh", token: credentials.token,
                            body: [
                                "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("refresh"),
                                "receiverId": credentials.receiverId, "generation": credentials.generation,
                                "sessionId": context.sessionId, "itemId": context.itemId, "mediaAccessId": accessId
                            ],
                            timeout: 15
                        )
                        if let raw = result["descriptor"] as? [String: Any] {
                            let descriptor = try ConnectMediaPolicy.validate(raw, guest: context.isGuest)
                            context.descriptor = descriptor
                            context.descriptorExpiresAtMs = ConnectRules.integer(result["expiresAtMs"]) ?? descriptor.expiresAtMs
                            context.refreshAfterMs = max(5_000, min(60_000, ConnectRules.integer(result["refreshAfterMs"]) ?? delayMs))
                            self.activeAdapter?.renew(descriptor: descriptor)
                            success = true
                        }
                        break
                    } catch let error as ConnectAPIError {
                        if error.isRevoked { revoked = true; break }
                        if attempt == 0 {
                            do { try await Task.sleep(nanoseconds: 2_000_000_000) } catch { return }
                        }
                    } catch {
                        if attempt == 0 {
                            do { try await Task.sleep(nanoseconds: 2_000_000_000) } catch { return }
                        }
                    }
                }
                if Task.isCancelled { return }
                if revoked { await self.handleRevoked(); return }
                if !success {
                    let message = "Stream access expired. Send the item again from your phone."
                    self.activeAdapter?.notice = message
                    self.activeAdapter?.player?.pause()
                    _ = await self.reportEvent(
                        context: context, event: "error", state: "ended", positionMs: context.lastPositionMs,
                        durationMs: context.lastDurationMs, seekable: nil, trackRevision: nil,
                        audioTrackId: nil, subtitleTrackId: nil, appliedCommandId: nil, observedAtMs: nil
                    )
                    await self.finishPlayback(context: context, reason: "error", positionMs: context.lastPositionMs,
                                              durationMs: context.lastDurationMs, state: "ended")
                    return
                }
            }
        }
    }

    // ---- Revocation, guest gate and pairing --------------------------------

    func handleRevoked() async {
        stopPolling()
        retryTask?.cancel()
        promptTask?.cancel()
        pairingTask?.cancel()
        refreshTaskStop()
        pairing = nil
        activePrompt = nil
        queuedPrompts = []
        store.clearCredentials()
        lastCredentials = nil
        presence = "offline"
        phase = .revoked
        lastError = "This TV was removed or its access ended. Tap Reconnect to turn Connect on again."
        if let context = activeContext {
            closePlaybackForServerEnd(context: context)
        } else {
            activeAdapter?.player?.pause()
            activeAdapter = nil
            if let account, account.playing != nil { account.playing = nil }
        }
        activeContext = nil
        playbackState = "idle"
        currentTitle = nil
    }

    func endGuestSession() async {
        guard let credentials = currentCredentials(), phase == .ready else {
            notice = "Turn on Connect first."
            return
        }
        do {
            let result = try await api.call(
                "POST", "access/revoke", token: credentials.token,
                body: [
                    "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("revoke"),
                    "receiverId": credentials.receiverId, "generation": credentials.generation, "scope": "guest"
                ],
                timeout: 15
            )
            guestGate = (result["guestGate"] as? Bool) ?? true
            if let context = activeContext {
                closePlaybackForServerEnd(context: context)
            } else {
                activeAdapter?.player?.pause()
                activeAdapter = nil
                if let account, account.playing != nil { account.playing = nil }
            }
            snapshotCurrent = nil
            currentTitle = nil
            pairing = nil
            pairingTask?.cancel()
            notice = "Guest session ended. Choose a profile to continue."
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() } else { notice = error.message }
        } catch {
            notice = "The guest session could not be ended. Try again."
        }
    }

    func removeThisTV() async {
        guard let credentials = currentCredentials() else {
            store.receiverEnabled = false
            receiverEnabled = false
            phase = .off
            return
        }
        do {
            _ = try await api.call(
                "POST", "access/revoke", token: credentials.token,
                body: [
                    "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("revoke"),
                    "receiverId": credentials.receiverId, "generation": credentials.generation, "scope": "receiver"
                ],
                timeout: 15
            )
            store.receiverEnabled = false
            receiverEnabled = false
            store.clearCredentials()
            lastCredentials = nil
            stopPolling()
            retryTask?.cancel()
            pairingTask?.cancel()
            refreshTaskStop()
            pairing = nil
            activePrompt = nil
            queuedPrompts = []
            if let context = activeContext {
                closePlaybackForServerEnd(context: context)
            } else {
                activeAdapter?.player?.pause()
                activeAdapter = nil
                if let account, account.playing != nil { account.playing = nil }
            }
            activeContext = nil
            receiverId = ""
            generation = ""
            presence = "offline"
            guestGate = false
            snapshotCurrent = nil
            snapshotOccupiedByGuest = false
            playbackState = "idle"
            currentTitle = nil
            phase = .off
            notice = "This TV was removed from Connect."
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() } else { notice = error.message }
        } catch {
            notice = "The TV could not be removed. Try again."
        }
    }

    func clearGuestGate() async -> Bool {
        guard let credentials = currentCredentials() else { return false }
        do {
            let result = try await api.call(
                "POST", "sessions/end", token: credentials.token,
                body: [
                    "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("gate"),
                    "receiverId": credentials.receiverId, "generation": credentials.generation,
                    "reason": "profileSelected"
                ],
                timeout: 15
            )
            let gate = (result["guestGate"] as? Bool) ?? false
            guestGate = gate
            if !gate {
                notice = ""
                snapshotOccupiedByGuest = false
                snapshotCurrent = nil
            }
            return !gate
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() } else { notice = error.message }
            return false
        } catch {
            notice = "The TV could not return to a profile. Try again."
            return false
        }
    }

    func issuePairingCode() async {
        guard let credentials = currentCredentials(), phase == .ready else {
            notice = "Turn on Connect first."
            return
        }
        do {
            let result = try await api.call(
                "POST", "challenges", token: credentials.token,
                body: [
                    "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("pair"),
                    "receiverId": credentials.receiverId, "generation": credentials.generation
                ],
                timeout: 15
            )
            guard let code = result["code"] as? String, code.count == 8,
                  let challengeId = result["challengeId"] as? String,
                  let expiresAtMs = ConnectRules.integer(result["expiresAtMs"]) else {
                notice = "A guest code could not be made. Try again."
                return
            }
            let groups = (result["codeGroups"] as? [String])
                ?? [String(code.prefix(4)), String(code.dropFirst(4))]
            let qrHandle = result["qrHandle"] as? String ?? ""
            let next = ConnectPairing(id: challengeId, code: code, groups: groups,
                                      qrHandle: qrHandle, expiresAtMs: expiresAtMs)
            pairing = next
            schedulePairingExpiry(next)
        } catch let error as ConnectAPIError {
            if error.isRevoked { await handleRevoked() } else { notice = error.message }
        } catch {
            notice = "A guest code could not be made. Try again."
        }
    }

    func cancelPairingCode() async {
        guard let current = pairing else { return }
        pairing = nil
        pairingTask?.cancel()
        guard let credentials = currentCredentials(), phase == .ready else { return }
        _ = try? await api.call(
            "POST", "challenges/cancel", token: credentials.token,
            body: [
                "v": ConnectRules.protocolVersion, "requestId": ConnectRules.requestId("paircancel"),
                "receiverId": credentials.receiverId, "generation": credentials.generation,
                "challengeId": current.id
            ],
            timeout: 10
        )
    }

    private func schedulePairingExpiry(_ current: ConnectPairing) {
        pairingTask?.cancel()
        let remaining = max(0, current.expiresAtMs - nowMs())
        pairingTask = Task { @MainActor [weak self] in
            do { try await Task.sleep(nanoseconds: UInt64(remaining) * 1_000_000) } catch { return }
            guard let self, self.pairing?.id == current.id else { return }
            self.pairing = nil
        }
    }
}
