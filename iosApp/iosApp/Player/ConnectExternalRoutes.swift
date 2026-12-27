import Foundation
import UIKit
import AVKit
import GoogleCastDynamic
import ComposeApp

/// Process-retained owners. Only user-initiated requests can release or load media.
@MainActor
final class ConnectExternalRoutes: NSObject, IosExternalRouteProvider, IosExternalReleaseCallback, GCKRequestDelegate {
    static let shared = ConnectExternalRoutes()
    private let airPlay = AirPlayVideoRouteController()
    private var request: ConnectCastRequest?
    private var requestId: Int64 = 0
    private var usingAirPlay = false
    private var releasing = false
    private var loaded = false
    private var pendingUntil: Date?
    private var timer: Timer?
    private var lastSample = Date.distantPast
    private var stopRequest: GCKRequest?
    private var loadRequest: GCKRequest?
    private var installed = false

    func install() {
        guard !installed else { return }
        installed = true
        let options = GCKCastOptions(discoveryCriteria: GCKDiscoveryCriteria(applicationID: kGCKDefaultMediaReceiverApplicationID))
        options.disableDiscoveryAutostart = true
        GCKCastContext.setSharedInstanceWith(options)
        GCKCastContext.sharedInstance().useDefaultExpandedMediaControls = true
        IosExternalRouteBridge.shared.install(provider: self)
        airPlay.onStateChange = { [weak self] state, _ in
            guard let self, self.usingAirPlay else { return }
            if state == .failed { self.fail("AirPlay could not open this stream. Choose a compatible stream or play on the phone.") }
            else if state == .ended { self.sample(ended: true) }
        }
    }

    func available() -> Bool { installed }

    func present(request: ConnectCastRequest, requestId: Int64, airPlay: Bool) -> Bool {
        guard Thread.isMainThread, let url = URL(string: request.url),
              url.scheme == "https", url.host != nil, url.user == nil, url.password == nil,
              !request.url.contains("|"), presenter() != nil else { return false }
        if loaded {
            if usingAirPlay { showAirPlayControls() }
            else { GCKCastContext.sharedInstance().presentDefaultExpandedMediaControls() }
            return true
        }
        self.request = request
        self.requestId = requestId
        usingAirPlay = airPlay
        releasing = false
        pendingUntil = Date().addingTimeInterval(60)
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.poll() }
        }
        if airPlay {
            beginRelease()
        } else {
            GCKCastContext.sharedInstance().discoveryManager.startDiscovery()
            if GCKCastContext.sharedInstance().sessionManager.currentCastSession != nil { beginRelease() }
            else { GCKCastContext.sharedInstance().presentCastDialog() }
        }
        return true
    }

    private func beginRelease() {
        guard !releasing, !loaded, request != nil else { return }
        releasing = true
        IosExternalRouteBridge.shared.release(requestId: requestId, callback: self)
    }

    func ready(requestId: Int64, positionMs: Int64) {
        guard self.requestId == requestId, let request, let url = URL(string: request.url) else { return }
        pendingUntil = nil
        if usingAirPlay {
            loaded = airPlay.load(url: url, startPositionMs: request.isLive ? 0 : positionMs, autoplay: true)
            if loaded { showAirPlayControls() }
            else { fail("This stream is not supported by AirPlay.") }
        } else {
            guard let client = GCKCastContext.sharedInstance().sessionManager.currentCastSession?.remoteMediaClient else {
                fail("The Cast connection ended before playback started."); return
            }
            let metadata = GCKMediaMetadata(metadataType: .generic)
            metadata.setString(request.title, forKey: kGCKMetadataKeyTitle)
            let information = GCKMediaInformationBuilder(contentURL: url)
            information.contentType = request.mimeType
            information.streamType = request.isLive ? .live : .buffered
            information.metadata = metadata
            let load = GCKMediaLoadRequestDataBuilder()
            load.mediaInformation = information.build()
            load.autoplay = NSNumber(value: true)
            load.startTime = request.isLive ? 0 : Double(positionMs) / 1000
            loadRequest = client.loadMedia(with: load.build())
            loadRequest?.delegate = self
            loaded = true
            GCKCastContext.sharedInstance().presentDefaultExpandedMediaControls()
        }
    }

    func failed(requestId: Int64, message: String) {
        guard requestId == self.requestId else { return }
        fail(message)
    }

    func request(_ request: GCKRequest, didFailWithError error: GCKError) {
        if request === stopRequest { stopRequest = nil; return }
        guard request === loadRequest else { return }
        // Do not retry a rejected Cast consent dialog or duplicate an ambiguous load.
        fail("Cast could not load this stream. Choose another stream or play on the phone.")
    }

    func requestDidComplete(_ request: GCKRequest) {
        guard request === stopRequest else { return }
        stopRequest = nil
        IosExternalRouteBridge.shared.restoreAfterConfirmedStop(requestId: requestId)
    }

    private func stopAndRestore() {
        if usingAirPlay {
            airPlay.teardown()
            IosExternalRouteBridge.shared.restoreAfterConfirmedStop(requestId: requestId)
        } else if let client = GCKCastContext.sharedInstance().sessionManager.currentCastSession?.remoteMediaClient {
            stopRequest = client.stop()
            stopRequest?.delegate = self
        }
        // Without a Cast stop acknowledgement the phone must not create a second connection.
    }

    private func poll() {
        if !loaded {
            if let until = pendingUntil, Date() > until { fail("No route was selected."); return }
            if !usingAirPlay, GCKCastContext.sharedInstance().sessionManager.currentCastSession != nil { beginRelease() }
            return
        }
        if !usingAirPlay, GCKCastContext.sharedInstance().sessionManager.currentCastSession == nil {
            fail("The Cast connection ended. The receiver may finish its current item.")
            return
        }
        if Date().timeIntervalSince(lastSample) >= 10 { sample(ended: false) }
    }

    private func sample(ended: Bool) {
        guard loaded else { return }
        lastSample = Date()
        var position: Double = 0, duration: Double = 0
        var playing = false, finished = ended
        if usingAirPlay {
            position = airPlay.player.currentTime().seconds
            duration = airPlay.player.currentItem?.duration.seconds ?? 0
            playing = airPlay.player.timeControlStatus == .playing
        } else if let status = GCKCastContext.sharedInstance().sessionManager.currentCastSession?.remoteMediaClient?.mediaStatus {
            // Ignore old receiver status until this exact load becomes current.
            guard status.mediaInformation?.contentURL?.absoluteString == request?.url else { return }
            position = status.streamPosition
            duration = status.mediaInformation?.streamDuration ?? 0
            playing = status.playerState == .playing
            finished = status.playerState == .idle && status.idleReason == .finished
        }
        IosExternalRouteBridge.shared.sample(requestId: requestId,
            positionMs: position.isFinite ? Int64(max(0, position) * 1000) : 0,
            durationMs: duration.isFinite ? Int64(max(0, duration) * 1000) : 0,
            playing: playing, ended: finished)
        if finished { timer?.invalidate(); timer = nil; loaded = false; request = nil }
    }

    func disconnect() {
        sample(ended: false)
        timer?.invalidate(); timer = nil
        if usingAirPlay { airPlay.teardown() }
        else { GCKCastContext.sharedInstance().sessionManager.endSessionAndStopCasting(false) }
        loadRequest = nil; request = nil; loaded = false; releasing = false
    }

    private func fail(_ message: String) {
        let offeredRecovery = releasing || loaded
        timer?.invalidate(); timer = nil
        if usingAirPlay { airPlay.teardown() }
        loaded = false; releasing = false; request = nil; loadRequest = nil
        IosExternalRouteBridge.shared.failed(requestId: requestId, message: message)
        if offeredRecovery, let parent = presenter() {
            let alert = UIAlertController(title: "Playback route ended", message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Keep stopped", style: .cancel))
            if usingAirPlay || GCKCastContext.sharedInstance().sessionManager.currentCastSession != nil {
                alert.addAction(UIAlertAction(title: "Stop route and play on phone", style: .default) { [weak self] _ in
                    self?.stopAndRestore()
                })
            }
            parent.present(alert, animated: true)
        }
    }

    private func showAirPlayControls() {
        guard let parent = presenter() else { return }
        let controller = AVPlayerViewController()
        controller.player = airPlay.player
        controller.allowsPictureInPicturePlayback = true
        parent.present(controller, animated: true)
    }

    private func presenter() -> UIViewController? {
        let window = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap { $0.windows }.first { $0.isKeyWindow }
        var controller = window?.rootViewController
        while let presented = controller?.presentedViewController { controller = presented }
        return controller
    }
}
