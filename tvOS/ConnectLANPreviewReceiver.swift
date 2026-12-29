import Darwin
import AVFoundation
import Foundation
import Network
import SwiftUI
import UIKit

@MainActor
final class ConnectLANPreviewReceiver: ObservableObject {
    @Published private(set) var payload: String?
    @Published private(set) var running = false
    @Published private(set) var message = ""
    private let listener = ConnectLANListener()
    private let pairing = ConnectLANPairing()
    private var expiry: Task<Void, Never>?
    weak var owner: ConnectReceiver?
    private weak var player: AVPlayer?
    private var itemId: UUID?

    func start() {
        guard !running, let host = Self.localIPv4(), let address = IPv4Address(host) else {
            message = "Connect the Apple TV to local Wi-Fi or Ethernet."
            return
        }
        do {
            let receiver = try ConnectLANIdentity.load()
            try listener.start(
                identity: receiver.identity, label: "RoosterTV Apple TV", address: address,
                authenticate: pairing.authenticate, isAuthorized: pairing.isAuthorized,
                command: { [weak self] frame in
                    await self?.apply(frame) ?? ["status": "unavailable"]
                },
                disconnect: { _ in }
            )
            payload = try pairing.issue(host: host, pin: receiver.publicKeyPin)
            running = true
            message = ""
            expiry = Task {
                do {
                    try await Task.sleep(for: .seconds(120))
                    payload = nil
                } catch {}
            }
        } catch {
            stop()
            message = "The local receiver could not start."
        }
    }

    func stop() {
        expiry?.cancel()
        expiry = nil
        listener.stop()
        pairing.clear()
        payload = nil
        running = false
    }

    func attach(_ player: AVPlayer, item: Playing) {
        self.player = player
        itemId = item.id
    }

    func detach(item: Playing) {
        if itemId == item.id { player = nil; itemId = nil }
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
        case "stop": account.playing = nil
        default: return ["status": "unsupported_command"]
        }
        return ["status": "applied"]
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
            Button(receiver.running ? "Stop local receiver" : "Start local pairing preview") {
                if receiver.running { receiver.stop() } else { receiver.start() }
            }
            if let payload = receiver.payload, let image = makeQR(payload) {
                Image(uiImage: image).interpolation(.none)
                    .frame(width: 220, height: 220).padding(12).background(Color.white)
                    .accessibilityLabel("Local pairing QR code")
            }
            if !receiver.message.isEmpty { Text(receiver.message) }
        }
    }
}
