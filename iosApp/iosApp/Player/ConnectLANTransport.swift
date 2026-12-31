import CryptoKit
import Darwin
import Foundation
import Network
import Security

/// Opens a pinned TLS connection to a receiver on the current local network.
enum ConnectLANTransport {
    enum Failure: Error {
        case invalidEndpoint
        case invalidPin
    }

    static func base64URL(_ bytes: Data) -> String {
        bytes.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    static func publicKeyPin(for point: Data) -> String {
        // Security returns an X9.63 point. The receiver advertises a hash of its P-256 SPKI.
        let header = Data([
            0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
            0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00
        ])
        return base64URL(Data(SHA256.hash(data: header + point)))
    }

    static func isLocalIPv4(_ host: String) -> Bool {
        let octets = host.split(separator: ".", omittingEmptySubsequences: false)
        let bytes = octets.compactMap { UInt8($0) }
        guard octets.count == 4, bytes.count == 4 else { return false }
        return bytes[0] == 10 || (bytes[0] == 192 && bytes[1] == 168) ||
            (bytes[0] == 172 && (16...31).contains(bytes[1])) ||
            (bytes[0] == 169 && bytes[1] == 254)
    }

    static func connection(host: String, port: UInt16, publicKeyPin: String) throws -> NWConnection {
        guard isLocalIPv4(host), let address = IPv4Address(host),
              port != 0, let endpointPort = NWEndpoint.Port(rawValue: port)
        else { throw Failure.invalidEndpoint }

        let base64 = publicKeyPin.replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        guard base64.count == 43, let pin = Data(base64Encoded: base64 + "="), pin.count == 32
        else { throw Failure.invalidPin }

        let tls = NWProtocolTLS.Options()
        let options = tls.securityProtocolOptions
        sec_protocol_options_set_min_tls_protocol_version(options, .TLSv13)
        sec_protocol_options_set_max_tls_protocol_version(options, .TLSv13)
        sec_protocol_options_set_verify_block(options, { _, trust, complete in
            let trust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let key = SecTrustCopyKey(trust),
                  let bytes = SecKeyCopyExternalRepresentation(key, nil) as Data?,
                  bytes.count == 65, bytes.first == 0x04
            else { complete(false); return }
            complete(ConnectLANTransport.publicKeyPin(for: bytes) == ConnectLANTransport.base64URL(pin))
        }, DispatchQueue(label: "app.roostertv.connect.lan.verify"))
        let parameters = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        parameters.prohibitedInterfaceTypes = [.cellular, .loopback]
        return NWConnection(host: .ipv4(address), port: endpointPort, using: parameters)
    }
}

@MainActor
final class ConnectLANDiscovery: NSObject, @preconcurrency NetServiceBrowserDelegate, @preconcurrency NetServiceDelegate {
    struct Address: Hashable {
        let name: String
        let host: String
        let port: UInt16
        let candidatePin: String?
        let transport: String?
        let supportsReverseAccount: Bool
        let supportsRokuAccount: Bool
    }

    private let browser = NetServiceBrowser()
    private var services: [NetService] = []
    private var addresses: [Address] = []

    func discover() async throws -> [Address] {
        browser.delegate = self
        browser.searchForServices(ofType: "_roostertv-connect._tcp.", inDomain: "local.")
        defer {
            browser.stop()
            services.forEach { $0.stop() }
        }
        try await Task.sleep(for: .seconds(2))
        return addresses
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard !services.contains(where: { $0.name == service.name && $0.domain == service.domain }) else { return }
        services.append(service)
        service.delegate = self
        service.resolve(withTimeout: 1.5)
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard let record = sender.txtRecordData(),
              let port = UInt16(exactly: sender.port), port != 0 else { return }
        let attributes = NetService.dictionary(fromTXTRecord: record)
        guard attributes["v"] == Data("1".utf8) else { return }
        let advertisedPin = attributes["pin"].flatMap { String(data: $0, encoding: .ascii) }
        let transport = attributes["transport"].flatMap { String(data: $0, encoding: .ascii) }
        let supportsReverseAccount = transport == "roku-https-poll" && attributes["account"] == Data("reverse-v1".utf8)
        let supportsRokuAccount = transport == "roku-https-poll" && attributes["account"] == Data("roku-proof-v1".utf8)
        let candidatePin = advertisedPin.flatMap { pin in
            ConnectLANAccountCredential.decode(Substring(pin))?.count == 32 ? pin : nil
        }

        for bytes in sender.addresses ?? [] where bytes.count >= MemoryLayout<sockaddr_in>.size {
            let address = bytes.withUnsafeBytes { $0.loadUnaligned(as: sockaddr_in.self) }
            guard Int32(address.sin_family) == AF_INET else { continue }
            let ipv4 = UInt32(bigEndian: address.sin_addr.s_addr)
            let host = "\(ipv4 >> 24).\((ipv4 >> 16) & 255).\((ipv4 >> 8) & 255).\(ipv4 & 255)"
            guard ConnectLANTransport.isLocalIPv4(host),
                  !addresses.contains(where: { $0.host == host && $0.port == port }) else { continue }
            let candidate = Address(name: sender.name, host: host, port: port, candidatePin: candidatePin,
                                    transport: transport, supportsReverseAccount: supportsReverseAccount,
                                    supportsRokuAccount: supportsRokuAccount)
            addresses.append(candidate)
            break
        }
    }
}

@MainActor
final class ConnectLANClient {
    enum Failure: Error {
        case busy
        case invalidFrame
        case disconnected
    }

    private let receiverPin: String
    private let connection: NWConnection
    private var sequence = 0
    private var exchanging = false
    private let maximumFrame = 65_536

    init(host: String, port: UInt16, pin: String) throws {
        receiverPin = pin
        connection = try ConnectLANTransport.connection(host: host, port: port, publicKeyPin: pin)
        connection.start(queue: DispatchQueue(label: "app.roostertv.connect.lan.client"))
    }

    func close() { connection.cancel() }

    func exchange(type: String, body: [String: Any], timeoutSeconds: Int? = nil) async throws -> [String: Any] {
        guard !exchanging else { throw Failure.busy }
        exchanging = true
        defer { exchanging = false }
        let request = UUID().uuidString
        let next = sequence + 1
        let payload = try JSONSerialization.data(withJSONObject: [
            "v": 1, "type": type, "seq": next, "requestId": request, "body": body
        ])
        guard payload.count <= maximumFrame else { throw Failure.invalidFrame }
        var length = UInt32(payload.count).bigEndian
        var frame = withUnsafeBytes(of: &length) { Data($0) }
        frame.append(payload)
        let connection = self.connection
        let timeout = Task {
            do {
                try await Task.sleep(for: .seconds(timeoutSeconds ?? (type == "openItem" ? 20 : 5)))
                connection.cancel()
            } catch {}
        }
        defer { timeout.cancel() }
        do {
            return try await withTaskCancellationHandler {
                try await send(frame)
                let header = try await receive(count: 4)
                let count = header.reduce(0) { ($0 << 8) | Int($1) }
                guard (1...maximumFrame).contains(count) else { throw Failure.invalidFrame }
                let reply = try await receive(count: count)
                let expectedType = type == "pair" || type == "authenticate" ? "authenticated" : "result"
                guard let object = try JSONSerialization.jsonObject(with: reply) as? [String: Any],
                      object["v"] as? Int == 1, object["seq"] as? Int == next,
                      object["requestId"] as? String == request, object["type"] as? String == expectedType,
                      let result = object["body"] as? [String: Any]
                else { throw Failure.invalidFrame }
                sequence = next
                return result
            } onCancel: {
                connection.cancel()
            }
        } catch {
            close()
            throw error
        }
    }

    func authenticateAccount(
        credential: String,
        deviceKey: P256.Signing.PrivateKey,
        issuerKey: P256.Signing.PublicKey
    ) async throws {
        do {
            let local = try ConnectLANAccountCredential(credential, signedBy: issuerKey)
            guard local.deviceKey.x963Representation == deviceKey.publicKey.x963Representation else {
                throw ConnectLANAccountCredential.Failure.invalidCredential
            }
            let (receiver, challenge) = try await accountChallenge(for: local, issuerKey: issuerKey)

            var proofInput = Data("roostertv-connect-account-v1".utf8)
            proofInput.append(challenge)
            proofInput.append(receiver.deviceKey.x963Representation)
            let proof = try deviceKey.signature(for: proofInput)
            let result = try await exchange(type: "authenticateAccount", body: [
                "credential": credential,
                "proof": ConnectLANTransport.base64URL(proof.rawRepresentation)
            ])
            guard result["accountAuthenticated"] as? Bool == true else { throw Failure.invalidFrame }
        } catch {
            close()
            throw error
        }
    }

    func accountChallenge(
        for local: ConnectLANAccountCredential,
        issuerKey: P256.Signing.PublicKey
    ) async throws -> (ConnectLANAccountCredential, Data) {
        let identity = try await exchange(type: "accountIdentity", body: [:])
        guard let remoteCredential = identity["credential"] as? String,
              let nonce = identity["nonce"] as? String,
              let challenge = ConnectLANAccountCredential.decode(Substring(nonce)),
              challenge.count == 32 else { throw Failure.invalidFrame }
        let receiver = try ConnectLANAccountCredential(remoteCredential, signedBy: issuerKey)
        guard receiver.subject == local.subject, receiver.matchesReceiverPin(receiverPin),
              local.expiry > Date() else {
            throw ConnectLANAccountCredential.Failure.invalidCredential
        }
        return (receiver, challenge)
    }

    private func send(_ frame: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            connection.send(content: frame, completion: .contentProcessed { error in
                if let error { continuation.resume(throwing: error) }
                else { continuation.resume() }
            })
        }
    }

    private func receive(count: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { continuation in
            connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
                if let error { continuation.resume(throwing: error) }
                else if let data, data.count == count { continuation.resume(returning: data) }
                else { continuation.resume(throwing: Failure.disconnected) }
            }
        }
    }
}

/// A device credential issued by the account service and verified without a network request.
struct ConnectLANAccountCredential {
    let subject: String
    let deviceKey: P256.Signing.PublicKey
    let expiry: Date

    private struct Header: Decodable {
        let alg: String
        let typ: String
    }

    private struct Claims: Decodable {
        let iss: String
        let aud: String
        let sub: String
        let iat: Int64
        let exp: Int64
        let cnf: Confirmation
    }

    private struct Confirmation: Decodable {
        let jwk: DeviceKey
    }

    private struct DeviceKey: Decodable {
        let kty: String
        let crv: String
        let x: String
        let y: String
    }

    enum Failure: Error {
        case invalidCredential
    }

    init(_ encoded: String, signedBy issuerKey: P256.Signing.PublicKey, now: Date = Date()) throws {
        guard encoded.utf8.count <= 2048 else { throw Failure.invalidCredential }
        let parts = encoded.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3,
              let headerData = Self.decode(parts[0]), let claimsData = Self.decode(parts[1]),
              let signatureData = Self.decode(parts[2]), signatureData.count == 64 else {
            throw Failure.invalidCredential
        }
        let decoder = JSONDecoder()
        let header = try decoder.decode(Header.self, from: headerData)
        let signature = try P256.Signing.ECDSASignature(rawRepresentation: signatureData)
        let signingInput = Data("\(parts[0]).\(parts[1])".utf8)
        guard header.alg == "ES256", header.typ == "roostertv-device+jwt",
              issuerKey.isValidSignature(signature, for: signingInput) else {
            throw Failure.invalidCredential
        }
        let claims = try decoder.decode(Claims.self, from: claimsData)
        let seconds = Int64(now.timeIntervalSince1970)
        guard claims.iss == "https://api.roostertv.app", claims.aud == "roostertv-local-device",
              claims.iat >= seconds - 900, claims.iat <= seconds + 30,
              claims.exp > seconds, claims.exp <= claims.iat + 900,
              let subject = Self.decode(Substring(claims.sub)), subject.count == 32 else {
            throw Failure.invalidCredential
        }
        let key = claims.cnf.jwk
        guard key.kty == "EC", key.crv == "P-256", let x = Self.decode(Substring(key.x)),
              let y = Self.decode(Substring(key.y)), x.count == 32, y.count == 32 else {
            throw Failure.invalidCredential
        }
        deviceKey = try P256.Signing.PublicKey(x963Representation: Data([0x04]) + x + y)
        self.subject = claims.sub
        expiry = Date(timeIntervalSince1970: TimeInterval(claims.exp))
    }

    /// Binds the account credential to the identity used by the pinned TLS connection.
    func matchesReceiverPin(_ advertisedPin: String) -> Bool {
        ConnectLANTransport.publicKeyPin(for: deviceKey.x963Representation) == advertisedPin
    }

    static func decode(_ encoded: Substring) -> Data? {
        guard !encoded.isEmpty, encoded.utf8.allSatisfy({
            (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
        }) else { return nil }
        let base64 = encoded.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let padded = base64 + String(repeating: "=", count: (4 - base64.count % 4) % 4)
        guard let bytes = Data(base64Encoded: padded),
              ConnectLANTransport.base64URL(bytes) == String(encoded) else { return nil }
        return bytes
    }
}
