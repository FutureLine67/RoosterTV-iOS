import ComposeApp
import Foundation
import GoogleCastDynamic

@MainActor
final class ConnectCastSenderImpl: NSObject, @preconcurrency ConnectCastSender,
    @preconcurrency GCKSessionManagerListener, @preconcurrency GCKRequestDelegate {
    static let shared = ConnectCastSenderImpl()

    private var context: GCKCastContext?
    private var pendingTransfer: ConnectCastRequest?
    private var currentLoad: GCKRequest?
    private var currentTransferURL: String?

    func start() {
        guard context == nil else { return }
        let criteria = GCKDiscoveryCriteria(applicationID: kGCKDefaultMediaReceiverApplicationID)
        let options = GCKCastOptions(discoveryCriteria: criteria)
        options.disableDiscoveryAutostart = true
        GCKCastContext.setSharedInstanceWith(options)
        let context = GCKCastContext.sharedInstance()
        context.sessionManager.add(self)
        context.useDefaultExpandedMediaControls = true
        self.context = context
        ConnectCastPlatform.shared.install(sender: self)
        NotificationCenter.default.addObserver(
            self, selector: #selector(castDialogDidHide),
            name: .gckuiCastDialogDidHide, object: nil
        )
    }

    func openChooser() -> Bool {
        pendingTransfer = nil
        return showCastDialog()
    }

    private func showCastDialog() -> Bool {
        guard let context else { return false }
        context.discoveryManager.startDiscovery()
        context.presentCastDialog()
        return true
    }

    func isConnected() -> Bool {
        context?.sessionManager.hasConnectedCastSession() == true
    }

    func loadConnected(request: ConnectCastRequest) -> Bool {
        pendingTransfer = nil
        return load(request, isTransfer: false)
    }

    func castOrOpenChooser(request: ConnectCastRequest) -> Bool {
        if isConnected() {
            return load(request, isTransfer: true)
        }
        pendingTransfer = request
        if showCastDialog() { return true }
        pendingTransfer = nil
        return false
    }

    func disconnect() {
        pendingTransfer = nil
        context?.sessionManager.endSessionAndStopCasting(true)
    }

    private func load(_ request: ConnectCastRequest, isTransfer: Bool) -> Bool {
        guard isConnected(),
              let client = context?.sessionManager.currentCastSession?.remoteMediaClient,
              let url = URL(string: request.url) else { return false }
        let metadata = GCKMediaMetadata(metadataType: .generic)
        metadata.setString(request.title, forKey: kGCKMetadataKeyTitle)

        let media = GCKMediaInformationBuilder(contentURL: url)
        media.contentType = request.mimeType
        media.streamType = request.isLive ? .live : .buffered
        media.metadata = metadata

        let data = GCKMediaLoadRequestDataBuilder()
        data.mediaInformation = media.build()
        data.autoplay = true
        if !request.isLive {
            data.startTime = Double(request.startPositionMs) / 1_000
        }
        let load = client.loadMedia(with: data.build())
        currentLoad = load
        currentTransferURL = isTransfer ? request.url : nil
        load.delegate = self
        return true
    }

    @objc private func castDialogDidHide() {
        Task { @MainActor in
            if context?.sessionManager.connectionState == .disconnected {
                pendingTransfer = nil
            }
        }
    }

    func sessionManager(_ sessionManager: GCKSessionManager, didStart session: GCKCastSession) {
        guard let request = pendingTransfer else { return }
        pendingTransfer = nil
        guard request.url == ConnectPlaybackBridge.shared.mediaSource()?.url else { return }
        if !load(request, isTransfer: true) {
            ConnectRuntime.shared.reportCastError(message: "Chromecast couldn’t open this stream.")
        }
    }

    func sessionManager(_ sessionManager: GCKSessionManager, didFailToStart session: GCKCastSession, withError error: Error) {
        pendingTransfer = nil
        ConnectRuntime.shared.reportCastError(message: "Couldn’t connect to the Chromecast device.")
    }

    func requestDidComplete(_ request: GCKRequest) {
        guard request === currentLoad else { return }
        if let url = currentTransferURL {
            ConnectRuntime.shared.finishCastTransfer(url: url)
        }
        currentLoad = nil
        currentTransferURL = nil
    }

    func request(_ request: GCKRequest, didFailWithError error: GCKError) {
        guard request === currentLoad else { return }
        currentLoad = nil
        currentTransferURL = nil
        ConnectRuntime.shared.reportCastError(message: "The Chromecast device couldn’t play this stream.")
    }
}
