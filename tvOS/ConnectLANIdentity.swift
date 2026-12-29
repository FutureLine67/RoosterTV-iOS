import CryptoKit
import Foundation
import Security

/// The private key stays in this Apple TV's Keychain. Only its pin is displayed.
enum ConnectLANIdentity {
    struct Receiver {
        let identity: SecIdentity
        let publicKeyPin: String
    }

    enum Failure: Error { case keychain(OSStatus), certificate }

    private static let tag = Data("app.roostertv.connect.lan.identity.v1".utf8)
    private static let name = "RoosterTV LAN Connect"
    private static let spkiAlgorithm: [UInt8] = [
        0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07
    ]

    static func load() throws -> Receiver {
        let privateKey = try key()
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
        if let identity = matchingIdentity(raw, point: point) { return receiver(identity, spki: spki) }

        let certificate = try makeCertificate(privateKey, spki: spki)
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
        return receiver(identity, spki: spki)
    }

    private static func receiver(_ identity: SecIdentity, spki: Data) -> Receiver {
        let pin = Data(SHA256.hash(data: spki)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        return Receiver(identity: identity, publicKeyPin: pin)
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

    private static func key() throws -> SecKey {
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

    private static func makeCertificate(_ key: SecKey, spki: Data) throws -> SecCertificate {
        let signatureAlgorithm = Data([0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02])
        let commonName = der(0x30, der(0x31, der(0x30, Data([0x06, 0x03, 0x55, 0x04, 0x03]) + der(0x0c, Data(name.utf8)))))
        let now = Date()
        var serial = UUID().uuid
        let serialBytes = withUnsafeBytes(of: &serial) { Data([1]) + Data($0) }
        let validity = der(0x30, certificateDate(now.addingTimeInterval(-86_400)) +
            certificateDate(now.addingTimeInterval(315_360_000)))
        let tbs = der(0x30, Data([0xa0, 0x03, 0x02, 0x01, 0x02]) + der(0x02, serialBytes) +
            signatureAlgorithm + commonName + validity + commonName + spki)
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
