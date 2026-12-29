import CryptoKit
import Foundation
import Security

@MainActor
final class ConnectLANPairing {
    private var pending: (digest: Data, expires: ContinuousClock.Instant)?
    private var controllers: [String: Data] = [:]

    func issue(host: String, pin: String) throws -> String {
        let token = try Self.token()
        let payload = try JSONSerialization.data(withJSONObject: [
            "v": 1, "host": host, "port": 47652, "pin": pin, "secret": token
        ])
        pending = (Self.digest(token), .now.advanced(by: .seconds(120)))
        return String(decoding: payload, as: UTF8.self)
    }

    func authenticate(_ frame: ConnectLANFrame) -> [String: Any]? {
        switch frame.type {
        case "pair":
            guard let proof = frame.body["secret"] as? String, let challenge = pending else { return nil }
            guard challenge.expires > .now else { pending = nil; return nil }
            guard Self.matches(challenge.digest, proof), controllers.count < 16,
                  let credential = try? Self.token() else { return nil }
            let controllerId = UUID().uuidString
            pending = nil
            controllers[controllerId] = Self.digest(credential)
            return ["controllerId": controllerId, "token": credential]
        case "authenticate":
            guard let id = frame.body["controllerId"] as? String,
                  let token = frame.body["token"] as? String,
                  let digest = controllers[id], Self.matches(digest, token)
            else { return nil }
            return ["controllerId": id]
        default: return nil
        }
    }

    func isAuthorized(_ controllerId: String) -> Bool { controllers[controllerId] != nil }

    func revoke(_ controllerId: String) { controllers.removeValue(forKey: controllerId) }

    func clear() {
        controllers.removeAll()
        pending = nil
    }

    private static func token() throws -> String {
        var bytes = Data(count: 32)
        let status = bytes.withUnsafeMutableBytes { buffer in
            SecRandomCopyBytes(kSecRandomDefault, buffer.count, buffer.baseAddress!)
        }
        guard status == errSecSuccess else { throw ConnectLANFrame.Failure.malformed }
        return bytes.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func digest(_ token: String) -> Data { Data(SHA256.hash(data: Data(token.utf8))) }

    private static func matches(_ expected: Data, _ token: String) -> Bool {
        guard token.utf8.count == 43 else { return false }
        return zip(expected, digest(token)).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }
}
