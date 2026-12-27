import Foundation

// Pure Connect v1 rules shared by the Apple TV receiver and its tests.
// Keep this file free of SwiftUI, AVKit and app state so it can be compiled
// with swiftc on its own.

enum ConnectRules {
    static let protocolVersion = 1
    static let maxBodyBytes = 32 * 1024
    static let longPollMs = 20_000
    static let maxQueuedCommands = 32
    static let routineSampleMs = 30_000
    static let checkpointMs = 15_000
    static let leaseMs = 45_000
    static let leaseRenewMs = 15_000
    static let guestIdleMs = 15 * 60_000
    static let guestTotalMs = 8 * 60 * 60_000
    static let mediaAccessTtlMs = 600_000

    static let navigationActions: Set<String> = ["up", "down", "left", "right", "select", "back", "appHome"]
    static let playbackActions: Set<String> = [
        "setPlaying", "seekTo", "goLive", "setAudioTrack", "setSubtitleTrack",
        "setQuality", "setRate", "showInfo", "dismissInfo", "cancelNext", "stop"
    ]
    static let allActions = navigationActions.union(playbackActions)
    static let approvalPurposes: Set<String> = ["hostSource", "replacePlayback", "profileUnlock", "transferControl"]
    static let eventNames: Set<String> = [
        "ready", "buffering", "firstFrame", "playing", "paused", "seekSettled",
        "trackChanged", "nextOffered", "nextDismissed", "advance", "ended", "stopped", "error"
    ]
    static let eventStates: Set<String> = ["opening", "buffering", "playing", "paused", "recovering", "ended"]

    static func makeInstallation() -> ConnectInstallation {
        func hex(_ count: Int) -> String {
            var text = ""
            while text.count < count { text += UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased() }
            return String(text.prefix(count))
        }
        return ConnectInstallation(installationId: "install-" + hex(32), installationSecret: "sec-" + hex(64))
    }

    static func requestId(_ prefix: String = "tv") -> String {
        "\(prefix)-\(UUID().uuidString.lowercased())"
    }

    static func backoffMs(attempt: Int, retryAfterMs: Int? = nil, jitter: Double = Double.random(in: 0...1)) -> Int {
        if let retryAfterMs, retryAfterMs > 0 { return min(retryAfterMs, 60_000) }
        let steps = [1_000, 2_000, 4_000, 8_000, 16_000, 30_000]
        let base = steps[max(0, min(attempt, steps.count - 1))]
        let cappedJitter = max(0, min(1, jitter))
        return min(30_000, base + Int(Double(base) * cappedJitter * 0.5))
    }

    static func command(from object: [String: Any]) -> ConnectCommand? {
        guard let seq = integer(object["seq"]), seq > 0,
              let commandId = string(object["commandId"]), !commandId.isEmpty,
              let action = string(object["action"]), allActions.contains(action) || action == "openItem",
              let args = object["args"] as? [String: Any],
              let expiresAtMs = integer(object["expiresAtMs"]), expiresAtMs > 0 else { return nil }
        return ConnectCommand(
            seq: seq, commandId: commandId, action: action, args: args,
            expectedSessionId: string(object["expectedSessionId"]),
            expectedItemId: string(object["expectedItemId"]),
            expiresAtMs: expiresAtMs
        )
    }

    static func prompt(from object: [String: Any]) -> ConnectPrompt? {
        guard let promptId = string(object["promptId"]),
              let pendingId = string(object["pendingId"]),
              let purpose = string(object["purpose"]), approvalPurposes.contains(purpose),
              let promptNonce = string(object["promptNonce"]), !promptNonce.isEmpty,
              let occupancyRevision = integer(object["occupancyRevision"]),
              let expiresAtMs = integer(object["expiresAtMs"]) else { return nil }
        let requester = object["requester"] as? [String: Any] ?? [:]
        return ConnectPrompt(
            id: promptId, pendingId: pendingId, purpose: purpose, promptNonce: promptNonce,
            expiresAtMs: expiresAtMs, occupancyRevision: occupancyRevision,
            requesterKind: string(requester["kind"]) ?? "member",
            requesterLabel: safeLabel(string(requester["label"]), fallback: "Phone"),
            title: sanitizedDisplay(string(object["title"]), limit: 256),
            subtitle: sanitizedDisplay(string(object["subtitle"]), limit: 256),
            scope: string(object["scope"]),
            historyDestination: string(object["historyDestination"]),
            hasCurrentPlayback: (object["hasCurrentPlayback"] as? Bool) == true,
            profileId: integer(object["profileId"])
        )
    }

    // A decision must come from a local TV prompt with the exact server nonce.
    // Remote key/command input is never an approval source.
    static func canApprove(_ prompt: ConnectPrompt, pendingId: String, purpose: String, nonce: String, localInput: Bool, nowMs: Int) -> Bool {
        guard localInput, nowMs < prompt.expiresAtMs else { return false }
        return prompt.pendingId == pendingId && prompt.purpose == purpose && prompt.promptNonce == nonce
    }

    // A profile PIN is verified only on the TV with local input. A prompt that
    // lacks a known profile index cannot be approved; the viewer can decline it.
    static func canApproveProfileUnlock(_ prompt: ConnectPrompt, localInput: Bool, pinProvided: Bool) -> Bool {
        localInput && prompt.purpose == "profileUnlock" && prompt.profileId != nil && pinProvided
    }

    static func isValidEvent(name: String, state: String) -> Bool {
        eventNames.contains(name) && eventStates.contains(state)
    }

    static func firstFrameAllowed(state: String, event: String, advancingMedia: Bool) -> Bool {
        event == "firstFrame" && state == "playing" && advancingMedia
    }

    static func routineSampleDue(lastSampleMs: Int, nowMs: Int) -> Bool {
        lastSampleMs <= 0 || nowMs - lastSampleMs >= routineSampleMs
    }

    static func finalEventSeq(current: Int) -> Int { max(0, current) + 1 }

    static func nextSequence(_ current: Int) -> Int { max(0, current) + 1 }

    static func completionReached(positionMs: Int, durationMs: Int?) -> Bool {
        guard let durationMs, durationMs >= 60_000 else { return false }
        return positionMs >= Int(Double(durationMs) * 0.9)
    }

    static func sanitizedDisplay(_ value: String?, limit: Int = 64) -> String? {
        guard let value else { return nil }
        let cleaned = value.unicodeScalars.filter { scalar in
            scalar.value >= 0x20 && scalar.value != 0x7f
        }.map { String($0) }.joined().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return nil }
        return String(cleaned.prefix(limit))
    }

    static func safeLabel(_ value: String?, fallback: String) -> String {
        sanitizedDisplay(value, limit: 64) ?? fallback
    }

    static func integer(_ value: Any?) -> Int? {
        if let number = value as? Int { return number }
        if let text = value as? String { return Int(text) }
        return nil
    }

    static func string(_ value: Any?) -> String? {
        if let text = value as? String { return text }
        return nil
    }

    static func double(_ value: Any?) -> Double? {
        if let number = value as? Double { return number }
        if let number = value as? Int { return Double(number) }
        if let text = value as? String { return Double(text) }
        return nil
    }

    static func bool(_ value: Any?) -> Bool? {
        if let flag = value as? Bool { return flag }
        if let number = value as? NSNumber { return number.boolValue }
        return nil
    }
}

struct ConnectInstallation: Codable, Equatable {
    let installationId: String
    let installationSecret: String
}

struct ConnectCommand {
    let seq: Int
    let commandId: String
    let action: String
    let args: [String: Any]
    let expectedSessionId: String?
    let expectedItemId: String?
    let expiresAtMs: Int

    func matches(sessionId: String, itemId: String, nowMs: Int) -> Bool {
        guard nowMs < expiresAtMs else { return false }
        if let expectedSessionId, expectedSessionId != sessionId { return false }
        if let expectedItemId, expectedItemId != itemId { return false }
        return true
    }
}

enum ConnectNextRules {
    static let offerWindowMs = 60_000

    static func confirmedAutomaticIntent(
        currentItemId: String, snapshotItemId: String?, suspended: Bool,
        expectedIntentId: String, confirmedIntentId: String?,
        confirmed: Bool, expiresAtMs: Int, nowMs: Int
    ) -> Bool {
        !suspended && snapshotItemId == currentItemId &&
            !expectedIntentId.isEmpty && confirmedIntentId == expectedIntentId &&
            confirmed && expiresAtMs > nowMs
    }

    // Up Next is offered once near the end when a prepared successor exists.
    static func shouldOfferNext(positionMs: Int, durationMs: Int?, hasNext: Bool,
                               alreadyOffered: Bool, dismissed: Bool) -> Bool {
        guard hasNext, !alreadyOffered, !dismissed, let durationMs, durationMs > 0 else { return false }
        let remaining = durationMs - positionMs
        return positionMs >= durationMs / 2 && remaining >= 0 && remaining <= min(offerWindowMs, durationMs / 2)
    }

    // Host-source guests need local consent. A guest sending their own stream
    // may use the same fresh designated-controller confirmation as a member.
    static func requiresLocalConsent(ownerKind: String, sourceMode: String) -> Bool {
        sourceMode == "host" || (ownerKind == "guest" && sourceMode != "phone")
    }

    static func canAdvance(localInput: Bool, ownerKind: String, sourceMode: String) -> Bool {
        localInput || !requiresLocalConsent(ownerKind: ownerKind, sourceMode: sourceMode)
    }
}

enum ConnectProfileRules {
    // Only a same-account member playing from TV sources binds history to the
    // active TV profile. A handoff carries the phone profile separately, and a
    // guest or anonymous session never sends a host profile index.
    static func eventProfileId(ownerKind: String, mode: String, sourceMode: String,
                               tvProfileId: Int?) -> Int? {
        guard ownerKind == "member", (mode == "local" || sourceMode == "tv" || sourceMode == "local"),
              let tvProfileId, tvProfileId > 0 else { return nil }
        return tvProfileId
    }

    // A same-account handoff activates the phone profile only after confirmed
    // first-frame playback. Failed redeem/open/media checks leave the prior TV
    // profile untouched, and guest sessions never activate a host profile.
    static func activationProfileId(ownerKind: String, mode: String, profileId: Int?,
                                   confirmed: Bool) -> Int? {
        guard confirmed, ownerKind == "member", mode == "handoff",
              let profileId, profileId > 0 else { return nil }
        return profileId
    }
}

struct ConnectPrompt: Identifiable, Equatable {
    let id: String
    let pendingId: String
    let purpose: String
    let promptNonce: String
    let expiresAtMs: Int
    let occupancyRevision: Int
    let requesterKind: String
    let requesterLabel: String
    let title: String?
    let subtitle: String?
    let scope: String?
    let historyDestination: String?
    let hasCurrentPlayback: Bool
    let profileId: Int?
}

struct ConnectMediaDescriptor: Equatable {
    let kind: String
    let url: URL
    let headers: [String: String]
    let expiresAtMs: Int
}

enum ConnectMediaFailure: LocalizedError {
    case unsafe

    var errorDescription: String? {
        "This stream cannot play safely on this Apple TV. Choose another stream or play on the phone."
    }
}

enum ConnectMediaPolicy {
    static let allowedKinds: Set<String> = ["hls", "file"]
    static let credentialHeaders: Set<String> = ["Authorization", "Referer"]

    static func validate(_ object: [String: Any], guest: Bool) throws -> ConnectMediaDescriptor {
        guard let kind = ConnectRules.string(object["kind"]), allowedKinds.contains(kind),
              let rawURL = ConnectRules.string(object["url"]), rawURL.count <= 2048,
              !rawURL.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }),
              let expiresAtMs = ConnectRules.integer(object["expiresAtMs"]), expiresAtMs > 0,
              let url = URL(string: rawURL), var components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.scheme?.lowercased() == "https", components.user == nil, components.password == nil,
              let host = components.host, !host.isEmpty, !forbiddenHost(host) else {
            throw ConnectMediaFailure.unsafe
        }
        components.fragment = nil
        guard let clean = components.url else { throw ConnectMediaFailure.unsafe }
        var headers: [String: String] = [:]
        if let rawHeaders = object["headers"] {
            guard let entries = rawHeaders as? [String: String], entries.count <= 8 else { throw ConnectMediaFailure.unsafe }
            for (name, value) in entries {
                guard allowedHeader(name) else { throw ConnectMediaFailure.unsafe }
                if guest && credentialHeaders.contains(name) { throw ConnectMediaFailure.unsafe }
                guard value.count <= 2048, !value.contains("\r"), !value.contains("\n"),
                      !value.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }) else {
                    throw ConnectMediaFailure.unsafe
                }
                headers[name] = value
            }
        }
        return ConnectMediaDescriptor(kind: kind, url: clean, headers: headers, expiresAtMs: expiresAtMs)
    }

    static func allowedHeader(_ name: String) -> Bool {
        if ["Authorization", "Referer", "User-Agent"].contains(name) { return true }
        return name.hasPrefix("X-") && name.count > 2 && name.count <= 42 && name.dropFirst(2).allSatisfy {
            $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-")
        }
    }

    static func forbiddenHost(_ host: String) -> Bool {
        let lower = host.lowercased()
        if lower == "localhost" || lower.hasSuffix(".local") || lower == "::1" || lower == "[::1]" { return true }
        let parts = lower.split(separator: ".").map(String.init)
        if parts.count == 4, let a = Int(parts[0]), let b = Int(parts[1]), parts.allSatisfy({ Int($0) != nil }) {
            if a == 127 || a == 10 || a == 0 { return true }
            if a == 192 && b == 168 { return true }
            if a == 172, let second = Int(parts[1]), (16...31).contains(second) { return true }
            if a == 169 && b == 254 { return true }
        }
        if lower.contains(":"), lower.hasPrefix("fc") || lower.hasPrefix("fd") { return true }
        return false
    }
}

struct ConnectDecisionRequest {
    let receiverId: String
    let generation: String
    let pendingId: String
    let purpose: String
    let approve: Bool
    let occupancyRevision: Int
    let promptNonce: String
    let requestId: String

    func body() -> [String: Any] {
        [
            "v": ConnectRules.protocolVersion, "requestId": requestId,
            "receiverId": receiverId, "generation": generation,
            "pendingId": pendingId, "purpose": purpose,
            "decision": approve ? "approve" : "decline",
            "occupancyRevision": occupancyRevision, "promptNonce": promptNonce
        ]
    }
}
