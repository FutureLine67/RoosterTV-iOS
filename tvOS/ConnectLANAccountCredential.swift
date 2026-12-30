import CryptoKit
import Foundation
import Security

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

    static func encode(_ bytes: Data) -> String {
        bytes.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    static func decode(_ encoded: Substring) -> Data? {
        guard !encoded.isEmpty, encoded.utf8.allSatisfy({
            (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
        }) else { return nil }
        let base64 = encoded.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let padded = base64 + String(repeating: "=", count: (4 - base64.count % 4) % 4)
        guard let bytes = Data(base64Encoded: padded),
              encode(bytes) == String(encoded) else { return nil }
        return bytes
    }
}

struct ConnectLANAccountIdentity {
    let encoded: String
    let device: ConnectLANAccountCredential
    let issuer: P256.Signing.PublicKey
    let stillSignedIn: @MainActor () -> Bool

    static func challenge() throws -> Data {
        var data = Data(count: 32)
        let status = data.withUnsafeMutableBytes { bytes in
            SecRandomCopyBytes(kSecRandomDefault, bytes.count, bytes.baseAddress!)
        }
        guard status == errSecSuccess else { throw ConnectLANFrame.Failure.malformed }
        return data
    }

    func authenticate(_ frame: ConnectLANFrame, challenge: Data) throws -> ConnectLANAccountCredential {
        guard frame.type == "authenticateAccount", let token = frame.body["credential"] as? String,
              let proof = frame.body["proof"] as? String, proof.utf8.count == 86,
              let raw = ConnectLANAccountCredential.decode(Substring(proof)), raw.count == 64 else {
            throw ConnectLANFrame.Failure.malformed
        }
        let controller = try ConnectLANAccountCredential(token, signedBy: issuer)
        let signature = try P256.Signing.ECDSASignature(rawRepresentation: raw)
        let transcript = Data("roostertv-connect-account-v1".utf8) + challenge + device.deviceKey.x963Representation
        guard controller.subject == device.subject,
              controller.deviceKey.isValidSignature(signature, for: transcript) else {
            throw ConnectLANAccountCredential.Failure.invalidCredential
        }
        return controller
    }
}
