import Foundation
import Libmpv
import os

/// Produces AirPlay-compatible HLS with the FFmpeg encoders already linked by libmpv.
@MainActor
final class AirPlayStreamConversion {
    enum Failure: Error { case networkUnavailable, encodingFailed, timedOut }

    private let directory: URL
    private let manifest: URL
    private let server: AirPlaySegmentServer
    private let encoder = AirPlayEncoder()
    private let isLive: Bool

    init(isLive: Bool) throws {
        self.isLive = isLive
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("airplay-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
        self.directory = directory
        manifest = directory.appendingPathComponent("stream.mpd")
        do {
            server = try AirPlaySegmentServer(directory: directory)
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    func prepare(source: URL, headers: [String: String], positionMs: Int64) async throws -> URL {
        server.start()
        encoder.start(source: source, headers: headers, manifest: manifest,
                      positionMs: isLive ? 0 : positionMs, isLive: isLive)
        let deadline = ContinuousClock.now + .seconds(45)
        while ContinuousClock.now < deadline {
            try Task.checkCancellation()
            if server.failed { throw Failure.networkUnavailable }
            if encoder.failed { throw Failure.encodingFailed }

            if let url = server.playlistURL, hasPlayableSegments() { return url }
            if encoder.finished && !FileManager.default.fileExists(atPath: manifest.path) {
                throw Failure.encodingFailed
            }
            try await Task.sleep(for: .milliseconds(200))
        }
        throw Failure.timedOut
    }

    private func hasPlayableSegments() -> Bool {
        let masterURL = directory.appendingPathComponent("master.m3u8")
        guard let master = try? String(contentsOf: masterURL, encoding: .utf8) else { return false }
        let playlistNames = master.split(whereSeparator: \.isNewline).flatMap { row in
            row.matches(of: #/media_[0-9]+\.m3u8/#).map { String($0.output) }
        }
        return !playlistNames.isEmpty && playlistNames.allSatisfy { name in
            guard let playlist = try? String(contentsOf: directory.appendingPathComponent(name), encoding: .utf8) else {
                return false
            }
            let segments = playlist.components(separatedBy: "#EXTINF:").count - 1
            return segments >= 2 || (segments > 0 && playlist.contains("#EXT-X-ENDLIST"))
        }
    }

    func stop() {
        server.stop()
        encoder.stop(directory: directory)
    }

    var hasFailed: Bool { encoder.failed || server.failed }
}

private final class AirPlayEncoder: @unchecked Sendable {
    private enum Status { case running, finished, failed, cancelled }
    private let queue = DispatchQueue(label: "app.roostertv.airplay.encoder", qos: .userInitiated)
    private let log = Logger(subsystem: "com.roostertv.app", category: "AirPlayConversion")
    private let lock = NSLock()
    private var status: Status = .running

    var failed: Bool { lock.withLock { status == .failed } }
    var finished: Bool { lock.withLock { status == .finished } }

    func start(source: URL, headers: [String: String], manifest: URL, positionMs: Int64, isLive: Bool) {
        queue.async { [self] in
            encode(source: source, headers: headers, manifest: manifest, positionMs: positionMs, isLive: isLive)
        }
    }

    func stop(directory: URL) {
        lock.withLock { status = .cancelled }
        queue.async { try? FileManager.default.removeItem(at: directory) }
    }

    private func encode(source: URL, headers: [String: String], manifest: URL, positionMs: Int64, isLive: Bool) {
        guard lock.withLock({ status == .running }) else { return }
        guard let player = mpv_create() else {
            complete(.failed)
            return
        }
        defer { mpv_terminate_destroy(player) }

        // This MPVKit build includes the DASH muxer, which can also publish HLS playlists.
        let window = isLive ? 10 : 0
        let muxerOptions = "hls_playlist=1,hls_master_name=master.m3u8,seg_duration=2,dash_segment_type=mp4,window_size=\(window),extra_window_size=3"
        let options: [(String, String)] = [
            ("config", "no"), ("load-scripts", "no"), ("msg-level", "all=no"),
            ("o", manifest.path), ("of", "dash"), ("ofopts", muxerOptions), ("ocopy-metadata", "no"),
            ("ovc", "h264_videotoolbox"),
            ("ovcopts", "b=2200000,maxrate=2800000,bufsize=5600000,g=60,allow_sw=1"),
            ("oac", "aac"), ("oacopts", "b=128000"), ("audio-channels", "stereo"),
            ("vf", "lavfi=[fps=30,scale=w='min(1280,iw)':h='min(720,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,format=yuv420p]"),
            ("sid", "no"), ("network-timeout", "20"), ("demuxer-max-bytes", "32MiB"),
            ("start", String(Double(max(0, positionMs)) / 1000)),
        ]
        for (name, value) in options {
            let result = mpv_set_option_string(player, name, value)
            guard result >= 0 else {
                log.error("Encoder rejected option \(name, privacy: .public) (\(result)).")
                complete(.failed)
                return
            }
        }
        let headerFields = Self.headerFields(headers)
        if !headerFields.isEmpty && mpv_set_option_string(player, "http-header-fields", headerFields) < 0 {
            complete(.failed)
            return
        }
        let initialization = mpv_initialize(player)
        guard initialization >= 0 else {
            log.error("Encoder initialization failed (\(initialization)).")
            complete(.failed)
            return
        }

        let command = strdup("loadfile")
        let url = strdup(source.absoluteString)
        defer { free(command); free(url) }
        guard let command, let url else {
            complete(.failed)
            return
        }
        var args: [UnsafePointer<CChar>?] = [UnsafePointer(command), UnsafePointer(url), nil]
        guard mpv_command_async(player, 1, &args) >= 0 else {
            complete(.failed)
            return
        }

        var nextDiskCheck = ContinuousClock.now
        while lock.withLock({ status == .running }) {
            if let event = mpv_wait_event(player, 0.25)?.pointee {
                if event.event_id == MPV_EVENT_END_FILE,
                   let end = event.data?.assumingMemoryBound(to: mpv_event_end_file.self).pointee {
                    if end.reason != MPV_END_FILE_REASON_EOF {
                        log.error("Encoder stopped (reason \(end.reason.rawValue), error \(end.error)).")
                    }
                    complete(end.reason == MPV_END_FILE_REASON_EOF ? .finished : .failed)
                    return
                }
                if event.event_id == MPV_EVENT_SHUTDOWN || (event.event_id == MPV_EVENT_COMMAND_REPLY && event.error < 0) {
                    log.error("Encoder command failed (\(event.error)).")
                    complete(.failed)
                    return
                }
            }
            if !isLive && ContinuousClock.now >= nextDiskCheck {
                nextDiskCheck = ContinuousClock.now + .seconds(5)
                if Self.exceedsDiskBudget(manifest.deletingLastPathComponent()) {
                    complete(.failed)
                    return
                }
            }
        }
    }

    private func complete(_ result: Status) {
        lock.withLock { if status == .running { status = result } }
    }

    private static func headerFields(_ headers: [String: String]) -> String {
        headers.compactMap { name, value -> String? in
            let token = CharacterSet(charactersIn: "!#$%&'*+-.^`_|~0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")
            guard !name.isEmpty, name.unicodeScalars.allSatisfy(token.contains),
                  name.lowercased() != "range", value.rangeOfCharacter(from: .newlines) == nil,
                  !value.contains("\0"), !value.isEmpty else { return nil }
            let escaped = value.replacingOccurrences(of: "\\", with: "\\\\")
                .replacingOccurrences(of: ",", with: "\\,")
            return "\(name): \(escaped)"
        }.joined(separator: ",")
    }

    private static func exceedsDiskBudget(_ directory: URL) -> Bool {
        let files = (try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: [.fileSizeKey], options: [.skipsHiddenFiles]
        )) ?? []
        let bytes = files.reduce(Int64(0)) { size, file in
            size + Int64((try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        }
        return bytes > 1_500_000_000
    }
}
