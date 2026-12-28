import Foundation
import AVFoundation
import AVKit
import SwiftUI
import UIKit
import ComposeApp

/// Real system AirPlay route picker for video-capable destinations. Google Cast must not use this view.
struct ConnectAirPlayRoutePicker: UIViewRepresentable {
    var prioritizesVideoDevices: Bool = true

    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.prioritizesVideoDevices = prioritizesVideoDevices
        picker.tintColor = .label
        picker.activeTintColor = .systemBlue
        picker.backgroundColor = .clear
        picker.accessibilityLabel = "Choose an AirPlay device"
        return picker
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {
        uiView.prioritizesVideoDevices = prioritizesVideoDevices
    }
}

/// AVFoundation owns playback and routes the original stream or an HLS conversion.
/// Watch tracking stays on the phone; the TV app's Connect overlay and remote do not apply.
@MainActor
final class AirPlayVideoRouteController: NSObject, ObservableObject {
    enum RouteState: String {
        case idle, preparing, converting, local, routed, playing, paused, ended, failed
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
    private var requiresSelectedRoute = false
    private var isSeekingStart = false
    private var ownsAudioSession = false
    private var conversion: AirPlayStreamConversion?
    private var conversionTask: Task<Void, Never>?
    private var convertedStartMs: Int64 = 0
    private var startAtFirstSegment = false
    @Published private(set) var failureMessage = "This stream couldn’t play through AirPlay."
    @Published private(set) var state: RouteState = .idle

    static func mediaURL(_ value: String) -> URL? {
        guard let url = URL(string: value),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil else { return nil }
        return url
    }

    var resumePositionMs: Int64 {
        let seconds = player.currentTime().seconds
        guard item?.status == .readyToPlay, !isSeekingStart, seconds.isFinite, seconds >= 0,
              let millis = Int64(exactly: (seconds * 1000).rounded(.down)) else { return -1 }
        let origin = startAtFirstSegment ? item?.seekableTimeRanges.first?.timeRangeValue.start.seconds ?? 0 : 0
        guard origin.isFinite else { return -1 }
        let elapsed = max(0, millis - (Int64(exactly: (origin * 1000).rounded(.down)) ?? 0))
        let (position, overflow) = convertedStartMs.addingReportingOverflow(elapsed)
        return overflow ? -1 : position
    }

    func load(
        url: URL, headers: [String: String], startPositionMs: Int64, autoplay: Bool,
        isLive: Bool, requiresSelectedRoute: Bool = false
    ) {
        teardown()
        pendingAutoplay = autoplay
        self.requiresSelectedRoute = requiresSelectedRoute
        player.allowsExternalPlayback = true
        player.automaticallyWaitsToMinimizeStalling = true
        loadItem(url: url, headers: headers, startPositionMs: startPositionMs) { [weak self] error in
            guard let self else { return }
            if Self.canConvert(after: error) {
                self.convert(url: url, headers: headers, positionMs: startPositionMs, isLive: isLive)
            } else {
                self.update(.failed)
            }
        }
    }

    private func loadItem(url: URL, headers: [String: String], startPositionMs: Int64,
                          onFailure: @escaping (Error?) -> Void) {
        clearItem()
        pendingStartMs = max(0, startPositionMs)
        state = .preparing
        let asset = AVURLAsset(url: url, options: headers.isEmpty ? nil : ["AVURLAssetHTTPHeaderFieldsKey": headers])
        let newItem = AVPlayerItem(asset: asset)
        item = newItem
        observe(newItem, onFailure: onFailure)
        player.replaceCurrentItem(with: newItem)
    }

    private static func canConvert(after error: Error?) -> Bool {
        guard let error = error as NSError?, error.domain == AVFoundationErrorDomain else { return false }
        switch AVError.Code(rawValue: error.code) {
        case .fileFormatNotRecognized, .fileFailedToParse, .decoderNotFound, .decodeFailed, .invalidSourceMedia,
             .incompatibleAsset, .undecodableMediaData:
            return true
        default:
            return false
        }
    }

    private func convert(url: URL, headers: [String: String], positionMs: Int64, isLive: Bool) {
        clearItem()
        state = .converting
        conversionTask = Task { [weak self] in
            guard let self else { return }
            do {
                let conversion = try AirPlayStreamConversion(isLive: isLive)
                self.conversion = conversion
                let playlist = try await conversion.prepare(source: url, headers: headers, positionMs: positionMs)
                try Task.checkCancellation()
                self.convertedStartMs = isLive ? 0 : max(0, positionMs)
                self.startAtFirstSegment = !isLive
                self.loadItem(url: playlist, headers: [:], startPositionMs: 0) { [weak self] _ in
                    self?.conversionFailed("AirPlay couldn’t play the converted stream.")
                }

                while !Task.isCancelled {
                    try await Task.sleep(for: .seconds(1))
                    if conversion.hasFailed {
                        self.conversionFailed("Stream conversion stopped before playback finished.")
                        return
                    }
                }
            } catch is CancellationError {
                // Closing the sheet tears down the encoder and server.
            } catch AirPlayStreamConversion.Failure.networkUnavailable {
                self.conversionFailed("Connect to Wi-Fi and allow Rooster TV to access the local network.")
            } catch {
                self.conversionFailed("Rooster TV couldn’t convert this stream for AirPlay.")
            }
        }
    }

    private func conversionFailed(_ message: String) {
        clearItem()
        conversion?.stop()
        conversion = nil
        conversionTask?.cancel()
        conversionTask = nil
        failureMessage = message
        update(.failed)
    }

    func play() {
        guard let item, item.status == .readyToPlay else { return }
        player.play()
        update(player.isExternalPlaybackActive ? .routed : .playing)
    }

    func pause() {
        player.pause()
        update(.paused)
    }

    var isExternalVideoActive: Bool {
        player.isExternalPlaybackActive && player.timeControlStatus != .paused
    }

    /// Releases the item, observations and local audio session. A route drop pauses before local audio can play.
    func teardown(keepAudioSession: Bool = false) {
        clearItem()
        conversionTask?.cancel()
        conversionTask = nil
        conversion?.stop()
        conversion = nil
        convertedStartMs = 0
        startAtFirstSegment = false
        state = .idle
        if ownsAudioSession && !keepAudioSession {
            try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
        }
        ownsAudioSession = false
    }

    private func clearItem() {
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
    }

    private func observe(_ item: AVPlayerItem, onFailure: @escaping (Error?) -> Void) {
        guard !didStartObserving else { return }
        didStartObserving = true
        statusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            Task { @MainActor [weak self] in
                guard let self, self.item === item else { return }
                switch item.status {
                case .readyToPlay:
                    self.applyPendingStartIfNeeded(item)
                case .failed:
                    onFailure(item.error)
                default:
                    break
                }
            }
        }
        timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            Task { @MainActor [weak self] in
                guard let self, self.item != nil else { return }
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
                guard let self, self.item != nil else { return }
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
        let audioSession = AVAudioSession.sharedInstance()
        do {
            try audioSession.setCategory(.playback, mode: .moviePlayback, policy: .longFormVideo)
            try audioSession.setActive(true)
            ownsAudioSession = true
        } catch {
            // AVPlayer can still make the route available under the active audio session.
        }
        guard pendingStartMs > 0 || startAtFirstSegment else {
            startPlaybackIfRequested()
            return
        }
        isSeekingStart = true
        let target = CMTime(value: CMTimeValue(pendingStartMs), timescale: 1000)
        let seekRange = item.seekableTimeRanges.last?.timeRangeValue
        let clamped: CMTime
        if startAtFirstSegment {
            clamped = item.seekableTimeRanges.first?.timeRangeValue.start ?? .zero
        } else if let seekRange, CMTIME_IS_NUMERIC(seekRange.duration), seekRange.duration.seconds > 0 {
            let maxSeconds = seekRange.start.seconds + seekRange.duration.seconds
            let wantedSeconds = min(max(0, Double(pendingStartMs) / 1000.0), maxSeconds)
            clamped = CMTime(seconds: wantedSeconds, preferredTimescale: 1000)
        } else {
            clamped = target
        }
        item.seek(to: clamped, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] _ in
            Task { @MainActor [weak self, weak item] in
                guard let self, let item, self.item === item else { return }
                self.isSeekingStart = false
                self.startPlaybackIfRequested()
            }
        }
    }

    private func startPlaybackIfRequested() {
        guard pendingAutoplay else { return }
        if requiresSelectedRoute && !player.isExternalPlaybackActive && !ConnectAirPlayPresenterImpl.shared.hasSelectedRoute() {
            failureMessage = "Choose an AirPlay device again to play this title."
            update(.failed)
            return
        }
        player.play()
    }

    private func update(_ next: RouteState) {
        state = next
    }
}

@MainActor
final class ConnectAirPlayPresenterImpl: NSObject, @preconcurrency ConnectAirPlayPresenter, UIAdaptivePresentationControllerDelegate {
    static let shared = ConnectAirPlayPresenterImpl()

    private var route: AirPlayVideoRouteController?
    private var session: ConnectAirPlaySession?
    private weak var sheet: UIViewController?
    private var isLive = false
    private var keepAudioSession = false
    private weak var chooser: UIViewController?

    func hasSelectedRoute() -> Bool {
        AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .airPlay }
    }

    func openChooser() -> Bool {
        guard route == nil, chooser == nil, let presenter = foregroundPresenter() else { return false }
        let audioSession = AVAudioSession.sharedInstance()
        do {
            try audioSession.setCategory(.playback, mode: .moviePlayback, policy: .longFormVideo)
            try audioSession.setActive(true)
        } catch {
            return false
        }
        let chooser = UIHostingController(rootView: ConnectAirPlayChooser { [weak self] in
            self?.chooser?.dismiss(animated: true) { [weak self] in self?.finishChoosing() }
        })
        chooser.modalPresentationStyle = .pageSheet
        chooser.sheetPresentationController?.detents = [.medium()]
        chooser.presentationController?.delegate = self
        self.chooser = chooser
        presenter.present(chooser, animated: true)
        return true
    }

    private func finishChoosing() {
        chooser = nil
        if !hasSelectedRoute() {
            try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
        }
    }

    private func foregroundPresenter() -> UIViewController? {
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive && $0.keyWindow != nil }),
            var presenter = scene.keyWindow?.rootViewController else { return nil }
        while let presented = presenter.presentedViewController { presenter = presented }
        return presenter.isBeingDismissed || presenter.isBeingPresented ? nil : presenter
    }

    func present(request: ConnectAirPlayRequest, session: ConnectAirPlaySession) -> Bool {
        guard route == nil, chooser == nil,
              !request.requiresSelectedRoute || hasSelectedRoute(),
              let url = AirPlayVideoRouteController.mediaURL(request.source.url),
              let presenter = foregroundPresenter() else { return false }

        let route = AirPlayVideoRouteController()
        let sheet = UIHostingController(rootView: ConnectAirPlaySheet(route: route, title: request.title) { [weak self] in
            self?.dismiss()
        })
        sheet.modalPresentationStyle = .pageSheet
        sheet.presentationController?.delegate = self
        self.route = route
        self.session = session
        self.sheet = sheet
        isLive = request.isLive
        keepAudioSession = request.requiresSelectedRoute
        presenter.present(sheet, animated: true) { [weak self] in
            guard self?.route === route else { return }
            route.load(
                url: url,
                headers: request.source.headers,
                startPositionMs: request.isLive ? 0 : request.positionMs,
                autoplay: request.playing,
                isLive: request.isLive,
                requiresSelectedRoute: request.requiresSelectedRoute
            )
        }
        return true
    }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        if route == nil {
            finishChoosing()
        } else {
            finish()
        }
    }

    private func dismiss() {
        sheet?.dismiss(animated: true) { [weak self] in self?.finish() }
    }

    private func finish() {
        guard let route, let session else { return }
        let positionMs = isLive ? -1 : route.resumePositionMs
        route.teardown(keepAudioSession: keepAudioSession && hasSelectedRoute())
        self.route = nil
        self.session = nil
        sheet = nil
        session.finish(positionMs: positionMs)
    }
}

private struct ConnectAirPlayChooser: View {
    let onClose: () -> Void

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("Choose an AirPlay device")
                    Spacer()
                    ConnectAirPlayRoutePicker()
                        .frame(width: 44, height: 44)
                }
                Text("Your next video will play on the selected device.")
                    .foregroundStyle(.secondary)
                Spacer()
            }
            .padding()
            .navigationTitle("AirPlay")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done", action: onClose)
                }
            }
        }
    }
}

private struct ConnectAirPlaySheet: View {
    @ObservedObject var route: AirPlayVideoRouteController
    let title: String
    let onClose: () -> Void

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                HStack {
                    Text("Choose an AirPlay device")
                    Spacer()
                    ConnectAirPlayRoutePicker()
                        .frame(width: 44, height: 44)
                }
                if route.state == .failed {
                    Text(route.failureMessage)
                        .foregroundStyle(.secondary)
                } else if route.state == .converting {
                    ProgressView("Converting stream for AirPlay…")
                } else {
                    VideoPlayer(player: route.player)
                        .aspectRatio(16 / 9.0, contentMode: .fit)
                }
                if !title.isEmpty {
                    Text(title)
                        .font(.headline)
                }
                Spacer(minLength: 0)
            }
            .padding()
            .navigationTitle("AirPlay")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done", action: onClose)
                }
            }
        }
    }
}
