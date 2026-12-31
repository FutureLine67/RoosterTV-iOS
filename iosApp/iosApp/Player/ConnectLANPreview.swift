import ComposeApp
import CoreImage
import CryptoKit
import ImageIO
import PhotosUI
import Security
import UIKit
import UniformTypeIdentifiers

@MainActor
final class ConnectLANPreview: NSObject, @preconcurrency ConnectLanPreviewPresenter, PHPickerViewControllerDelegate {
    static let shared = ConnectLANPreview()

    private struct Pairing: Codable {
        let host: String
        let port: UInt16
        let pin: String
        let id: String
        let token: String
    }

    private var pairing = ConnectLANPreview.loadPairing()
    private var busy = false
    private let accountDeviceKey = P256.Signing.PrivateKey()
    private var accountReceiver: ConnectLANDiscovery.Address?
    private var accountReceiverOwner: String?
    private var accountProbeInProgress = false
    private var nearbyDevices: [ConnectLANDiscovery.Address] = []
    private var selectedName: String?
    private var accountDeviceIDs: Set<String> = []
    private var guestTarget: ConnectLANDiscovery.Address?
    private var roku: ConnectLANRokuHTTP?
    private var hasReceiver: Bool { pairing != nil || accountReceiver != nil || roku?.isConnected == true }

    @MainActor
    private enum RemoteConnection {
        case tv(ConnectLANClient)
        case roku(ConnectLANRokuHTTP)

        var tv: ConnectLANClient? {
            if case .tv(let client) = self { return client }
            return nil
        }

        func close() { tv?.close() }

        func exchange(type: String, body: [String: Any]) async throws -> [String: Any] {
            switch self {
            case .tv(let client): return try await client.exchange(type: type, body: body)
            case .roku(let endpoint): return try await endpoint.exchange(type: type, body: body)
            }
        }
    }

    private var autoplaySession: String?

    private override init() { super.init() }

    private func cancelTVAutoplay() async {
        guard let session = autoplaySession, !busy else { return }
        busy = true
        defer { busy = false }
        do {
            let client = try await connectReceiver()
            defer { client.close() }
            let state = try await client.exchange(type: "state", body: [:])
            guard let current = state["current"] as? [String: Any],
                  current["sessionId"] as? String == session, let item = current["itemId"] as? String else {
                autoplaySession = nil
                report("That handoff is no longer active.")
                return
            }
            let result = try await client.exchange(type: "cancelNext", body: ["sessionId": session, "itemId": item])
            if result["status"] as? String == "applied" {
                autoplaySession = nil
                report("TV autoplay canceled.")
            } else {
                report("The TV declined the autoplay command.")
            }
        } catch {
            report("Could not cancel autoplay on this network.")
        }
    }

    func show() {
        guard let host = presenter(), !busy else { return }
        let dialog = UIAlertController(
            title: "Rooster TV Remote",
            message: selectedName,
            preferredStyle: .alert
        )
        if pairing != nil {
            dialog.addTextField {
                $0.placeholder = "TV local IP or IP:port"
                $0.keyboardType = .numbersAndPunctuation
                $0.autocorrectionType = .no
            }
            dialog.addAction(UIAlertAction(title: "Reconnect by local address", style: .default) { [weak self, weak dialog] _ in
                let address = dialog?.textFields?.last?.text ?? ""
                Task { await self?.reconnectManually(address) }
            })
        }
        if hasReceiver {
            dialog.addAction(UIAlertAction(title: "Check paired TV", style: .default) { [weak self] _ in
                Task { await self?.check() }
            })
            dialog.addAction(UIAlertAction(title: "Play or pause TV", style: .default) { [weak self] _ in
                Task { await self?.check(.toggle) }
            })
            let remoteActions: [(String, RemoteCommand)] = [
                ("Back 10 seconds", .seek(-10_000)),
                ("Forward 10 seconds", .seek(10_000)),
                ("Stop TV playback", .stop)
            ]
            for (title, command) in remoteActions {
                dialog.addAction(UIAlertAction(title: title, style: .default) { [weak self] _ in
                    Task { await self?.check(command) }
                })
            }
            if ConnectPlaybackBridge.shared.snapshot().content != nil {
                dialog.addAction(UIAlertAction(title: "Send current stream locally", style: .default) { [weak self] _ in
                    Task { await self?.handoff() }
                })
            }
            if ConnectPlaybackBridge.shared.snapshot().content?.kind == "episode" {
                dialog.addAction(UIAlertAction(title: "Send episode with autoplay", style: .default) { [weak self] _ in
                    Task { await self?.handoff(autoplay: true) }
                })
            }
            if autoplaySession != nil {
                dialog.addAction(UIAlertAction(title: "Cancel TV autoplay", style: .default) { [weak self] _ in
                    Task { await self?.cancelTVAutoplay() }
                })
            }
            dialog.addAction(UIAlertAction(title: "Forget paired TV", style: .destructive) { [weak self] _ in
                self?.forgetPairing()
            })
        }
        dialog.addAction(UIAlertAction(title: "Cancel", style: .cancel))
        host.present(dialog, animated: true)
    }

    func discover() {
        guard !accountProbeInProgress else { return }
        accountProbeInProgress = true
        accountDeviceIDs.removeAll()
        publishDevices(searching: true)
        Task {
            nearbyDevices = (try? await ConnectLANDiscovery().discover()) ?? []
            publishDevices(searching: true)
            defer {
                accountProbeInProgress = false
                publishDevices(searching: false)
            }
            let accountMatch = await findAccountReceiver(nearbyDevices)
            if let receiver = accountMatch {
                selectedName = receiver.name
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: receiver.name, guestName: nil)
            } else if let roku, roku.isConnected {
                return
            } else if let pairing, let device = nearbyDevices.first(where: {
                $0.host == pairing.host && $0.port == pairing.port && ($0.candidatePin == nil || $0.candidatePin == pairing.pin)
            }), let client = try? await reconnect(to: pairing, rediscover: false) {
                client.close()
                selectedName = device.name
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: device.name, guestName: nil)
            } else {
                selectedName = nil
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: nil, guestName: nil)
            }
        }
    }

    func select(id: String) {
        guard !accountProbeInProgress, !busy,
              let device = nearbyDevices.first(where: { Self.deviceID($0) == id }) else { return }
        if !accountDeviceIDs.contains(id) {
            guestTarget = device
            ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: device.name)
            return
        }
        guestTarget = nil
        busy = true
        let accountId = ConnectLanPreviewPlatform.shared.signedInAccountId()
        Task {
            defer { busy = false }
            do {
                if device.supportsRokuAccount {
                    let keys = try await rokuProofKeys()
                    try await selectAccountReceiver(device, account: nil, rokuKeys: keys, accountId: accountId)
                } else {
                    let account = try await accountCredential()
                    try await selectAccountReceiver(device, account: account, rokuKeys: [], accountId: accountId)
                }
                autoplaySession = nil
                selectedName = device.name
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: device.name, guestName: nil)
            } catch {
                report("Could not connect to \(device.name) on this network.")
            }
        }
    }

    func openGuestCode() {
        guard !busy, !accountProbeInProgress else { return }
        guestTarget = nil
        ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: "a TV")
    }

    func dismissGuestCode() {
        guestTarget = nil
        ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: nil)
    }

    func pairGuest(code: String) {
        Task { await pair(code) }
    }

    func scanGuestCode() {
        showQRPhotoPicker()
    }

    func findByAddress() {
        guard !busy, !accountProbeInProgress, let host = presenter() else { return }
        let dialog = UIAlertController(title: "Find TV by local address", message: "Enter the TV’s local IP address. RoosterTV uses its default Connect port automatically.", preferredStyle: .alert)
        dialog.addTextField {
            $0.placeholder = "TV local IP address"
            $0.keyboardType = .numbersAndPunctuation
            $0.autocorrectionType = .no
        }
        dialog.addAction(UIAlertAction(title: "Cancel", style: .cancel))
        dialog.addAction(UIAlertAction(title: "Find TV", style: .default) { [weak self, weak dialog] _ in
            let address = dialog?.textFields?.first?.text ?? ""
            Task { await self?.findLocalReceiver(address) }
        })
        host.present(dialog, animated: true)
    }

    private func findLocalReceiver(_ input: String) async {
        guard !busy, !accountProbeInProgress else { return }
        let host = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard ConnectLANTransport.isLocalIPv4(host) else {
            report("Enter the TV’s local IPv4 address.")
            return
        }
        busy = true
        defer { busy = false }
        let accountId = ConnectLanPreviewPlatform.shared.signedInAccountId()
        do {
            let device = try await ConnectLANRokuHTTP.identify(host: host)
            let id = Self.deviceID(device)
            nearbyDevices.removeAll { Self.deviceID($0) == id }
            nearbyDevices.append(device)
            accountDeviceIDs.remove(id)
            defer { publishDevices(searching: false) }
            let account = device.supportsReverseAccount ? (try? await accountCredential()) : nil
            let keys = device.supportsRokuAccount ? (try? await rokuProofKeys()) ?? [] : []
            if await ownsReverseReceiver(device, account: account, rokuKeys: keys) {
                accountDeviceIDs.insert(id)
                try await selectAccountReceiver(device, account: account, rokuKeys: keys, accountId: accountId)
                guestTarget = nil
                selectedName = device.name
                autoplaySession = nil
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: nil)
            } else {
                guestTarget = device
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: device.name)
            }
        } catch {
            report("Could not connect to RoosterTV at that local address.")
        }
    }

    private static func deviceID(_ device: ConnectLANDiscovery.Address) -> String {
        "\(device.host):\(device.port)"
    }

    private func publishDevices(searching: Bool) {
        let devices = nearbyDevices.map {
            ConnectLanDevice(
                id: Self.deviceID($0), name: $0.name,
                onAccount: accountDeviceIDs.contains(Self.deviceID($0))
            )
        }
        ConnectLanPreviewPlatform.shared.updateDiscovery(devices: devices, searching: searching)
    }

    private func showQRPhotoPicker() {
        guard let host = presenter(), !busy else { return }
        var configuration = PHPickerConfiguration()
        configuration.filter = .images
        configuration.selectionLimit = 1
        let picker = PHPickerViewController(configuration: configuration)
        picker.delegate = self
        host.present(picker, animated: true)
    }

    func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        guard let provider = results.first?.itemProvider else {
            picker.dismiss(animated: true)
            return
        }
        busy = true
        picker.dismiss(animated: true) { [weak self] in
            guard let self else { return }
            guard let type = provider.registeredTypeIdentifiers.first(where: {
                UTType($0)?.conforms(to: .image) == true
            }) else {
                self.busy = false
                self.report("Choose a photo of the TV pairing QR.")
                return
            }
            provider.loadDataRepresentation(forTypeIdentifier: type) { [weak self] data, _ in
                let code = data.flatMap { Self.decodeQRPhoto($0) }
                Task { @MainActor in
                    guard let self else { return }
                    self.busy = false
                    guard let code else {
                        self.report("No readable pairing QR was found in that photo.")
                        return
                    }
                    await self.pair(code)
                }
            }
        }
    }

    private nonisolated static func decodeQRPhoto(_ data: Data) -> String? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 2048
              ] as CFDictionary),
              let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [
                CIDetectorAccuracy: CIDetectorAccuracyHigh
              ]) else { return nil }
        return detector.features(in: CIImage(cgImage: image))
            .compactMap { ($0 as? CIQRCodeFeature)?.messageString }
            .first { $0.utf8.count <= 1024 }
    }

    private func pair(_ code: String) async {
        guard !busy else { return }
        autoplaySession = nil
        busy = true
        defer { busy = false }
        do {
            if let target = guestTarget, target.transport == "roku-https-poll" {
                guard let address = ConnectLANRokuHTTP.wifiAddress() else { throw ConnectLANRokuHTTP.Failure.unavailable }
                let identity = try ConnectLANRokuIdentity.load(address: address)
                roku?.stop()
                roku = nil
                let endpoint = try ConnectLANRokuHTTP(address: address, identity: identity, code: code)
                do {
                    try await endpoint.pair(with: target.host, port: target.port)
                } catch {
                    endpoint.stop()
                    throw error
                }
                roku = endpoint
                accountReceiver = nil
                guestTarget = nil
                selectedName = target.name
                ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: nil)
                return
            }
            let endpoint = try Self.guestEndpoint(from: code)
            let (host, port, pin, secret) = endpoint
            if let target = guestTarget,
               target.host != host || target.port != port ||
                (target.candidatePin != nil && target.candidatePin != pin) {
                report("Enter the code shown on \(target.name).")
                return
            }
            let client = try ConnectLANClient(host: host, port: port, pin: pin)
            defer { client.close() }
            let result = try await client.exchange(type: "pair", body: ["secret": secret])
            guard let id = result["controllerId"] as? String, let token = result["token"] as? String
            else { throw ConnectLANClient.Failure.invalidFrame }
            let saved = Pairing(host: host, port: port, pin: pin, id: id, token: token)
            try Self.savePairing(saved)
            pairing = saved
            roku?.stop()
            roku = nil
            accountReceiver = nil
            guestTarget = nil
            selectedName = nearbyDevices.first(where: { $0.host == host && $0.port == port })?.name ?? host
            ConnectLanPreviewPlatform.shared.updateSelection(connectedName: selectedName, guestName: nil)
            report("TV paired on your local network.")
        } catch {
            report("Could not pair with the TV on this network.")
        }
    }

    private static func guestEndpoint(from input: String) throws -> (String, UInt16, String, String) {
        let code = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard code.utf8.count <= 1024 else { throw ConnectLANClient.Failure.invalidFrame }
        if code.hasPrefix("RT1-") {
            let encoded = code.dropFirst(4).filter { !$0.isWhitespace }
            let base64 = encoded.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
            guard encoded.count == 94, let bytes = Data(base64Encoded: base64 + "=="),
                  bytes.count == 70, ConnectLANTransport.base64URL(bytes) == encoded else {
                throw ConnectLANClient.Failure.invalidFrame
            }
            let host = bytes.prefix(4).map { String($0) }.joined(separator: ".")
            let port = (UInt16(bytes[4]) << 8) | UInt16(bytes[5])
            let pin = ConnectLANTransport.base64URL(bytes[6..<38])
            let secret = ConnectLANTransport.base64URL(bytes[38..<70])
            return (host, port, pin, secret)
        }
        guard let data = try JSONSerialization.jsonObject(with: Data(code.utf8)) as? [String: Any],
              data["v"] as? Int == 1, let host = data["host"] as? String,
              let rawPort = data["port"] as? Int, let port = UInt16(exactly: rawPort),
              let pin = data["pin"] as? String, let secret = data["secret"] as? String,
              secret.utf8.count == 43
        else { throw ConnectLANClient.Failure.invalidFrame }
        return (host, port, pin, secret)
    }

    private static var pairingQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "app.roostertv.connect.lan",
            kSecAttrAccount as String: "paired-receiver-v1"
        ]
    }

    private static func loadPairing() -> Pairing? {
        var query = pairingQuery
        query[kSecReturnData as String] = true
        var value: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &value) == errSecSuccess, let value = value as? Data
        else { return nil }
        return try? JSONDecoder().decode(Pairing.self, from: value)
    }

    private static func savePairing(_ pairing: Pairing) throws {
        let data = try JSONEncoder().encode(pairing)
        let update = SecItemUpdate(pairingQuery as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw ConnectLANClient.Failure.disconnected }
        var insert = pairingQuery
        insert[kSecValueData as String] = data
        insert[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else { throw ConnectLANClient.Failure.disconnected }
    }

    private func forgetPairing() {
        let result = SecItemDelete(Self.pairingQuery as CFDictionary)
        guard result == errSecSuccess || result == errSecItemNotFound else {
            report("Could not remove the local pairing.")
            return
        }
        autoplaySession = nil
        pairing = nil
        roku?.stop()
        roku = nil
        accountReceiver = nil
        selectedName = nil
        ConnectLanPreviewPlatform.shared.updateSelection(connectedName: nil, guestName: nil)
        report("Local pairing removed from this phone.")
    }

    private func reconnectManually(_ address: String) async {
        guard let pairing, !busy else { return }
        let parts = address.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(separator: ":", omittingEmptySubsequences: false)
        guard let part = parts.first, parts.count <= 2, ConnectLANTransport.isLocalIPv4(String(part)),
              let port = parts.count == 2 ? UInt16(parts[1]) : pairing.port, port > 0 else {
            report("Enter a local IPv4 address with an optional port.")
            return
        }
        busy = true
        defer { busy = false }
        let updated = Pairing(host: String(part), port: port, pin: pairing.pin, id: pairing.id, token: pairing.token)
        do {
            let client = try await reconnect(to: updated, rediscover: false)
            defer { client.close() }
            try Self.savePairing(updated)
            self.pairing = updated
            report("Reconnected to the paired TV.")
        } catch {
            report("Could not verify the paired TV at that address.")
        }
    }

    private func findAccountReceiver(_ endpoints: [ConnectLANDiscovery.Address]) async -> ConnectLANDiscovery.Address? {
        let previous = accountReceiver
        let accountId = ConnectLanPreviewPlatform.shared.signedInAccountId()
        let account = endpoints.contains { $0.candidatePin != nil || $0.supportsReverseAccount }
            ? (try? await accountCredential()) : nil
        let keys = endpoints.contains(where: \.supportsRokuAccount) ? (try? await rokuProofKeys()) ?? [] : []
        for endpoint in endpoints {
            if endpoint.supportsRokuAccount || endpoint.supportsReverseAccount {
                if await ownsReverseReceiver(endpoint, account: account, rokuKeys: keys) {
                    accountDeviceIDs.insert(Self.deviceID(endpoint))
                }
                continue
            }
            guard let (credential, issuer) = account else { continue }
            guard let local = try? ConnectLANAccountCredential(credential, signedBy: issuer),
                  let pin = endpoint.candidatePin,
                  let client = try? ConnectLANClient(host: endpoint.host, port: endpoint.port, pin: pin) else { continue }
            defer { client.close() }
            if (try? await client.accountChallenge(for: local, issuerKey: issuer)) != nil {
                accountDeviceIDs.insert(Self.deviceID(endpoint))
            }
        }
        if let roku, roku.isConnected { return nil }
        accountReceiver = nil
        accountReceiverOwner = nil
        let accountDevices = endpoints.filter { accountDeviceIDs.contains(Self.deviceID($0)) }
        var candidates = accountDevices
        if let preferredIndex = candidates.firstIndex(where: { $0 == previous }) {
            let preferred = candidates.remove(at: preferredIndex)
            candidates.insert(preferred, at: 0)
        }
        for candidate in candidates {
            guard !Task.isCancelled else { return nil }
            do {
                try await selectAccountReceiver(candidate, account: account, rokuKeys: keys, accountId: accountId)
                return candidate
            } catch {
                if Task.isCancelled { return nil }
            }
        }
        return nil
    }

    private func ownsReverseReceiver(
        _ device: ConnectLANDiscovery.Address, account: (String, P256.Signing.PublicKey)?,
        rokuKeys: [ConnectLANRokuHTTP.RokuProofKey]
    ) async -> Bool {
        if device.supportsRokuAccount, !rokuKeys.isEmpty {
            return (try? await ConnectLANRokuHTTP.probeRokuAccount(host: device.host, port: device.port, keys: rokuKeys)) != nil
        }
        if device.supportsReverseAccount, let (credential, issuer) = account {
            return (try? await ConnectLANRokuHTTP.probeAccount(
                host: device.host, port: device.port, credential: credential, key: accountDeviceKey, issuer: issuer
            )) != nil
        }
        return false
    }

    private func selectAccountReceiver(
        _ device: ConnectLANDiscovery.Address, account: (String, P256.Signing.PublicKey)?,
        rokuKeys: [ConnectLANRokuHTTP.RokuProofKey], accountId: String?
    ) async throws {
        guard let accountId, ConnectLanPreviewPlatform.shared.signedInAccountId() == accountId else {
            throw ConnectLANRokuHTTP.Failure.unavailable
        }
        if device.transport == "roku-https-poll" {
            guard device.supportsRokuAccount ? !rokuKeys.isEmpty : account != nil else {
                throw ConnectLANRokuHTTP.Failure.unavailable
            }
            guard let address = ConnectLANRokuHTTP.wifiAddress() else { throw ConnectLANRokuHTTP.Failure.unavailable }
            let identity = try ConnectLANRokuIdentity.load(address: address)
            roku?.stop()
            roku = nil
            let endpoint = try ConnectLANRokuHTTP(address: address, identity: identity, accountIsCurrent: {
                ConnectLanPreviewPlatform.shared.signedInAccountId() == accountId
            })
            do {
                if device.supportsRokuAccount {
                    try await endpoint.pairRokuAccount(host: device.host, port: device.port, keys: rokuKeys)
                } else if let (credential, issuer) = account {
                    try await endpoint.pairAccount(host: device.host, port: device.port, credential: credential,
                                                   key: accountDeviceKey, issuer: issuer)
                }
                try Task.checkCancellation()
            } catch {
                endpoint.stop()
                throw error
            }
            roku = endpoint
        } else {
            guard let (credential, issuer) = account else { throw ConnectLANClient.Failure.disconnected }
            let client = try await connectAccount(to: device, credential: credential, issuer: issuer)
            client.close()
            try Task.checkCancellation()
            roku?.stop()
            roku = nil
        }
        accountReceiver = device
        accountReceiverOwner = accountId
    }

    private func rokuProofKeys() async throws -> [ConnectLANRokuHTTP.RokuProofKey] {
        guard let text = try await ConnectLanPreviewPlatform.shared.requestRokuAccountProof(),
              text.utf8.count <= 4096 else { throw ConnectLANRokuHTTP.Failure.unavailable }
        let response = try JSONDecoder().decode(ConnectLANRokuHTTP.RokuProofResponse.self, from: Data(text.utf8))
        guard response.mode == "roku-lan-account-v1", (1...2).contains(response.keys.count) else {
            throw ConnectLANRokuHTTP.Failure.invalidRequest
        }
        return response.keys
    }

    private func accountCredential() async throws -> (String, P256.Signing.PublicKey) {
        guard let text = Bundle.main.object(forInfoDictionaryKey: "RoosterAccountDeviceIssuerSPKI") as? String,
              let der = ConnectLANAccountCredential.decode(Substring(text)), let issuer = try? P256.Signing.PublicKey(derRepresentation: der) else {
            throw ConnectLANClient.Failure.disconnected
        }
        let point = accountDeviceKey.publicKey.x963Representation
        let x = ConnectLANTransport.base64URL(point[1..<33])
        let y = ConnectLANTransport.base64URL(point[33..<65])
        guard let credential = try await ConnectLanPreviewPlatform.shared.requestDeviceCredential(x: x, y: y) else {
            throw ConnectLANClient.Failure.disconnected
        }
        return (credential, issuer)
    }

    private func connectAccount(to endpoint: ConnectLANDiscovery.Address) async throws -> ConnectLANClient {
        let (credential, issuer) = try await accountCredential()
        return try await connectAccount(to: endpoint, credential: credential, issuer: issuer)
    }

    private func connectAccount(
        to endpoint: ConnectLANDiscovery.Address, credential: String, issuer: P256.Signing.PublicKey
    ) async throws -> ConnectLANClient {
        guard let pin = endpoint.candidatePin else { throw ConnectLANClient.Failure.disconnected }
        let client = try ConnectLANClient(host: endpoint.host, port: endpoint.port, pin: pin)
        do {
            try await client.authenticateAccount(credential: credential, deviceKey: accountDeviceKey, issuerKey: issuer)
            return client
        } catch {
            client.close()
            throw error
        }
    }

    private func connectReceiver() async throws -> RemoteConnection {
        if let roku, roku.isConnected { return .roku(roku) }
        if let accountReceiver {
            guard let owner = accountReceiverOwner, ConnectLanPreviewPlatform.shared.signedInAccountId() == owner else {
                throw ConnectLANClient.Failure.disconnected
            }
            if accountReceiver.transport == "roku-https-poll" {
                let account = accountReceiver.supportsRokuAccount ? nil : (try await accountCredential())
                let keys = accountReceiver.supportsRokuAccount ? (try await rokuProofKeys()) : []
                try await selectAccountReceiver(accountReceiver, account: account, rokuKeys: keys, accountId: owner)
                guard let roku else { throw ConnectLANClient.Failure.disconnected }
                return .roku(roku)
            }
            return .tv(try await connectAccount(to: accountReceiver))
        }
        if let pairing { return .tv(try await reconnect(to: pairing)) }
        throw ConnectLANClient.Failure.disconnected
    }

    private func reconnect(to pairing: Pairing, rediscover: Bool = true) async throws -> ConnectLANClient {
        func authenticate(host: String, port: UInt16) async throws -> ConnectLANClient {
            let client = try ConnectLANClient(host: host, port: port, pin: pairing.pin)
            do {
                let auth = try await client.exchange(type: "authenticate", body: [
                    "controllerId": pairing.id, "token": pairing.token
                ], timeoutSeconds: 2)
                guard auth["controllerId"] as? String == pairing.id else {
                    throw ConnectLANClient.Failure.invalidFrame
                }
                return client
            } catch {
                client.close()
                throw error
            }
        }

        if let client = try? await authenticate(host: pairing.host, port: pairing.port) { return client }
        guard rediscover else { throw ConnectLANClient.Failure.disconnected }
        try Task.checkCancellation()
        for endpoint in try await ConnectLANDiscovery().discover() {
            if endpoint.host == pairing.host && endpoint.port == pairing.port { continue }
            if let client = try? await authenticate(host: endpoint.host, port: endpoint.port) {
                let updated = Pairing(host: endpoint.host, port: endpoint.port, pin: pairing.pin,
                                      id: pairing.id, token: pairing.token)
                try? Self.savePairing(updated)
                self.pairing = updated
                return client
            }
            try Task.checkCancellation()
        }
        throw ConnectLANClient.Failure.disconnected
    }

    private enum RemoteCommand {
        case toggle
        case seek(Int64)
        case stop
    }

    private func check(_ command: RemoteCommand? = nil) async {
        guard hasReceiver, !busy else { return }
        busy = true
        defer { busy = false }
        do {
            let client = try await connectReceiver()
            defer { client.close() }
            let state = try await client.exchange(type: "state", body: [:])
            if let current = state["current"] as? [String: Any], let playback = current["state"] as? String {
                guard let command, let sessionId = current["sessionId"] as? String,
                      let itemId = current["itemId"] as? String,
                      playback == "playing" || playback == "paused" else {
                    report("TV playback is \(playback).")
                    return
                }
                var body: [String: Any] = ["sessionId": sessionId, "itemId": itemId]
                let type: String
                let confirmation: String
                switch command {
                case .toggle:
                    type = "setPaused"
                    body["paused"] = playback == "playing"
                    confirmation = playback == "playing" ? "Pause sent to the TV." : "Resume sent to the TV."
                case .seek(let offset):
                    guard current["live"] as? Bool != true,
                          let position = current["positionMs"] as? Int64, position >= 0,
                          let duration = current["durationMs"] as? Int64, duration > 0 else {
                        report("This TV stream cannot be seeked.")
                        return
                    }
                    let boundedPosition = min(position, duration)
                    type = "seekTo"
                    body["positionMs"] = offset < 0
                        ? max(0, boundedPosition + offset)
                        : boundedPosition + min(offset, duration - boundedPosition)
                    confirmation = "Seek sent to the TV."
                case .stop:
                    type = "stop"
                    confirmation = "Stop sent to the TV."
                }
                let result = try await client.exchange(type: type, body: body)
                report(result["status"] as? String == "applied" ? confirmation : "The TV declined the playback command.")
            } else {
                report("TV connected. No local playback is active.")
            }
        } catch {
            report("The paired TV is unavailable on this network.")
        }
    }

    private func handoff(autoplay: Bool = false) async {
        guard hasReceiver, !busy else { return }
        let playback = ConnectPlaybackBridge.shared.snapshot()
        guard let content = playback.content, let source = ConnectPlaybackBridge.shared.mediaSource(),
              source.headers.isEmpty else {
            report("This stream is unavailable for local handoff.")
            return
        }
        let type: String
        switch content.kind {
        case "movie": type = "movie"
        case "episode": type = "series"
        case "live": type = "live"
        default: report("This item cannot be handed off locally yet."); return
        }
        guard let contentId = type == "live" ? content.stationId : content.catalogId else {
            report("The stream is missing its playback identity.")
            return
        }
        autoplaySession = nil
        busy = true
        defer { busy = false }
        do {
            let client = try await connectReceiver()
            defer { client.close() }
            var body: [String: Any] = [
                "title": playback.title ?? "RoosterTV", "contentType": type, "contentId": contentId,
                "streamUrl": source.url, "positionMs": type == "live" ? Int64(0) : max(0, playback.positionMs)
            ]
            body["videoId"] = content.videoId
            body["season"] = content.season?.intValue
            body["episode"] = content.episode?.intValue
            let opened = try await client.exchange(type: "openItem", body: body)
            guard opened["status"] as? String == "opening", let session = opened["sessionId"] as? String,
                  let item = opened["itemId"] as? String else { throw ConnectLANClient.Failure.invalidFrame }
            for _ in 0..<40 {
                try await Task.sleep(for: .milliseconds(250))
                let state = try await client.exchange(type: "state", body: [:])
                guard let current = state["current"] as? [String: Any],
                      current["sessionId"] as? String == session, current["itemId"] as? String == item
                else { continue }
                if current["firstFrame"] as? Bool == true {
                    if ConnectPlaybackBridge.shared.snapshot().content == content {
                        ConnectRuntime.shared.finishCastTransfer(url: source.url.trimmingCharacters(in: .whitespacesAndNewlines))
                    }
                    if autoplay, type == "series" {
                        let reply = try? await client.exchange(type: "armNext", body: ["sessionId": session, "itemId": item])
                        if reply?["status"] as? String == "applied" {
                            autoplaySession = session
                            report("The TV confirmed playback and autoplay.")
                            return
                        }
                        report("The TV confirmed playback. Autoplay is unavailable for this handoff.")
                    } else {
                        report("The TV confirmed playback.")
                    }
                    return
                }
                if current["state"] as? String == "error" { break }
            }
            report("The TV did not confirm playback.")
        } catch {
            report("The TV could not confirm this local handoff.")
        }
    }

    private func report(_ message: String) {
        let alert = UIAlertController(title: "RoosterTV Connect", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default))
        presenter()?.present(alert, animated: true)
    }

    private func presenter() -> UIViewController? {
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive && $0.keyWindow != nil }),
            var controller = scene.keyWindow?.rootViewController
        else { return nil }
        while let presented = controller.presentedViewController, !presented.isBeingDismissed {
            controller = presented
        }
        return controller
    }
}
