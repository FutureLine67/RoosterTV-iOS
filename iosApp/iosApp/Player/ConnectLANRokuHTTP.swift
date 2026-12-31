import CryptoKit
import Darwin
import Foundation
import Network
import Security

/// Serves the existing Roku pair/poll/reply protocol over local HTTPS.
@MainActor
final class ConnectLANRokuHTTP {
    enum Failure: Error {
        case unavailable, invalidRequest, busy, timeout
    }

    private struct Pending {
        let sequence: Int
        let command: [String: Any]
        var delivered = false
        var result: [String: Any]?
    }

    private let queue = DispatchQueue(label: "app.roostertv.connect.roku-http")
    private let listener: NWListener
    private var pairingSecret: Data?
    private let pairingExpiry: Date
    private var clientID: String?
    private var clientToken: Data?
    private var lastSeen: Date?
    private var sequence = 0
    private var pending: Pending?
    private var connections: [ObjectIdentifier: NWConnection] = [:]

    private let guestRequest: Data?
    private let ticket: String
    private let clientNonce: String
    private var verifyAccountPair: (([String: Any]) -> Bool)?
    private let accountIsCurrent: (() -> Bool)?

    struct RokuProofKey: Decodable {
        let epoch: Int
        let expiresAt: Int
        let key: String
    }

    struct RokuProofResponse: Decodable {
        let mode: String
        let keys: [RokuProofKey]
    }

    init(address: IPv4Address, identity: SecIdentity, code: String? = nil, accountIsCurrent: (() -> Bool)? = nil) throws {
        self.accountIsCurrent = accountIsCurrent
        let host = address.debugDescription
        guard ConnectLANTransport.isLocalIPv4(host),
              let tlsIdentity = sec_identity_create(identity) else { throw Failure.unavailable }
        var certificate: SecCertificate?
        guard SecIdentityCopyCertificate(identity, &certificate) == errSecSuccess,
              let certificate else { throw Failure.unavailable }

        let nonce = ConnectLANTransport.base64URL(try Self.random())
        let pem = "-----BEGIN CERTIFICATE-----\n" +
            (SecCertificateCopyData(certificate) as Data).base64EncodedString(options: .lineLength64Characters) +
            "\n-----END CERTIFICATE-----\n"
        let offer = try JSONSerialization.data(withJSONObject: [
            "v": 1, "host": host, "port": 47653, "nonce": nonce, "certificate": pem
        ]).base64EncodedString()
        ticket = offer
        clientNonce = nonce
        let guest = try code.map { try Self.guestOffer(code: $0, ticket: offer) }
        guestRequest = guest?.0
        pairingSecret = guest?.1
        pairingExpiry = Date().addingTimeInterval(120)

        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, tlsIdentity)
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        let parameters = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        parameters.prohibitedInterfaceTypes = [.cellular, .loopback, .other]
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(address), port: NWEndpoint.Port(integerLiteral: 47653))
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self else { connection.cancel(); return }
                self.accept(connection)
            }
        }
        listener.start(queue: queue)
    }

    private static func guestOffer(code: String, ticket: String) throws -> (Data, Data) {
        let text = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.uppercased().hasPrefix("RR1-") else { throw Failure.invalidRequest }
        let hex = text.dropFirst(4).filter { !$0.isWhitespace && $0 != "-" }.lowercased()
        guard hex.range(of: "^[a-f0-9]{12}4[a-f0-9]{3}[89ab][a-f0-9]{15}$", options: .regularExpression) != nil else {
            throw Failure.invalidRequest
        }
        var keyBytes = Data()
        var index = hex.startIndex
        while index < hex.endIndex {
            let end = hex.index(index, offsetBy: 2)
            guard let byte = UInt8(hex[index..<end], radix: 16) else { throw Failure.invalidRequest }
            keyBytes.append(byte)
            index = end
        }
        let key = SymmetricKey(data: keyBytes)
        func mac(_ domain: String) -> Data {
            Data(HMAC<SHA256>.authenticationCode(for: Data("\(domain).\(ticket)".utf8), using: key))
        }
        let proof = mac("roostertv-roku-guest-v1").map { String(format: "%02x", $0) }.joined()
        let body = try JSONSerialization.data(withJSONObject: ["ticket": ticket, "proof": proof])
        return (body, Data(SHA256.hash(data: mac("roostertv-roku-poll-v1"))))
    }

    func pair(with host: String, port: UInt16) async throws {
        guard let guestRequest else { throw Failure.invalidRequest }
        _ = try await Self.request(host: host, port: port, path: "guest", body: guestRequest)
        try await waitForPairing()
    }

    static func identify(host: String) async throws -> ConnectLANDiscovery.Address {
        let reply = try await request(host: host, port: 47654, path: "identity")
        guard reply["v"] as? Int == 1, reply["transport"] as? String == "roku-https-poll",
              let name = reply["name"] as? String, !name.isEmpty, name.utf8.count <= 80,
              name.rangeOfCharacter(from: .controlCharacters) == nil else { throw Failure.invalidRequest }
        let account = reply["account"] as? String
        return ConnectLANDiscovery.Address(name: name, host: host, port: 47654, candidatePin: nil,
                                           transport: "roku-https-poll", supportsReverseAccount: account == "reverse-v1",
                                           supportsRokuAccount: account == "roku-proof-v1")
    }

    private static func request(host: String, port: UInt16, path: String, body: Data? = nil) async throws -> [String: Any] {
        guard ConnectLANTransport.isLocalIPv4(host), let address = IPv4Address(host), port == 47654 else {
            throw Failure.invalidRequest
        }
        let parameters = NWParameters.tcp
        parameters.prohibitedInterfaceTypes = [.cellular, .loopback, .other]
        let connection = NWConnection(host: .ipv4(address), port: NWEndpoint.Port(integerLiteral: 47654), using: parameters)
        connection.start(queue: .global(qos: .userInitiated))
        let expire = Task {
            do { try await Task.sleep(for: .seconds(5)); connection.cancel() } catch {}
        }
        do {
            defer { expire.cancel(); connection.cancel() }
            let method = body == nil ? "GET" : "POST"
            let header = "\(method) /lan-connect/\(path) HTTP/1.1\r\nHost: \(host):47654\r\nContent-Type: application/json\r\nContent-Length: \(body?.count ?? 0)\r\nConnection: close\r\n\r\n"
            try await Self.send(Data(header.utf8) + (body ?? Data()), to: connection)
            var response = Data()
            let marker = Data([13, 10, 13, 10])
            while response.range(of: marker) == nil {
                guard response.count < 2048 else { throw Failure.invalidRequest }
                response.append(try await Self.receive(connection, maximum: 2048 - response.count))
            }
            guard response.starts(with: Data("HTTP/1.1 200 ".utf8)), let end = response.range(of: marker) else {
                throw Failure.invalidRequest
            }
            if path == "guest" { return [:] }
            let headers = String(decoding: response[..<end.lowerBound], as: UTF8.self)
            guard let lengthHeader = headers.components(separatedBy: "\r\n").first(where: {
                $0.lowercased().hasPrefix("content-length:")
            }), let length = Int(String(lengthHeader.dropFirst(15)).trimmingCharacters(in: .whitespaces)),
                  (1...4096).contains(length) else { throw Failure.invalidRequest }
            var payload = Data(response[end.upperBound...])
            while payload.count < length {
                payload.append(try await Self.receive(connection, maximum: length - payload.count))
            }
            guard payload.count == length, let object = try JSONSerialization.jsonObject(with: payload) as? [String: Any] else {
                throw Failure.invalidRequest
            }
            return object
        }
    }

    private func waitForPairing() async throws {
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(10))
        while !isConnected {
            guard clock.now < deadline else { throw Failure.timeout }
            try await Task.sleep(for: .milliseconds(150))
        }
    }

    static func probeAccount(
        host: String, port: UInt16, credential: String, key: P256.Signing.PrivateKey, issuer: P256.Signing.PublicKey
    ) async throws {
        let exchange = try await accountOffer(host: host, port: port, credential: credential, key: key,
                                              issuer: issuer, clientNonce: ConnectLANTransport.base64URL(try random()))
        let reply = try await request(host: host, port: port, path: "account-probe", body: exchange.body)
        guard exchange.verify(reply) else { throw Failure.invalidRequest }
    }

    func pairAccount(
        host: String, port: UInt16, credential: String, key: P256.Signing.PrivateKey, issuer: P256.Signing.PublicKey
    ) async throws {
        guard guestRequest == nil else { throw Failure.invalidRequest }
        let exchange = try await Self.accountOffer(host: host, port: port, credential: credential, key: key,
                                                   issuer: issuer, clientNonce: clientNonce, ticket: ticket)
        verifyAccountPair = exchange.verify
        defer { verifyAccountPair = nil }
        _ = try await Self.request(host: host, port: port, path: "account-open", body: exchange.body)
        try await waitForPairing()
    }

    static func probeRokuAccount(host: String, port: UInt16, keys: [RokuProofKey]) async throws {
        let nonce = ConnectLANTransport.base64URL(try random())
        let exchange = try await rokuAccountOffer(host: host, port: port, keys: keys, clientNonce: nonce)
        let response = try await request(host: host, port: port, path: "roku-account-probe", body: exchange.body)
        guard let text = response["proof"] as? String,
              let supplied = Self.hexBytes(text),
              zip(supplied, exchange.receiverProof).reduce(UInt8(0), { $0 | ($1.0 ^ $1.1) }) == 0 else {
            throw Failure.invalidRequest
        }
    }

    func pairRokuAccount(host: String, port: UInt16, keys: [RokuProofKey]) async throws {
        guard guestRequest == nil else { throw Failure.invalidRequest }
        let exchange = try await Self.rokuAccountOffer(host: host, port: port, keys: keys,
                                                       clientNonce: clientNonce, ticket: ticket)
        pairingSecret = Data(SHA256.hash(data: exchange.pairProof))
        _ = try await Self.request(host: host, port: port, path: "roku-account-open", body: exchange.body)
        try await waitForPairing()
    }

    private static func rokuAccountOffer(
        host: String, port: UInt16, keys: [RokuProofKey], clientNonce: String, ticket: String = ""
    ) async throws -> (body: Data, receiverProof: Data, pairProof: Data) {
        let challenge = try await request(host: host, port: port, path: "roku-account-challenge")
        guard let nonce = challenge["nonce"] as? String,
              nonce.range(of: "^[a-f0-9]{12}4[a-f0-9]{3}[89ab][a-f0-9]{15}$", options: .regularExpression) != nil,
              let epoch = challenge["epoch"] as? Int,
              let entry = keys.first(where: { $0.epoch == epoch && $0.expiresAt > Int(Date().timeIntervalSince1970) }),
              let bytes = decodeToken(entry.key) else { throw Failure.invalidRequest }
        let key = SymmetricKey(data: bytes)
        func mac(_ role: String) -> Data {
            let text = "roku-lan-account-v1.\(role).\(host).\(epoch).\(nonce).\(clientNonce).\(ticket)"
            return Data(HMAC<SHA256>.authenticationCode(for: Data(text.utf8), using: key))
        }
        let proof = mac("controller").map { String(format: "%02x", $0) }.joined()
        let body = try JSONSerialization.data(withJSONObject: [
            "epoch": epoch, "nonce": nonce, "clientNonce": clientNonce, "proof": proof, "ticket": ticket
        ])
        return (body, mac("receiver"), mac("pair"))
    }

    private static func hexBytes(_ text: String) -> Data? {
        guard text.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil else { return nil }
        var bytes = Data()
        var cursor = text.startIndex
        while cursor < text.endIndex {
            let end = text.index(cursor, offsetBy: 2)
            guard let value = UInt8(text[cursor..<end], radix: 16) else { return nil }
            bytes.append(value)
            cursor = end
        }
        return bytes
    }

    private static func accountOffer(
        host: String, port: UInt16, credential: String, key: P256.Signing.PrivateKey,
        issuer: P256.Signing.PublicKey, clientNonce: String, ticket: String? = nil
    ) async throws -> (body: Data, verify: ([String: Any]) -> Bool) {
        let local = try ConnectLANAccountCredential(credential, signedBy: issuer)
        let challenge = try await request(host: host, port: port, path: "account-challenge")
        guard let nonce = challenge["nonce"] as? String, decodeToken(nonce) != nil else {
            throw Failure.invalidRequest
        }
        func transcript(role: String, token: String) -> Data {
            func digest(_ value: String) -> String {
                ConnectLANTransport.base64URL(Data(SHA256.hash(data: Data(value.utf8))))
            }
            var fields = ["roostertv-reverse-account-v1", role, host, nonce, clientNonce, digest(token)]
            if let ticket { fields.append(digest(ticket)) }
            return Data(fields.joined(separator: ".").utf8)
        }
        let proof = try key.signature(for: transcript(role: "controller", token: credential))
        var payload: [String: Any] = [
            "nonce": nonce, "clientNonce": clientNonce, "credential": credential,
            "proof": ConnectLANTransport.base64URL(proof.derRepresentation)
        ]
        if let ticket { payload["ticket"] = ticket }
        return (try JSONSerialization.data(withJSONObject: payload), { reply in
            guard let token = reply["credential"] as? String,
                  let remote = try? ConnectLANAccountCredential(token, signedBy: issuer), remote.subject == local.subject,
                  let text = reply["proof"] as? String, text.utf8.count <= 100,
                  let der = ConnectLANAccountCredential.decode(Substring(text)),
                  let signature = try? P256.Signing.ECDSASignature(derRepresentation: der) else { return false }
            return remote.deviceKey.isValidSignature(signature, for: transcript(role: "receiver", token: token))
        })
    }

    var isConnected: Bool {
        accountIsCurrent?() != false && (lastSeen.map { Date().timeIntervalSince($0) < 15 } ?? false)
    }

    func stop() {
        listener.cancel()
        connections.values.forEach { $0.cancel() }
        connections.removeAll()
        clientID = nil
        clientToken = nil
        lastSeen = nil
        pending = nil
    }

    func exchange(type: String, body: [String: Any], timeout: Duration = .seconds(10)) async throws -> [String: Any] {
        guard isConnected else { throw Failure.unavailable }
        guard pending == nil else { throw Failure.busy }
        sequence += 1
        let request = sequence
        let command: [String: Any] = ["type": type, "body": body]
        guard (try JSONSerialization.data(withJSONObject: command)).count <= 12_000 else {
            throw Failure.invalidRequest
        }
        pending = Pending(sequence: request, command: command)
        defer { if pending?.sequence == request { pending = nil } }

        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: timeout)
        while clock.now < deadline {
            guard pending?.sequence == request, isConnected else { throw Failure.unavailable }
            if let result = pending?.result { return result }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw Failure.timeout
    }

    private func accept(_ peer: NWConnection) {
        guard connections.count < 4,
              case let .hostPort(.ipv4(remote), _) = peer.endpoint,
              ConnectLANTransport.isLocalIPv4(remote.debugDescription) else { peer.cancel(); return }
        let key = ObjectIdentifier(peer)
        connections[key] = peer
        peer.start(queue: queue)
        Task {
            let timeout = Task {
                do { try await Task.sleep(for: .seconds(5)); peer.cancel() } catch {}
            }
            defer {
                timeout.cancel()
                peer.cancel()
                connections.removeValue(forKey: key)
            }
            do {
                let (path, body) = try await Self.readRequest(peer)
                let response = handle(path, body)
                try await Self.sendResponse(response, to: peer)
            } catch {
                // A truncated or oversized request never reaches the pairing state.
            }
        }
    }

    private func handle(_ path: String, _ body: [String: Any]) -> [String: Any]? {
        guard accountIsCurrent?() != false else { return nil }
        if path == "/lan-connect/pair" || path == "/lan-connect/pair-account" {
            guard clientID == nil, Date() < pairingExpiry,
                  let token = try? Self.random() else { return nil }
            if path == "/lan-connect/pair-account" {
                guard verifyAccountPair?(body) == true else { return nil }
            } else {
                guard let pairingSecret, let text = body["secret"] as? String,
                      let secret = Self.decodeToken(text), Self.matches(secret, digest: pairingSecret) else { return nil }
            }
            let id = UUID().uuidString
            clientID = id
            clientToken = Data(SHA256.hash(data: token))
            lastSeen = Date()
            return ["controllerId": id, "token": ConnectLANTransport.base64URL(token)]
        }

        guard let clientID, let clientToken, body["controllerId"] as? String == clientID,
              let text = body["token"] as? String, let token = Self.decodeToken(text),
              Self.matches(token, digest: clientToken) else { return nil }
        switch path {
        case "/lan-connect/poll":
            lastSeen = Date()
            guard let command = pending, !command.delivered else { return ["command": NSNull()] }
            pending?.delivered = true
            return ["command": command.command, "seq": command.sequence]
        case "/lan-connect/reply":
            guard let command = pending, command.delivered, command.result == nil,
                  let sequence = body["seq"] as? Int, sequence == command.sequence,
                  let result = body["result"] as? [String: Any] else { return nil }
            lastSeen = Date()
            pending?.result = result
            return ["ok": true]
        default:
            return nil
        }
    }

    private static func random() throws -> Data {
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            throw Failure.unavailable
        }
        return Data(bytes)
    }

    private static func decodeToken(_ text: String) -> Data? {
        guard text.utf8.count == 43,
              let bytes = ConnectLANAccountCredential.decode(Substring(text)), bytes.count == 32 else { return nil }
        return bytes
    }

    private static func matches(_ input: Data, digest: Data) -> Bool {
        let actual = SHA256.hash(data: input)
        return zip(actual, digest).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }

    private static func readRequest(_ peer: NWConnection) async throws -> (String, [String: Any]) {
        let delimiter = Data([13, 10, 13, 10])
        var buffer = Data()
        while buffer.range(of: delimiter) == nil {
            guard buffer.count < 4096 else { throw Failure.invalidRequest }
            buffer.append(try await receive(peer, maximum: 4096 - buffer.count))
        }
        guard let headerEnd = buffer.range(of: delimiter),
              let text = String(data: buffer[..<headerEnd.lowerBound], encoding: .ascii) else {
            throw Failure.invalidRequest
        }
        let lines = text.components(separatedBy: "\r\n")
        let request = lines[0].split(separator: " ", omittingEmptySubsequences: false)
        guard request.count == 3, request[0] == "POST",
              request[2] == "HTTP/1.1" || request[2] == "HTTP/1.0" else { throw Failure.invalidRequest }
        let path = String(request[1])
        guard ["/lan-connect/pair", "/lan-connect/pair-account", "/lan-connect/poll", "/lan-connect/reply"].contains(path) else {
            throw Failure.invalidRequest
        }
        var length: Int?
        for line in lines.dropFirst() {
            let header = line.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
            guard header.count == 2 else { throw Failure.invalidRequest }
            let name = header[0].lowercased()
            if name == "transfer-encoding" { throw Failure.invalidRequest }
            if name == "content-length" {
                let value = header[1].trimmingCharacters(in: .whitespaces)
                guard length == nil, let count = Int(value), (1...16_384).contains(count) else {
                    throw Failure.invalidRequest
                }
                length = count
            }
        }
        guard let length else { throw Failure.invalidRequest }
        var bytes = Data(buffer[headerEnd.upperBound...])
        while bytes.count < length { bytes.append(try await receive(peer, maximum: length - bytes.count)) }
        guard bytes.count == length,
              let object = try JSONSerialization.jsonObject(with: bytes) as? [String: Any] else {
            throw Failure.invalidRequest
        }
        return (path, object)
    }

    private static func receive(_ peer: NWConnection, maximum: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { continuation in
            peer.receive(minimumIncompleteLength: 1, maximumLength: maximum) { bytes, _, _, error in
                if let error { continuation.resume(throwing: error) }
                else if let bytes, !bytes.isEmpty { continuation.resume(returning: bytes) }
                else { continuation.resume(throwing: Failure.invalidRequest) }
            }
        }
    }

    private static func sendResponse(_ response: [String: Any]?, to peer: NWConnection) async throws {
        let payload = try JSONSerialization.data(withJSONObject: response ?? ["ok": false])
        let status = response == nil ? "403 Forbidden" : "200 OK"
        let header = "HTTP/1.1 \(status)\r\nContent-Type: application/json\r\nContent-Length: \(payload.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        try await send(Data(header.utf8) + payload, to: peer)
    }

    private static func send(_ data: Data, to peer: NWConnection) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            peer.send(content: data, completion: .contentProcessed { error in
                if let error { continuation.resume(throwing: error) }
                else { continuation.resume() }
            })
        }
    }
}

extension ConnectLANRokuHTTP {
    static func wifiAddress() -> IPv4Address? {
        var interfaces: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&interfaces) == 0, let interfaces else { return nil }
        defer { freeifaddrs(interfaces) }
        for entry in Swift.sequence(first: interfaces, next: { $0.pointee.ifa_next }) {
            let item = entry.pointee
            guard String(cString: item.ifa_name) == "en0", let address = item.ifa_addr,
                  Int32(address.pointee.sa_family) == AF_INET else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count),
                              nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let text = String(cString: host)
            if ConnectLANTransport.isLocalIPv4(text) { return IPv4Address(text) }
        }
        return nil
    }
}

enum ConnectLANRokuIdentity {
    enum Failure: Error { case keychain(OSStatus), certificate }

    private static let tag = "app.roostertv.connect.roku.identity.v1"
    private static let name = "RoosterTV Roku Connect"
    private static let spkiAlgorithm: [UInt8] = [
        0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07
    ]

    static func load(address: IPv4Address) throws -> SecIdentity {
        let addressData = address.rawValue
        let keyTag = Data(tag.utf8) + addressData
        let privateKey = try key(tag: keyTag)
        guard let publicKey = SecKeyCopyPublicKey(privateKey),
              let point = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
              point.count == 65, point.first == 4
        else { throw Failure.certificate }
        let spki = der(0x30, Data(spkiAlgorithm) + der(0x03, Data([0]) + point))
        var raw: CFTypeRef?
        let query: [String: Any] = [
            kSecClass as String: kSecClassIdentity,
            kSecMatchLimit as String: kSecMatchLimitAll,
            kSecReturnRef as String: true
        ]
        let status = SecItemCopyMatching(query as CFDictionary, &raw)
        if status != errSecSuccess && status != errSecItemNotFound { throw Failure.keychain(status) }
        if let identity = matchingIdentity(raw, point: point) { return identity }

        let certificate = try makeCertificate(privateKey, spki: spki, address: addressData)
        let stored = SecItemAdd([
            kSecClass as String: kSecClassCertificate,
            kSecValueRef as String: certificate,
            kSecAttrLabel as String: name
        ] as CFDictionary, nil)
        if stored != errSecSuccess && stored != errSecDuplicateItem { throw Failure.keychain(stored) }
        raw = nil
        let lookup = SecItemCopyMatching(query as CFDictionary, &raw)
        guard lookup == errSecSuccess else { throw Failure.keychain(lookup) }
        guard let identity = matchingIdentity(raw, point: point) else { throw Failure.certificate }
        return identity
    }

    private static func matchingIdentity(_ raw: CFTypeRef?, point: Data) -> SecIdentity? {
        (raw as? [SecIdentity])?.first { identity in
            var cert: SecCertificate?
            guard SecIdentityCopyCertificate(identity, &cert) == errSecSuccess,
                  let cert, let key = SecCertificateCopyKey(cert),
                  let candidate = SecKeyCopyExternalRepresentation(key, nil) as Data?
            else { return false }
            return candidate == point
        }
    }

    private static func key(tag: Data) throws -> SecKey {
        let query: [String: Any] = [
            kSecClass as String: kSecClassKey,
            kSecAttrApplicationTag as String: tag,
            kSecAttrKeyClass as String: kSecAttrKeyClassPrivate,
            kSecReturnRef as String: true
        ]
        var existing: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &existing)
        if status == errSecSuccess, let existing { return existing as! SecKey }
        guard status == errSecItemNotFound else { throw Failure.keychain(status) }
        var error: Unmanaged<CFError>?
        guard let key = SecKeyCreateRandomKey([
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256,
            kSecPrivateKeyAttrs as String: [
                kSecAttrIsPermanent as String: true,
                kSecAttrApplicationTag as String: tag,
                kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            ]
        ] as CFDictionary, &error) else {
            if let error { throw error.takeRetainedValue() }
            throw Failure.certificate
        }
        return key
    }

    private static func makeCertificate(_ key: SecKey, spki: Data, address: Data) throws -> SecCertificate {
        let signatureAlgorithm = Data([0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02])
        let commonName = der(0x30, der(0x31, der(0x30, Data([0x06, 0x03, 0x55, 0x04, 0x03]) + der(0x0c, Data(name.utf8)))))
        let now = Date()
        var serial = UUID().uuid
        let serialBytes = withUnsafeBytes(of: &serial) { Data([1]) + Data($0) }
        let validity = der(0x30, certificateDate(now.addingTimeInterval(-86_400)) +
            certificateDate(now.addingTimeInterval(365 * 86_400)))
        let san = der(0x30, Data([0x06, 0x03, 0x55, 0x1d, 0x11]) +
            der(0x04, der(0x30, der(0x87, address))))
        let tbs = der(0x30, Data([0xa0, 0x03, 0x02, 0x01, 0x02]) + der(0x02, serialBytes) +
            signatureAlgorithm + commonName + validity + commonName + spki + der(0xa3, der(0x30, san)))
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(key, .ecdsaSignatureMessageX962SHA256, tbs as CFData, &error) as Data?
        else {
            if let error { throw error.takeRetainedValue() }
            throw Failure.certificate
        }
        guard let cert = SecCertificateCreateWithData(nil,
            der(0x30, tbs + signatureAlgorithm + der(0x03, Data([0]) + signature)) as CFData)
        else { throw Failure.certificate }
        return cert
    }

    private static func certificateDate(_ value: Date) -> Data {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = TimeZone(secondsFromGMT: 0)
        format.dateFormat = "yyyyMMddHHmmss'Z'"
        return der(0x18, Data(format.string(from: value).utf8))
    }

    private static func der(_ tag: UInt8, _ body: Data) -> Data {
        var length = body.count
        if length < 128 { return Data([tag, UInt8(length)]) + body }
        var bytes: [UInt8] = []
        while length > 0 {
            bytes.insert(UInt8(length & 0xff), at: 0)
            length >>= 8
        }
        return Data([tag, 0x80 | UInt8(bytes.count)] + bytes) + body
    }
}
