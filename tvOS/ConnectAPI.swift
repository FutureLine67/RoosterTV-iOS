import Foundation
import Security

struct ConnectCredentials: Codable, Equatable {
    var receiverId: String
    var generation: String
    var token: String
}

struct ConnectAPIError: LocalizedError {
    let code: String
    let message: String
    let status: Int
    let retryable: Bool
    let retryAfterMs: Int?
    let operationId: String?

    var errorDescription: String? { message }
    var isRevoked: Bool { status == 401 || code == "AUTH_REQUIRED" || code == "EXPIRED" }
    var needsUpdate: Bool { status == 426 || code == "UPDATE_REQUIRED" }
}

private enum ConnectKeychain {
    static let service = Bundle.main.bundleIdentifier ?? "cc.nolanslab.roostertv.tvos"

    static func query(_ account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
    }

    static func read(_ account: String) -> Data? {
        var lookup = query(account)
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var raw: CFTypeRef?
        guard SecItemCopyMatching(lookup as CFDictionary, &raw) == errSecSuccess else { return nil }
        return raw as? Data
    }

    static func save(_ account: String, _ data: Data) -> Bool {
        let payload: [String: Any] = [kSecValueData as String: data]
        var result = SecItemUpdate(query(account) as CFDictionary, payload as CFDictionary)
        if result == errSecItemNotFound {
            var item = query(account)
            item[kSecValueData as String] = data
            item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            result = SecItemAdd(item as CFDictionary, nil)
        }
        return result == errSecSuccess
    }

    static func remove(_ account: String) {
        SecItemDelete(query(account) as CFDictionary)
    }
}

// Installation proof is created once per Apple TV app installation and stays in
// the device keychain. The receiver token rotates on every open.
final class ConnectDeviceStore {
    static let shared = ConnectDeviceStore()
    private let installationAccount = "connect-installation"
    private let receiverAccount = "connect-receiver"
    private let aliasKey = "connectTVName"

    func installation() -> ConnectInstallation {
        if let data = ConnectKeychain.read(installationAccount),
           let saved = try? JSONDecoder().decode(ConnectInstallation.self, from: data) {
            return saved
        }
        let created = ConnectRules.makeInstallation()
        if let data = try? JSONEncoder().encode(created) {
            _ = ConnectKeychain.save(installationAccount, data)
        }
        return created
    }

    func credentials() -> ConnectCredentials? {
        guard let data = ConnectKeychain.read(receiverAccount) else { return nil }
        return try? JSONDecoder().decode(ConnectCredentials.self, from: data)
    }

    func save(_ credentials: ConnectCredentials) {
        if let data = try? JSONEncoder().encode(credentials) {
            _ = ConnectKeychain.save(receiverAccount, data)
        }
    }

    func clearCredentials() {
        ConnectKeychain.remove(receiverAccount)
    }

    var alias: String {
        get {
            ConnectRules.sanitizedDisplay(UserDefaults.standard.string(forKey: aliasKey), limit: 64) ?? "Apple TV"
        }
        set {
            let clean = ConnectRules.sanitizedDisplay(newValue, limit: 64) ?? "Apple TV"
            UserDefaults.standard.set(clean, forKey: aliasKey)
        }
    }

    var receiverEnabled: Bool {
        get {
            if UserDefaults.standard.object(forKey: "connectReceiverEnabled") == nil { return true }
            return UserDefaults.standard.bool(forKey: "connectReceiverEnabled")
        }
        set { UserDefaults.standard.set(newValue, forKey: "connectReceiverEnabled") }
    }
}

final class ConnectAPI {
    static let shared = ConnectAPI()

    func call(_ method: String, _ path: String, token: String? = nil, body: [String: Any]? = nil,
              timeout: TimeInterval = 35) async throws -> [String: Any] {
        throw ConnectAPIError(code: "LAN_ONLY", message: "Rooster TV Connect uses the local network.",
                              status: 0, retryable: false, retryAfterMs: nil, operationId: nil)
    }
}
