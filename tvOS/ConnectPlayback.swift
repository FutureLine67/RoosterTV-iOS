import Foundation
import AVFoundation
import SwiftUI

struct ConnectNextItem {
    let ref: String
    let content: [String: Any]
    let preview: [String: Any]?

    init?(object: [String: Any]) {
        guard let ref = ConnectRules.string(object["ref"]), !ref.isEmpty,
              let content = object["content"] as? [String: Any] else { return nil }
        self.ref = ref
        self.content = content
        self.preview = object["preview"] as? [String: Any]
    }
}

@MainActor final class ConnectPlaybackContext {
    let sessionId: String
    let itemId: String
    let mode: String
    let sourceMode: String
    let ownerKind: String
    let viewerRef: String?
    let profileId: Int?
    let content: [String: Any]
    let preview: [String: Any]?
    var next: ConnectNextItem?
    let startPositionMs: Int
    let isGuest: Bool
    weak var receiver: ConnectReceiver?
    weak var account: Account?
    var descriptor: ConnectMediaDescriptor
    var mediaAccessId: String?
    var descriptorExpiresAtMs: Int
    var refreshAfterMs: Int
    var eventSeq = 0
    var lastObservedAtMs = 0
    var confirmed = false
    var ended = false
    var endedByServer = false
    var finishSent = false
    var nextOffered = false
    var nextDismissed = false
    var lastRoutineEventAtMs = 0
    var lastPositionMs: Int
    var lastDurationMs: Int?
    var lastState = "opening"
    var lastTrackRevision = 0
    var lastAudioTrackId: String?
    var lastSubtitleTrackId: String?
    var lastTracks: [String: Any]?
    var snapshotTracks: [String: Any]?
    let createdAtMs = Int(Date().timeIntervalSince1970 * 1000)

    init(sessionId: String, itemId: String, mode: String, sourceMode: String, ownerKind: String,
         viewerRef: String?, profileId: Int?, content: [String: Any], preview: [String: Any]?,
         next: ConnectNextItem?, startPositionMs: Int, descriptor: ConnectMediaDescriptor,
         mediaAccessId: String?, refreshAfterMs: Int, receiver: ConnectReceiver, account: Account?) {
        self.sessionId = sessionId
        self.itemId = itemId
        self.mode = mode
        self.sourceMode = sourceMode
        self.ownerKind = ownerKind
        self.viewerRef = viewerRef
        self.profileId = profileId
        self.content = content
        self.preview = preview
        self.next = next
        self.startPositionMs = startPositionMs
        self.isGuest = ownerKind == "guest"
        self.descriptor = descriptor
        self.mediaAccessId = mediaAccessId
        self.descriptorExpiresAtMs = descriptor.expiresAtMs
        self.refreshAfterMs = refreshAfterMs
        self.receiver = receiver
        self.account = account
        self.lastPositionMs = startPositionMs
    }

    var title: String? {
        ConnectRules.sanitizedDisplay(preview?["title"] as? String, limit: 256)
    }

    var isLiveLike: Bool {
        content["kind"] as? String == "live"
    }

    func makePlayerItem(buffer: Double) -> AVPlayerItem {
        let asset: AVURLAsset
        if descriptor.headers.isEmpty {
            asset = AVURLAsset(url: descriptor.url)
        } else {
            // Descriptors come from the authenticated Connect service and pass
            // ConnectMediaPolicy before use. Keep approved headers on this asset only.
            asset = AVURLAsset(url: descriptor.url, options: ["AVURLAssetHTTPHeaderFieldsKey": descriptor.headers])
        }
        let item = AVPlayerItem(asset: asset)
        item.preferredForwardBufferDuration = buffer
        return item
    }

    @discardableResult
    func report(event: String, state: String, positionMs: Int? = nil, durationMs: Int? = nil,
                seekable: Bool? = nil, trackRevision: Int? = nil, audioTrackId: String? = nil,
                subtitleTrackId: String? = nil, appliedCommandId: String? = nil,
                observedAtMs: Int? = nil) async -> Bool {
        guard let receiver else { return false }
        return await receiver.reportEvent(
            context: self, event: event, state: state,
            positionMs: positionMs ?? lastPositionMs, durationMs: durationMs ?? lastDurationMs,
            seekable: seekable, trackRevision: trackRevision, audioTrackId: audioTrackId,
            subtitleTrackId: subtitleTrackId, appliedCommandId: appliedCommandId,
            observedAtMs: observedAtMs
        )
    }
}

enum ConnectLocalResolveError: LocalizedError {
    case noExactMatch
    var errorDescription: String? {
        "This TV cannot find that item in its own sources. Send this stream from your phone instead."
    }
}

// Narrow TV-source lookup. It only uses a mapping already present in memory
// from the ordinary TV app. It never imports a playlist, reads a guide, runs a
// title search or opens the full catalog.
@MainActor final class ConnectTVSourceResolver {
    weak var account: Account?

    // Only an indexed, exact live station key is supported here. There is no
    // provider VOD index in this repo, so a movie or episode returns
    // NO_EXACT_MATCH and preserves the phone handoff offer. Never run a broad
    // title search, read a playlist or open the full catalog to resolve.
    func resolve(content: [String: Any], guest: Bool) async throws -> ConnectMediaDescriptor {
        guard let account else { throw ConnectLocalResolveError.noExactMatch }
        guard ConnectRules.string(content["kind"]) == "live",
              let stationId = ConnectRules.string(content["stationId"]), !stationId.isEmpty,
              stationId.count <= 128,
              !stationId.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }) else {
            throw ConnectLocalResolveError.noExactMatch
        }
        let match = account.channels.first { channel in
            channel.id == stationId || channel.calendarKey == stationId ||
                channel.playlist + ":" + channel.stream == stationId ||
                (!channel.stream.isEmpty && channel.playlist + "-" + channel.stream == stationId)
        }
        guard let channel = match else { throw ConnectLocalResolveError.noExactMatch }
        let owner = account.guideOwner
        let profile = account.profile
        let generation = account.generation
        let playing = try await account.channelPlayback(channel)
        guard account.guideOwner == owner, account.profile == profile, account.generation == generation else {
            throw CancellationError()
        }
        let raw: [String: Any] = [
            "kind": "hls", "url": playing.url.absoluteString,
            "expiresAtMs": Int(Date().timeIntervalSince1970 * 1000) + ConnectRules.mediaAccessTtlMs
        ]
        return try ConnectMediaPolicy.validate(raw, guest: guest)
    }
}

@MainActor final class ConnectPlayerAdapter: ObservableObject {
    let context: ConnectPlaybackContext
    weak var player: AVPlayer?
    weak var account: Account?
    @Published var showInfo = false
    @Published var upNextTitle: String?
    @Published var upNextCountdown: Int?
    @Published var notice = ""
    @Published var infoLines: [String] = []
    private var audioGroup: AVMediaSelectionGroup?
    private var subtitleGroup: AVMediaSelectionGroup?
    private var audioOptions: [AVMediaSelectionOption] = []
    private var subtitleOptions: [AVMediaSelectionOption] = []
    private var trackRevision = 0
    private var firstSeenSeconds = -1.0
    private var lastStatus = AVPlayer.TimeControlStatus.paused
    private var failureReported = false
    private var appliedDescriptorURL: URL?

    init(context: ConnectPlaybackContext) {
        self.context = context
        self.account = context.account
        self.appliedDescriptorURL = context.descriptor.url
    }

    func attach(_ player: AVPlayer) {
        self.player = player
        Task { await loadTracks() }
    }

    func detach() {
        player = nil
    }

    // Apply a renewed descriptor without losing the player position. The old
    // item is replaced only after the new URL passed ConnectMediaPolicy.
    func renew(descriptor: ConnectMediaDescriptor) {
        guard let player, let currentItem = player.currentItem else { return }
        guard appliedDescriptorURL != descriptor.url else { return }
        appliedDescriptorURL = descriptor.url
        let wasPlaying = player.timeControlStatus == .playing
        let time = player.currentTime()
        let buffer = currentItem.preferredForwardBufferDuration
        let replacement = context.makePlayerItem(buffer: buffer)
        player.replaceCurrentItem(with: replacement)
        Task { @MainActor [weak self] in
            guard let self else { return }
            if time.seconds.isFinite, time.seconds > 0 {
                _ = await player.seek(to: time)
            }
            if wasPlaying { player.play() }
            await self.loadTracks()
        }
    }

    func loadTracks() async {
        guard let item = player?.currentItem else { return }
        let asset = item.asset
        audioGroup = try? await asset.loadMediaSelectionGroup(for: .audible)
        subtitleGroup = try? await asset.loadMediaSelectionGroup(for: .legible)
        audioOptions = audioGroup?.options ?? []
        subtitleOptions = subtitleGroup?.options ?? []
        trackRevision += 1
        context.lastTrackRevision = trackRevision
        refreshTrackState()
    }

    private func optionId(_ index: Int, prefix: String) -> String { prefix + String(index + 1) }

    private func currentOptionId(group: AVMediaSelectionGroup?, options: [AVMediaSelectionOption], prefix: String) -> String? {
        guard let group, let selected = player?.currentItem?.currentMediaSelection.selectedMediaOption(in: group),
              let index = options.firstIndex(where: { $0 === selected }) else { return nil }
        return optionId(index, prefix: prefix)
    }

    private func refreshTrackState() {
        context.lastAudioTrackId = currentOptionId(group: audioGroup, options: audioOptions, prefix: "a")
        context.lastSubtitleTrackId = currentOptionId(group: subtitleGroup, options: subtitleOptions, prefix: "s")
        context.lastTracks = makeTracksPayload()
    }

    // Track IDs are TV-generated opaque handles. The phone sends these IDs back;
    // it never sends decoder indexes. Lists stay bounded and carry the current
    // selection so later remote commands can verify the active track.
    private func makeTracksPayload() -> [String: Any] {
        let audio = audioOptions.enumerated().prefix(32).map { index, option -> [String: Any] in
            let id = optionId(index, prefix: "a")
            var entry: [String: Any] = [
                "id": id,
                "label": ConnectRules.safeLabel(option.displayName, fallback: "Audio"),
                "selected": context.lastAudioTrackId == id
            ]
            if let language = ConnectRules.sanitizedDisplay(option.locale?.identifier, limit: 64) {
                entry["language"] = language
            }
            return entry
        }
        let subtitles = subtitleOptions.enumerated().prefix(32).map { index, option -> [String: Any] in
            let id = optionId(index, prefix: "s")
            var entry: [String: Any] = [
                "id": id,
                "label": ConnectRules.safeLabel(option.displayName, fallback: "Captions"),
                "selected": context.lastSubtitleTrackId == id
            ]
            if let language = ConnectRules.sanitizedDisplay(option.locale?.identifier, limit: 64) {
                entry["language"] = language
            }
            return entry
        }
        return ["audio": audio, "subtitles": subtitles]
    }

    private func positionMs() -> Int {
        guard let player else { return context.lastPositionMs }
        let seconds = player.currentTime().seconds
        guard seconds.isFinite, seconds >= 0 else { return context.lastPositionMs }
        return Int(seconds * 1000)
    }

    private func durationMs() -> Int? {
        guard let seconds = player?.currentItem?.duration.seconds, seconds.isFinite, seconds > 0 else { return nil }
        return Int(seconds * 1000)
    }

    private func seekable() -> Bool {
        !context.isLiveLike || !(player?.currentItem?.seekableTimeRanges.isEmpty ?? true)
    }

    private func trackState() -> [String: Any] {
        var out: [String: Any] = [
            "trackRevision": trackRevision,
            "tracks": context.lastTracks ?? makeTracksPayload()
        ]
        if let audio = context.lastAudioTrackId { out["audioTrackId"] = audio }
        if let subtitle = context.lastSubtitleTrackId { out["subtitleTrackId"] = subtitle } else { out["subtitleTrackId"] = NSNull() }
        return out
    }

    private func applied(_ result: [String: Any] = [:]) -> [String: Any] {
        ["status": "applied", "result": result]
    }

    private func failed(_ code: String, _ message: String, result: [String: Any]? = nil) -> [String: Any] {
        var out: [String: Any] = ["status": "failed", "error": ["code": code, "message": message]]
        if let result { out["result"] = result }
        return out
    }

    func execute(_ command: ConnectCommand, nowMs: Int) async -> [String: Any] {
        guard command.matches(sessionId: context.sessionId, itemId: context.itemId, nowMs: nowMs) else {
            return failed("STALE_STATE", "The TV is on another item. Refresh first.")
        }
        guard let player else { return failed("UNAVAILABLE", "The player is not ready yet.") }
        switch command.action {
        case "setPlaying":
            guard let playing = ConnectRules.bool(command.args["playing"]) else {
                return failed("INVALID_REQUEST", "That playback state is not valid.")
            }
            if playing { player.play() } else { player.pause() }
            lastStatus = playing ? .playing : .paused
            return applied(["playing": playing])
        case "seekTo":
            guard let target = ConnectRules.integer(command.args["positionMs"]), target >= 0 else {
                return failed("INVALID_REQUEST", "That seek position is not valid.")
            }
            guard seekable() else { return failed("INVALID_REQUEST", "Live TV cannot seek.") }
            let clamped = min(target, durationMs() ?? target)
            let landed = await player.seek(to: CMTime(seconds: Double(clamped) / 1000, preferredTimescale: 600))
            let actual = positionMs()
            if landed {
                await reportSeekSettled(appliedCommandId: command.commandId, positionMs: actual)
            }
            return applied(["positionMs": actual, "landed": landed])
        case "goLive":
            guard context.content["kind"] as? String == "live" || context.content["kind"] as? String == "catchup" else {
                return failed("INVALID_REQUEST", "This item is not live.")
            }
            guard let range = player.currentItem?.seekableTimeRanges.last?.timeRangeValue else {
                return applied(["liveEdge": true])
            }
            let edge = CMTimeAdd(range.start, range.duration)
            _ = await player.seek(to: edge)
            let actual = positionMs()
            await reportSeekSettled(appliedCommandId: command.commandId, positionMs: actual)
            return applied(["positionMs": actual])
        case "setAudioTrack":
            guard let trackId = ConnectRules.string(command.args["trackId"]) else {
                return failed("INVALID_REQUEST", "That audio track is not valid.")
            }
            guard let group = audioGroup,
                  let index = audioOptions.firstIndex(where: { currentId(for: $0, in: audioOptions, prefix: "a") == trackId }) else {
                return failed("STALE_STATE", "That audio track is not available.", result: trackState())
            }
            player.currentItem?.select(audioOptions[index], in: group)
            refreshTrackState()
            await reportTrackChanged(appliedCommandId: command.commandId)
            return applied(trackState())
        case "setSubtitleTrack":
            guard let group = subtitleGroup else {
                return failed("STALE_STATE", "Captions are not available for this item.", result: trackState())
            }
            let raw = command.args["trackId"]
            if raw == nil || raw is NSNull {
                player.currentItem?.select(nil, in: group)
            } else if let trackId = raw as? String {
                guard let index = subtitleOptions.firstIndex(where: { option in
                    let id = currentId(for: option, in: subtitleOptions, prefix: "s")
                    return id == trackId
                }) else {
                    return failed("STALE_STATE", "That caption track is not available.", result: trackState())
                }
                player.currentItem?.select(subtitleOptions[index], in: group)
            } else {
                return failed("INVALID_REQUEST", "That caption track is not valid.")
            }
            refreshTrackState()
            await reportTrackChanged(appliedCommandId: command.commandId)
            return applied(trackState())
        case "showInfo":
            showInfo = true
            return applied()
        case "dismissInfo":
            showInfo = false
            return applied()
        case "cancelNext":
            cancelNext()
            return applied()
        case "stop":
            let position = positionMs()
            let duration = durationMs()
            player.pause()
            await context.receiver?.finishPlayback(
                context: context, reason: "stopped", positionMs: position,
                durationMs: duration, state: "paused"
            )
            return applied()
        default:
            return failed("NOT_ALLOWED", "This TV does not support that action.")
        }
    }

    private func currentId(for option: AVMediaSelectionOption, in options: [AVMediaSelectionOption], prefix: String) -> String? {
        guard let index = options.firstIndex(where: { $0 === option }) else { return nil }
        return optionId(index, prefix: prefix)
    }

    private func reportSeekSettled(appliedCommandId: String, positionMs: Int) async {
        let state = player?.timeControlStatus == .playing ? "playing" : "paused"
        let duration = durationMs()
        await context.report(
            event: "seekSettled", state: state, positionMs: positionMs, durationMs: duration,
            seekable: seekable(), trackRevision: trackRevision,
            audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId,
            appliedCommandId: appliedCommandId
        )
    }

    private func reportTrackChanged(appliedCommandId: String) async {
        let state = player?.timeControlStatus == .playing ? "playing" : "paused"
        await context.report(
            event: "trackChanged", state: state, positionMs: positionMs(), durationMs: durationMs(),
            seekable: seekable(), trackRevision: trackRevision,
            audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId,
            appliedCommandId: appliedCommandId
        )
    }

    func cancelNext() {
        upNextTitle = nil
        upNextCountdown = nil
        context.nextDismissed = true
        let duration = durationMs()
        Task { @MainActor in
            await context.report(
                event: "nextDismissed", state: player?.timeControlStatus == .playing ? "playing" : "paused",
                positionMs: positionMs(), durationMs: duration, seekable: seekable(),
                trackRevision: trackRevision, audioTrackId: context.lastAudioTrackId,
                subtitleTrackId: context.lastSubtitleTrackId
            )
        }
    }

    func statusChanged(_ status: AVPlayer.TimeControlStatus) {
        let previous = lastStatus
        lastStatus = status
        guard context.confirmed, !context.ended else { return }
        if status == .paused, previous != .paused {
            let duration = durationMs()
            Task { @MainActor in
                await context.report(event: "paused", state: "paused", positionMs: positionMs(),
                                     durationMs: duration, seekable: seekable())
            }
        } else if status == .playing, previous != .playing {
            let duration = durationMs()
            Task { @MainActor in
                await context.report(event: "playing", state: "playing", positionMs: positionMs(),
                                     durationMs: duration, seekable: seekable(), trackRevision: trackRevision,
                                     audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId)
            }
        } else if status == .waitingToPlayAtSpecifiedRate, previous == .playing {
            let duration = durationMs()
            Task { @MainActor in
                await context.report(event: "buffering", state: "buffering", positionMs: positionMs(),
                                     durationMs: duration, seekable: seekable())
            }
        }
    }

    func tick(currentSeconds: Double, durationSeconds: Double) async {
        guard !context.ended, let player else { return }
        let position = currentSeconds.isFinite ? max(0, Int(currentSeconds * 1000)) : context.lastPositionMs
        let duration = durationSeconds.isFinite && durationSeconds > 0 ? Int(durationSeconds * 1000) : nil
        context.lastPositionMs = position
        context.lastDurationMs = duration
        updateInfoLines(positionMs: position, durationMs: duration)
        if !context.confirmed {
            if player.timeControlStatus == .playing {
                if firstSeenSeconds < 0 { firstSeenSeconds = currentSeconds }
                guard currentSeconds > firstSeenSeconds + 0.05 else { return }
                guard ConnectRules.firstFrameAllowed(state: "playing", event: "firstFrame", advancingMedia: true) else { return }
                let accepted = await context.report(
                    event: "firstFrame", state: "playing", positionMs: position, durationMs: duration,
                    seekable: seekable(), trackRevision: trackRevision,
                    audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId
                )
                if accepted {
                    context.confirmed = true
                    context.lastState = "playing"
                    context.lastRoutineEventAtMs = context.lastObservedAtMs
                    await context.receiver?.firstFrameConfirmed(context: context)
                }
            }
            return
        }
        guard player.timeControlStatus == .playing else { return }
        let nowMs = Int(Date().timeIntervalSince1970 * 1000)
        if ConnectRules.routineSampleDue(lastSampleMs: context.lastRoutineEventAtMs, nowMs: nowMs) {
            let accepted = await context.report(
                event: "playing", state: "playing", positionMs: position, durationMs: duration,
                seekable: seekable(), trackRevision: trackRevision,
                audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId
            )
            if accepted { context.lastRoutineEventAtMs = nowMs }
        }
        if !context.nextOffered, context.next != nil, let duration {
            upNextCountdown = max(0, (duration - position + 999) / 1000)
        }
        if let next = context.next, let duration,
           ConnectNextRules.shouldOfferNext(positionMs: position, durationMs: duration,
                                            hasNext: true, alreadyOffered: context.nextOffered,
                                            dismissed: context.nextDismissed) {
            context.nextOffered = true
            upNextTitle = ConnectRules.sanitizedDisplay(next.preview?["title"] as? String, limit: 256) ?? "Next episode"
            upNextCountdown = max(0, (duration - position + 999) / 1000)
            await context.report(
                event: "nextOffered", state: "playing", positionMs: position, durationMs: duration,
                seekable: seekable(), trackRevision: trackRevision,
                audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId
            )
        }
    }

    private func updateInfoLines(positionMs: Int, durationMs: Int?) {
        var lines: [String] = []
        if let title = context.title { lines.append(title) }
        lines.append("Position " + formatTime(positionMs) + (durationMs.map { " / " + formatTime($0) } ?? ""))
        if context.isLiveLike { lines.append("Live") }
        if let audio = audioOptions.first(where: { currentId(for: $0, in: audioOptions, prefix: "a") == context.lastAudioTrackId }) {
            lines.append("Audio: " + ConnectRules.safeLabel(audio.displayName, fallback: "Selected track"))
        }
        if let subtitle = context.lastSubtitleTrackId,
           let option = subtitleOptions.first(where: { currentId(for: $0, in: subtitleOptions, prefix: "s") == subtitle }) {
            lines.append("Captions: " + ConnectRules.safeLabel(option.displayName, fallback: "Selected track"))
        } else {
            lines.append("Captions: Off")
        }
        infoLines = lines
    }

    private func formatTime(_ ms: Int) -> String {
        let total = max(0, ms / 1000)
        let hours = total / 3600, minutes = (total % 3600) / 60, seconds = total % 60
        return hours > 0 ? String(format: "%d:%02d:%02d", hours, minutes, seconds) : String(format: "%d:%02d", minutes, seconds)
    }

    func handleNavigation(_ action: String) async -> Bool {
        guard action == "back" || action == "appHome" else { return false }
        if action == "back", showInfo {
            showInfo = false
            return true
        }
        if action == "back", upNextTitle != nil {
            cancelNext()
            return true
        }
        let position = positionMs()
        let duration = durationMs()
        player?.pause()
        await context.receiver?.finishPlayback(
            context: context, reason: "closed", positionMs: position,
            durationMs: duration, state: "paused"
        )
        if action == "appHome" { context.receiver?.requestAppHome() }
        return true
    }

    func handlePlaybackEnded() async {
        guard !context.ended, !context.endedByServer else { return }
        let position = positionMs()
        let duration = durationMs()
        let accepted = await context.report(
            event: "ended", state: "ended", positionMs: position, durationMs: duration,
            seekable: seekable(), trackRevision: trackRevision,
            audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId
        )
        if accepted {
            context.ended = true
            if await context.receiver?.advanceAfterNaturalEnd(context: context) == true { return }
        }
        await context.receiver?.finishPlayback(
            context: context, reason: "ended", positionMs: position,
            durationMs: duration, state: "ended"
        )
    }

    func handleFailure(_ message: String) async {
        guard !failureReported, !context.ended, !context.endedByServer else { return }
        failureReported = true
        notice = ConnectRules.sanitizedDisplay(message, limit: 200) ?? "This stream stopped playing."
        player?.pause()
        let position = positionMs()
        let duration = durationMs()
        await context.report(
            event: "error", state: "ended", positionMs: position, durationMs: duration,
            seekable: seekable(), trackRevision: trackRevision,
            audioTrackId: context.lastAudioTrackId, subtitleTrackId: context.lastSubtitleTrackId
        )
        await context.receiver?.finishPlayback(
            context: context, reason: "error", positionMs: position,
            durationMs: duration, state: "ended"
        )
    }

    func requestAdvance() async {
        guard let next = context.next else { return }
        guard ConnectNextRules.canAdvance(localInput: true, ownerKind: context.ownerKind, sourceMode: context.sourceMode) else {
            notice = "Confirm Play next on the TV first."
            return
        }
        upNextTitle = nil
        await context.receiver?.advance(context: context, next: next, localConsent: true)
    }
}

extension Account {
    func connectVerifyPin(profileId: Int, pin: String) async throws -> Bool {
        let value = try await request(backend + "/rest/v1/rpc/verify_profile_pin",
                                      ["p_profile_id": profileId, "p_pin": pin])
        let result = (value as? Row) ?? (value as? [Row])?.first
        return result?["unlocked"] as? Bool == true
    }
}
