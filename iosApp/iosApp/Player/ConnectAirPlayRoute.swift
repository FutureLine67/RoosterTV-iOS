import Foundation
import AVFoundation
import AVKit
import SwiftUI

/// Real system AirPlay route picker for video-capable destinations. Google Cast must not use this view.
struct ConnectAirPlayRoutePicker: UIViewRepresentable {
    var prioritizesVideoDevices: Bool = true

    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.prioritizesVideoDevices = prioritizesVideoDevices
        picker.tintColor = .label
        picker.activeTintColor = .systemBlue
        picker.backgroundColor = .clear
        return picker
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {
        uiView.prioritizesVideoDevices = prioritizesVideoDevices
    }
}

/// Independent AVFoundation route for permitted media on AirPlay. It never uses MPV.
/// Watch tracking stays on the phone; the TV app's Connect overlay and remote do not apply.
@MainActor
final class AirPlayVideoRouteController: NSObject {
    enum RouteState: String {
        case idle, preparing, local, routed, playing, paused, ended, failed
    }

    let player = AVPlayer()
    private var item: AVPlayerItem?
    private var statusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var externalPlaybackObservation: NSKeyValueObservation?
    private var didStartObserving = false
    private var endObserver: NSObjectProtocol?
    private var pendingStartMs: Int64 = 0
    private var pendingAutoplay = true
    private var isSeekingStart = false
    private(set) var state: RouteState = .idle

    var onStateChange: ((RouteState, Bool) -> Void)?

    /// Prepares one independently playable item. Headers are passed only to AVURLAsset for this item.
    /// Returns false for unsupported schemes or local paths so the phone can offer another stream.
    @discardableResult
    func load(url: URL, headers: [String: String] = [:], startPositionMs: Int64 = 0, autoplay: Bool = true) -> Bool {
        guard url.scheme?.lowercased() == "https", url.host != nil, url.user == nil, url.password == nil else {
            update(.failed)
            return false
        }
        teardown()
        pendingStartMs = max(0, startPositionMs)
        pendingAutoplay = autoplay
        player.allowsExternalPlayback = true
        player.automaticallyWaitsToMinimizeStalling = true
        state = .preparing
        let asset = AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": headers])
        let newItem = AVPlayerItem(asset: asset)
        item = newItem
        observe(newItem)
        player.replaceCurrentItem(with: newItem)
        return true
    }

    func play() {
        guard let item, item.status == .readyToPlay else { return }
        player.play()
        update(player.isExternalPlaybackActive ? .routed : .playing)
    }

    func pause() {
        player.pause()
        update(player.isExternalPlaybackActive ? .paused : .paused)
    }

    var isExternalVideoActive: Bool {
        player.isExternalPlaybackActive && player.timeControlStatus != .paused
    }

    /// Releases the item, observations and local audio session. A route drop pauses before local audio can play.
    func teardown() {
        statusObservation?.invalidate(); statusObservation = nil
        timeControlObservation?.invalidate(); timeControlObservation = nil
        externalPlaybackObservation?.invalidate(); externalPlaybackObservation = nil
        if let observer = endObserver { NotificationCenter.default.removeObserver(observer) }
        endObserver = nil
        didStartObserving = false
        isSeekingStart = false
        player.pause()
        player.replaceCurrentItem(with: nil)
        item = nil
        state = .idle
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
    }

    private func observe(_ item: AVPlayerItem) {
        guard !didStartObserving else { return }
        didStartObserving = true
        statusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            Task { @MainActor [weak self] in
                guard let self, self.item === item else { return }
                switch item.status {
                case .readyToPlay:
                    self.applyPendingStartIfNeeded(item)
                case .failed:
                    self.update(.failed)
                default:
                    break
                }
            }
        }
        timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch player.timeControlStatus {
                case .playing:
                    self.update(player.isExternalPlaybackActive ? .routed : .playing)
                case .paused:
                    if self.state != .idle && self.state != .ended && self.state != .failed { self.update(.paused) }
                default:
                    break
                }
            }
        }
        externalPlaybackObservation = player.observe(\.isExternalPlaybackActive, options: [.new]) { [weak self] player, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if !player.isExternalPlaybackActive {
                    // Route dropped: pause before unexpectedly playing aloud on the phone.
                    player.pause()
                    if self.state == .routed || self.state == .playing { self.update(.local) }
                } else if player.timeControlStatus == .playing {
                    self.update(.routed)
                }
            }
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in self?.update(.ended) }
        }
    }

    private func applyPendingStartIfNeeded(_ item: AVPlayerItem) {
        guard !isSeekingStart else { return }
        isSeekingStart = true
        let target = CMTime(value: CMTimeValue(pendingStartMs), timescale: 1000)
        let seekRange = item.seekableTimeRanges.last?.timeRangeValue
        let clamped: CMTime
        if let seekRange, CMTIME_IS_NUMERIC(seekRange.duration), seekRange.duration.seconds > 0 {
            let maxSeconds = seekRange.start.seconds + seekRange.duration.seconds
            let wantedSeconds = min(max(0, Double(pendingStartMs) / 1000.0), maxSeconds)
            clamped = CMTime(seconds: wantedSeconds, preferredTimescale: 1000)
        } else {
            clamped = target
        }
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        item.seek(to: clamped, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.item === item else { return }
                self.isSeekingStart = false
                if self.pendingAutoplay { self.player.play() }
            }
        }
    }

    private func update(_ next: RouteState) {
        state = next
        onStateChange?(next, player.isExternalPlaybackActive)
    }
}
