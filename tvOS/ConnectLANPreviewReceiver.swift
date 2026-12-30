import CryptoKit
import Darwin
import Security
import AVFoundation
import Foundation
import Network
import SwiftUI
import UIKit

@MainActor
final class ConnectLANPreviewReceiver: ObservableObject {
    @Published private(set) var payload: String?
    @Published private(set) var localAddress: String?
    @Published private(set) var running = false
    @Published private(set) var message = ""
    private let listener = ConnectLANListener()
    private let pairing = ConnectLANPairing()
    private var expiry: Task<Void, Never>?
    private var publicKeyPin: String?
    private let enabledKey = "roostertv.connect.localReceiverEnabled"
    private var accountIdentity: ConnectLANAccountIdentity?
    weak var owner: ConnectReceiver?
    private weak var player: AVPlayer?
    private var itemId: UUID?
    private var armedNext: UUID?
    private var nextTask: Task<Void, Never>?

    private func cancelNext() {
        armedNext = nil
        nextTask?.cancel()
        nextTask = nil
    }

    func startIfEnabled() {
        guard UserDefaults.standard.object(forKey: enabledKey) as? Bool != false else { return }
        start()
    }

    func toggleReceiving() {
        UserDefaults.standard.set(!running, forKey: enabledKey)
        if running { stop() } else { start() }
    }

    private func start() {
        guard !running else { return }
        guard let host = Self.localIPv4(), let address = IPv4Address(host) else {
            message = "Connect the Apple TV to local Wi-Fi or Ethernet."
            return
        }
        do {
            let receiver = try ConnectLANIdentity.load()
            try listener.start(
                identity: receiver.identity, pin: receiver.publicKeyPin,
                accountIdentity: { [weak self] in try await self?.verifiedIdentity(receiver.identity) },
                label: "RoosterTV Apple TV", address: address,
                authenticate: pairing.authenticate, isAuthorized: pairing.isAuthorized,
                command: { [weak self] frame in
                    await self?.apply(frame) ?? ["status": "unavailable"]
                }
            )
            publicKeyPin = receiver.publicKeyPin
            localAddress = host
            running = true
            message = ""
        } catch {
            stop()
            message = "The local receiver could not start."
        }
    }

    func showGuestCode() {
        guard running, let host = localAddress, let pin = publicKeyPin else { return }
        expirationReset()
        do {
            payload = try pairing.issue(host: host, pin: pin)
            expiry = Task {
                do {
                    try await Task.sleep(for: .seconds(120))
                    payload = nil
                } catch {}
            }
        } catch {
            message = "Could not generate a guest code."
        }
    }

    private func expirationReset() {
        expiry?.cancel()
        expiry = nil
        payload = nil
    }

    func stop(disarmAutoplay: Bool = true) {
        if disarmAutoplay { cancelNext() }
        expirationReset()
        listener.stop()
        pairing.clear()
        accountIdentity = nil
        localAddress = nil
        publicKeyPin = nil
        running = false
    }

    private func verifiedIdentity(_ identity: SecIdentity) async throws -> ConnectLANAccountIdentity? {
        if let cached = accountIdentity, cached.stillSignedIn(), cached.device.expiry.timeIntervalSinceNow > 15 {
            return cached
        }
        guard let account = owner?.account, account.connectSignedIn,
              let spki = ConnectLANAccountCredential.decode(Self.issuerSpki) else { return nil }
        var certificate: SecCertificate?
        guard SecIdentityCopyCertificate(identity, &certificate) == errSecSuccess, let certificate,
              let key = SecCertificateCopyKey(certificate),
              let point = SecKeyCopyExternalRepresentation(key, nil) as Data?, point.count == 65 else { return nil }
        let generation = account.generation
        let x = ConnectLANAccountCredential.encode(point[1..<33])
        let y = ConnectLANAccountCredential.encode(point[33..<65])
        guard let issued = try await account.issueLocalDeviceCredential(x: x, y: y),
              account.generation == generation, account.connectSignedIn else { return nil }
        let issuer = try P256.Signing.PublicKey(derRepresentation: spki)
        let device = try ConnectLANAccountCredential(issued, signedBy: issuer)
        guard device.deviceKey.x963Representation == point else { return nil }
        let cached = ConnectLANAccountIdentity(encoded: issued, device: device, issuer: issuer) { [weak account] in
            account?.generation == generation && account?.connectSignedIn == true
        }
        accountIdentity = cached
        return cached
    }

    private static let issuerSpki: Substring = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAELeHAIwrSEi9ysgciMx3iPltJb3GH7fyFuQrHWwSBOHlQTty6AX0l07oniTev_keX3CXe5dZsHOVYQmHNPFyiMg"

    func attach(_ player: AVPlayer, item: Playing) {
        self.player = player
        itemId = item.id
    }

    func detach(item: Playing) {
        if itemId == item.id {
            cancelNext()
            player = nil
            itemId = nil
        }
    }

    private func apply(_ frame: ConnectLANFrame) async -> [String: Any] {
        guard let owner, let account = owner.account, !account.guest, !owner.guestGate else {
            return ["status": "unavailable"]
        }
        if frame.type == "openItem" {
            guard account.playing == nil else { return ["status": "receiver_busy"] }
            return open(frame.body, account: account)
        }
        guard let item = account.playing, item.connect == nil,
              let player, itemId == item.id else {
            if frame.type == "state" { return ["current": NSNull()] }
            return ["status": "stale_item"]
        }
        let session = item.lanSessionId ?? "tv-local"
        let id = item.id.uuidString
        if frame.type == "state" {
            let position = player.currentTime().seconds
            let playing = player.timeControlStatus == .playing
            let state = player.status == .failed || player.currentItem?.status == .failed ? "error"
                : (playing ? "playing" : player.timeControlStatus == .waitingToPlayAtSpecifiedRate ? "buffering" : "paused")
            return ["current": [
                "sessionId": session, "itemId": id, "state": state,
                "positionMs": position.isFinite ? max(0, position * 1000) : 0,
                "firstFrame": playing && player.currentItem?.status == .readyToPlay && position.isFinite && position > 0
            ]]
        }
        guard frame.body["sessionId"] as? String == session, frame.body["itemId"] as? String == id else {
            return ["status": "stale_item"]
        }
        switch frame.type {
        case "setPaused":
            guard let paused = frame.body["paused"] as? Bool else { return ["status": "invalid_request"] }
            if paused { player.pause() } else { player.play() }
        case "seekTo":
            guard item.liveHistory == nil, let ms = frame.body["positionMs"] as? Int, ms >= 0 else {
                return ["status": "invalid_request"]
            }
            let duration = player.currentItem?.duration.seconds ?? 0
            let seconds = Double(ms) / 1000
            let target = duration.isFinite && duration > 0 ? min(seconds, duration) : seconds
            _ = await player.seek(to: CMTime(seconds: target, preferredTimescale: 600))
        case "armNext":
            guard item.lanSessionId != nil, item.progress?.show.type == "series" else {
                return ["status": "unsupported_media"]
            }
            if armedNext != item.id {
                cancelNext()
                armedNext = item.id
            }
        case "cancelNext": cancelNext()
        case "stop":
            cancelNext()
            account.playing = nil
        default: return ["status": "unsupported_command"]
        }
        return ["status": "applied"]
    }

    func advanceAfterCompletion(_ item: Playing) {
        guard armedNext == item.id, nextTask == nil, let owner, let account = owner.account,
              let progress = item.progress, let season = progress.season, let episode = progress.episode,
              let session = item.lanSessionId, let generation = item.progressSession, let profile = item.progressProfile
        else { return }
        nextTask = Task { @MainActor [weak self, weak account] in
            guard let self, let account else { return }
            defer {
                if self.armedNext == item.id {
                    self.armedNext = nil
                    self.nextTask = nil
                }
            }
            do {
                let episodes: [Row]
                #if STORE
                episodes = try await account.storeEpisodes(progress.id)
                #else
                let data = try await account.object(cinema + "/meta/series/" + escape(progress.id) + ".json")
                episodes = (data["meta"] as? Row)?.rows("videos") ?? []
                #endif
                let following = episodes.compactMap { row -> (season: Int, episode: Int, id: String)? in
                    let id = row.text("id")
                    guard !id.isEmpty, let s = Int(row.text("season")), let e = Int(row.text("episode")), e > 0,
                          s == season && e > episode || s > season else { return nil }
                    return (s, e, id)
                }.min { ($0.season, $0.episode) < ($1.season, $1.episode) }
                guard let following, !Task.isCancelled, self.armedNext == item.id,
                      account.generation == generation, account.profile == profile else { return }
                let sources = try await account.options("series", following.id, name: progress.show.name)
                guard let source = sources.first, !Task.isCancelled, self.armedNext == item.id,
                      account.playing?.id == item.id, account.generation == generation,
                      account.profile == profile, !account.guest, !owner.guestGate else { return }
                let nextProgress = CatalogProgress(show: progress.show, season: following.season,
                                                   episode: following.episode, position: 0)
                var next = source.tracking(nextProgress, profile: profile, session: generation)
                next.lanSessionId = session
                account.playing = next
            } catch {
                // Resolving the next item can fail without changing completed playback.
            }
        }
    }

    private func open(_ body: [String: Any], account: Account) -> [String: Any] {
        guard let source = body["streamUrl"] as? String, let url = URL(string: source),
              url.scheme == "https", url.host != nil, url.user == nil, url.password == nil,
              let title = body["title"] as? String, !title.isEmpty, title.utf8.count <= 256,
              let id = body["contentId"] as? String, !id.isEmpty, id.utf8.count <= 256,
              let type = body["contentType"] as? String, ["movie", "series", "live"].contains(type),
              let ms = body["positionMs"] as? Int, ms >= 0
        else { return ["status": "unsupported_media"] }
        let session = UUID().uuidString
        var item = Playing(url: url)
        item.lanSessionId = session
        if type == "live" {
            guard ms == 0 else { return ["status": "unsupported_media"] }
            item.liveHistory = LivePlaybackHistory(key: id, profile: account.profile, session: account.generation, addToRecent: true)
        } else {
            let season = body["season"] as? Int
            let episode = body["episode"] as? Int
            if type == "series" {
                guard let season, season >= 0, let episode, episode > 0,
                      body["videoId"] as? String == "\(id):\(season):\(episode)"
                else { return ["status": "missing_episode"] }
            }
            let show = Show(id: id, type: type, name: title, poster: "", background: "", description: "")
            let progress = CatalogProgress(show: show, season: type == "series" ? season : nil,
                                           episode: type == "series" ? episode : nil, position: Double(ms) / 1000)
            item = item.tracking(progress, profile: account.profile, session: account.generation)
        }
        account.playing = item
        return ["status": "opening", "sessionId": session, "itemId": item.id.uuidString]
    }

    private static func localIPv4() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let list else { return nil }
        defer { freeifaddrs(list) }
        var cursor: UnsafeMutablePointer<ifaddrs>? = list
        while let next = cursor {
            let interface = next.pointee
            cursor = interface.ifa_next
            let name = String(cString: interface.ifa_name)
            guard name.hasPrefix("en"), interface.ifa_flags & UInt32(IFF_UP) != 0,
                  let address = interface.ifa_addr, address.pointee.sa_family == UInt8(AF_INET)
            else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0
            else { continue }
            let text = String(cString: host)
            let bytes = text.split(separator: ".").compactMap { UInt8($0) }
            if bytes.count == 4 && (bytes[0] == 10 || (bytes[0] == 172 && (16...31).contains(bytes[1])) ||
                (bytes[0] == 192 && bytes[1] == 168)) { return text }
        }
        return nil
    }
}

struct ConnectLANReceiverSettings: View {
    @ObservedObject var receiver: ConnectLANPreviewReceiver
    let makeQR: (String) -> UIImage?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Button(receiver.running ? "Stop local receiver" : "Start local receiver") {
                receiver.toggleReceiving()
            }
            if receiver.running {
                Button(receiver.payload == nil ? "Show guest code" : "New guest code") {
                    receiver.showGuestCode()
                }
            }
            if let payload = receiver.payload, let code = ConnectLANPairing.guestCode(from: payload) {
                Text("Guest TV code")
                Text(code).font(.system(.body, design: .monospaced))
            }
            if let payload = receiver.payload, let image = makeQR(payload) {
                Image(uiImage: image).interpolation(.none)
                    .frame(width: 220, height: 220).padding(12).background(Color.white)
                    .accessibilityLabel("Local pairing QR code")
            }
            if let address = receiver.localAddress { Text("TV local IP: \(address)") }
            if !receiver.message.isEmpty { Text(receiver.message) }
        }
    }
}
