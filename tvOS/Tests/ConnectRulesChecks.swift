import Foundation

@main struct ConnectRulesChecks {
    static func expect(_ condition: Bool, _ message: String) {
        if !condition { fatalError(message) }
    }

    static func main() {
        let installation = ConnectRules.makeInstallation()
        expect(installation.installationId.hasPrefix("install-") && installation.installationId.count >= 16, "installation id format")
        expect(installation.installationSecret.count >= 32 && installation.installationSecret.count <= 128, "installation secret format")
        let requestId = ConnectRules.requestId("open")
        expect(requestId.hasPrefix("open-") && requestId.count <= 96, "request id format")

        let open = ConnectRules.command(from: [
            "seq": 1, "commandId": "cmd-open", "action": "openItem",
            "args": ["sessionId": "s1"], "expectedSessionId": "s1", "expectedItemId": "i1", "expiresAtMs": 2000
        ])
        expect(open?.action == "openItem", "system openItem command parses")
        let seek = ConnectRules.command(from: [
            "seq": 2, "commandId": "cmd-seek", "action": "seekTo",
            "args": ["positionMs": 1000], "expiresAtMs": 2000
        ])
        expect(seek?.action == "seekTo", "seek command parses")
        expect(ConnectRules.command(from: [
            "seq": 3, "commandId": "cmd-bad", "action": "launchUrl", "args": [:], "expiresAtMs": 2000
        ]) == nil, "unknown command rejected")
        expect(ConnectRules.command(from: [
            "seq": 4, "commandId": "cmd-no-expiry", "action": "stop", "args": [:], "expiresAtMs": 0
        ]) == nil, "expired command rejected")

        let rawPrompt: [String: Any] = [
            "promptId": "p1", "pendingId": "pnd1", "purpose": "replacePlayback",
            "promptNonce": "nonce1", "expiresAtMs": 5000, "occupancyRevision": 2,
            "requester": ["kind": "member", "label": "Alice"], "title": "Episode 4",
            "hasCurrentPlayback": true, "profileId": 2
        ]
        guard let prompt = ConnectRules.prompt(from: rawPrompt) else { fatalError("prompt parse") }
        expect(prompt.requesterLabel == "Alice" && prompt.title == "Episode 4" && prompt.profileId == 2, "prompt fields")
        expect(ConnectRules.canApprove(prompt, pendingId: "pnd1", purpose: "replacePlayback",
                                       nonce: "nonce1", localInput: true, nowMs: 4000), "valid local approval")
        expect(!ConnectRules.canApprove(prompt, pendingId: "pnd1", purpose: "replacePlayback",
                                        nonce: "nonce1", localInput: false, nowMs: 4000), "remote input cannot approve")
        expect(!ConnectRules.canApprove(prompt, pendingId: "pnd1", purpose: "replacePlayback",
                                        nonce: "other", localInput: true, nowMs: 4000), "wrong nonce rejected")
        expect(!ConnectRules.canApprove(prompt, pendingId: "pnd1", purpose: "replacePlayback",
                                        nonce: "nonce1", localInput: true, nowMs: 6000), "expired prompt rejected")
        let unlockRaw: [String: Any] = [
            "promptId": "p2", "pendingId": "pnd2", "purpose": "profileUnlock",
            "promptNonce": "nonce2", "expiresAtMs": 5000, "occupancyRevision": 2,
            "requester": ["kind": "member", "label": "Alice"], "profileId": 2
        ]
        guard let unlockPrompt = ConnectRules.prompt(from: unlockRaw) else { fatalError("unlock prompt parse") }
        expect(ConnectRules.canApproveProfileUnlock(unlockPrompt, localInput: true, pinProvided: true), "local profile PIN approval")
        expect(!ConnectRules.canApproveProfileUnlock(unlockPrompt, localInput: true, pinProvided: false), "missing PIN rejected")
        expect(!ConnectRules.canApproveProfileUnlock(unlockPrompt, localInput: false, pinProvided: true), "remote PIN approval rejected")
        var noProfile = unlockRaw
        noProfile.removeValue(forKey: "profileId")
        if let noProfilePrompt = ConnectRules.prompt(from: noProfile) {
            expect(!ConnectRules.canApproveProfileUnlock(noProfilePrompt, localInput: true, pinProvided: true), "unknown profile cannot unlock")
        } else { fatalError("prompt without profile parses") }

        expect(ConnectNextRules.shouldOfferNext(positionMs: 55000, durationMs: 60000,
                                               hasNext: true, alreadyOffered: false, dismissed: false), "Up Next near end")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 10000, durationMs: 60000,
                                                hasNext: true, alreadyOffered: false, dismissed: false), "Up Next not early")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 29000, durationMs: 60000,
                                                hasNext: true, alreadyOffered: false, dismissed: false), "short item waits until halfway")
        expect(ConnectNextRules.shouldOfferNext(positionMs: 30000, durationMs: 60000,
                                               hasNext: true, alreadyOffered: false, dismissed: false), "short item halfway boundary")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 61000, durationMs: 60000,
                                                hasNext: true, alreadyOffered: false, dismissed: false), "past end is not a countdown offer")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 55000, durationMs: 60000,
                                                hasNext: false, alreadyOffered: false, dismissed: false), "no successor no offer")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 55000, durationMs: 60000,
                                                hasNext: true, alreadyOffered: true, dismissed: false), "offer once")
        expect(!ConnectNextRules.shouldOfferNext(positionMs: 55000, durationMs: 60000,
                                                hasNext: true, alreadyOffered: false, dismissed: true), "dismissed offer stays hidden")
        expect(ConnectNextRules.requiresLocalConsent(ownerKind: "guest", sourceMode: "tv"), "guest advance needs local consent")
        expect(ConnectNextRules.requiresLocalConsent(ownerKind: "member", sourceMode: "host"), "host source advance needs local consent")
        expect(!ConnectNextRules.requiresLocalConsent(ownerKind: "guest", sourceMode: "phone"), "guest personal-source handoff uses fresh sender confirmation")
        expect(!ConnectNextRules.requiresLocalConsent(ownerKind: "member", sourceMode: "phone"), "member handoff does not require host source consent")
        expect(!ConnectNextRules.canAdvance(localInput: false, ownerKind: "guest", sourceMode: "tv"), "guest cannot auto advance remotely")
        expect(ConnectNextRules.canAdvance(localInput: true, ownerKind: "guest", sourceMode: "tv"), "guest local advance")
        expect(ConnectNextRules.canAdvance(localInput: false, ownerKind: "member", sourceMode: "phone"), "member advance allowed")

        var badPrompt = rawPrompt
        badPrompt["purpose"] = "anything"
        expect(ConnectRules.prompt(from: badPrompt) == nil, "unknown purpose rejected")

        let good = try! ConnectMediaPolicy.validate([
            "kind": "hls", "url": "https://media.example.test/master.m3u8?x=1", "expiresAtMs": 1000
        ], guest: false)
        expect(good.url.absoluteString == "https://media.example.test/master.m3u8?x=1", "safe HTTPS descriptor")
        let memberHeaders = try! ConnectMediaPolicy.validate([
            "kind": "hls", "url": "https://media.example.test/e.m3u8",
            "headers": ["Authorization": "Bearer secret", "X-Playback": "1"], "expiresAtMs": 1000
        ], guest: false)
        expect(memberHeaders.headers["Authorization"] == "Bearer secret", "member credential header kept")
        var guestHeaderFailed = false
        do {
            _ = try ConnectMediaPolicy.validate([
                "kind": "hls", "url": "https://media.example.test/e.m3u8",
                "headers": ["Authorization": "Bearer secret"], "expiresAtMs": 1000
            ], guest: true)
        } catch { guestHeaderFailed = true }
        expect(guestHeaderFailed, "guest credential header rejected")
        var insecureFailed = false
        do {
            _ = try ConnectMediaPolicy.validate(["kind": "hls", "url": "http://media.example.test/e.m3u8", "expiresAtMs": 1000], guest: false)
        } catch { insecureFailed = true }
        expect(insecureFailed, "HTTP descriptor rejected")
        var credentialsFailed = false
        do {
            _ = try ConnectMediaPolicy.validate(["kind": "hls", "url": "https://user:pass@media.example.test/e.m3u8", "expiresAtMs": 1000], guest: false)
        } catch { credentialsFailed = true }
        expect(credentialsFailed, "URL credentials rejected")
        var localFailed = false
        do {
            _ = try ConnectMediaPolicy.validate(["kind": "hls", "url": "https://127.0.0.1/e.m3u8", "expiresAtMs": 1000], guest: false)
        } catch { localFailed = true }
        expect(localFailed, "loopback descriptor rejected")
        expect(!ConnectMediaPolicy.forbiddenHost("fcbarcelona.com"), "ordinary host allowed")

        expect(ConnectRules.backoffMs(attempt: 0, jitter: 0) == 1000, "first backoff")
        expect(ConnectRules.backoffMs(attempt: 10, jitter: 0) == 30000, "capped backoff")
        expect(ConnectRules.backoffMs(attempt: 0, retryAfterMs: 70000) == 60000, "retry after cap")
        expect(ConnectRules.backoffMs(attempt: 0, jitter: 1) == 1500, "bounded positive jitter")
        expect(ConnectRules.backoffMs(attempt: 10, jitter: 1) == 30000, "jitter preserves maximum backoff")
        expect(ConnectRules.backoffMs(attempt: -1, jitter: -1) == 1000, "negative input bounded")

        expect(ConnectRules.isValidEvent(name: "firstFrame", state: "playing"), "valid event")
        expect(!ConnectRules.isValidEvent(name: "openItem", state: "playing"), "system command is not an event")
        expect(ConnectRules.firstFrameAllowed(state: "playing", event: "firstFrame", advancingMedia: true), "confirmed first frame")
        expect(!ConnectRules.firstFrameAllowed(state: "playing", event: "firstFrame", advancingMedia: false), "no first frame before media advances")
        expect(ConnectRules.routineSampleDue(lastSampleMs: 0, nowMs: 1000), "first sample due")
        expect(!ConnectRules.routineSampleDue(lastSampleMs: 1000, nowMs: 20000), "sample coalesced")
        expect(ConnectRules.routineSampleDue(lastSampleMs: 1000, nowMs: 31000), "sample due after 30s")
        expect(ConnectRules.completionReached(positionMs: 54000, durationMs: 60000), "completion at 90 percent")
        expect(!ConnectRules.completionReached(positionMs: 53000, durationMs: 60000), "below completion threshold")
        expect(ConnectRules.sanitizedDisplay("Line\u{7f}Break\n", limit: 64) == "LineBreak", "display text sanitized")

        let body = ConnectDecisionRequest(
            receiverId: "rcv1", generation: "gen1", pendingId: "pnd1", purpose: "replacePlayback",
            approve: false, occupancyRevision: 2, promptNonce: "nonce1", requestId: "req1"
        ).body()
        expect(body["decision"] as? String == "decline" && body["promptNonce"] as? String == "nonce1", "decision body")

        expect(ConnectProfileRules.eventProfileId(ownerKind: "member", mode: "local", sourceMode: "tv", tvProfileId: 3) == 3,
               "member local event reports active TV profile")
        expect(ConnectProfileRules.eventProfileId(ownerKind: "member", mode: "local", sourceMode: "local", tvProfileId: 2) == 2,
               "member local source mode reports active TV profile")
        expect(ConnectProfileRules.eventProfileId(ownerKind: "member", mode: "handoff", sourceMode: "phone", tvProfileId: 3) == nil,
               "member handoff does not report TV source profile")
        expect(ConnectProfileRules.eventProfileId(ownerKind: "member", mode: "local", sourceMode: "tv", tvProfileId: 0) == nil,
               "missing active TV profile is omitted")
        expect(ConnectProfileRules.eventProfileId(ownerKind: "guest", mode: "local", sourceMode: "tv", tvProfileId: 3) == nil,
               "guest never reports a host profile")
        expect(ConnectProfileRules.activationProfileId(ownerKind: "member", mode: "handoff", profileId: 2, confirmed: true) == 2,
               "member handoff profile commits after first frame")
        expect(ConnectProfileRules.activationProfileId(ownerKind: "member", mode: "handoff", profileId: 2, confirmed: false) == nil,
               "member handoff profile waits for confirmed playback")
        expect(ConnectProfileRules.activationProfileId(ownerKind: "member", mode: "local", profileId: 2, confirmed: true) == nil,
               "member local playback keeps the TV profile")
        expect(ConnectProfileRules.activationProfileId(ownerKind: "guest", mode: "handoff", profileId: 2, confirmed: true) == nil,
               "guest never activates a host profile")
        expect(ConnectNextRules.confirmedAutomaticIntent(
            currentItemId: "item", snapshotItemId: "item", suspended: false,
            expectedIntentId: "intent", confirmedIntentId: "intent", confirmed: true,
            expiresAtMs: 5000, nowMs: 1000), "fresh confirmed intent")
        expect(!ConnectNextRules.confirmedAutomaticIntent(
            currentItemId: "item", snapshotItemId: "item", suspended: true,
            expectedIntentId: "intent", confirmedIntentId: "intent", confirmed: true,
            expiresAtMs: 5000, nowMs: 1000), "disconnect defeats prepared intent")
        expect(!ConnectNextRules.confirmedAutomaticIntent(
            currentItemId: "item", snapshotItemId: "new", suspended: false,
            expectedIntentId: "intent", confirmedIntentId: "intent", confirmed: true,
            expiresAtMs: 5000, nowMs: 1000), "changed item defeats intent")
        expect(!ConnectNextRules.confirmedAutomaticIntent(
            currentItemId: "item", snapshotItemId: "item", suspended: false,
            expectedIntentId: "intent", confirmedIntentId: "intent", confirmed: true,
            expiresAtMs: 1000, nowMs: 1000), "expired intent")
        print("Connect rules checks passed")
    }
}
