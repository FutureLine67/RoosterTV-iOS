import CryptoKit
import Foundation
import Network
import Security

/// Opens a pinned TLS connection to a receiver on the current local network.
enum ConnectLANTransport {
    enum Failure: Error {
        case invalidEndpoint
        case invalidPin
    }

    static func connection(host: String, port: UInt16, publicKeyPin: String) throws -> NWConnection {
        let octets = host.split(separator: ".", omittingEmptySubsequences: false)
        let bytes = octets.compactMap { UInt8($0) }
        guard octets.count == 4, bytes.count == 4,
              bytes[0] == 10 || (bytes[0] == 192 && bytes[1] == 168) ||
              (bytes[0] == 172 && (16...31).contains(bytes[1])) ||
              (bytes[0] == 169 && bytes[1] == 254),
              let address = IPv4Address(host), port != 0, let endpointPort = NWEndpoint.Port(rawValue: port)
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
            // X9.63 P-256 points from Security need the SPKI header used by Android's key pin.
            let header = Data([
                0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
                0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00
            ])
            complete(Data(SHA256.hash(data: header + bytes)) == pin)
        }, DispatchQueue(label: "app.roostertv.connect.lan.verify"))
        let parameters = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        parameters.prohibitedInterfaceTypes = [.cellular, .loopback]
        return NWConnection(host: .ipv4(address), port: endpointPort, using: parameters)
    }
}

@MainActor
final class ConnectLANClient {
    enum Failure: Error {
        case busy
        case invalidFrame
        case disconnected
    }

    private let connection: NWConnection
    private var sequence = 0
    private var exchanging = false
    private let maximumFrame = 65_536

    init(host: String, port: UInt16, pin: String) throws {
        connection = try ConnectLANTransport.connection(host: host, port: port, publicKeyPin: pin)
        connection.start(queue: DispatchQueue(label: "app.roostertv.connect.lan.client"))
    }

    func close() { connection.cancel() }

    func exchange(type: String, body: [String: Any]) async throws -> [String: Any] {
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
                try await Task.sleep(for: .seconds(type == "openItem" ? 20 : 5))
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
