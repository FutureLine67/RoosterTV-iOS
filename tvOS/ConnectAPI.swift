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

private final class ConnectNoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

// Connect API client. Tokens travel only in the Authorization header. No URL,
// header or token is written to logs.
final class ConnectAPI {
    static let shared = ConnectAPI()
    private static let productionBase = "https://api.roostertv.app/api/connect/v1/"
    private let base: String
    private let session: URLSession

    /// Accepts an origin such as https://api.roostertv.app or http://127.0.0.1:8787.
    /// Staging and local tests set NUVIO_CONNECT_API_BASE, the Info.plist key
    /// ConnectApiBaseUrl, or the UserDefaults key connectApiBase.
    static func normalizedBase(_ raw: String?) -> String {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return productionBase
        }
        var value = trimmed
        while value.hasSuffix("/") { value.removeLast() }
        if !value.hasSuffix("/api/connect/v1") { value += "/api/connect/v1" }
        return value + "/"
    }

    init(base: String? = nil) {
        let configured = base
            ?? ProcessInfo.processInfo.environment["NUVIO_CONNECT_API_BASE"]
            ?? (Bundle.main.object(forInfoDictionaryKey: "ConnectApiBaseUrl") as? String)
            ?? UserDefaults.standard.string(forKey: "connectApiBase")
        self.base = Self.normalizedBase(configured)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        session = URLSession(configuration: configuration, delegate: ConnectNoRedirect(), delegateQueue: nil)
    }

    func call(_ method: String, _ path: String, token: String? = nil, body: [String: Any]? = nil,
              timeout: TimeInterval = 35) async throws -> [String: Any] {
        #if CONNECT_LAN_ONLY
        throw ConnectAPIError(code: "LAN_ONLY", message: "Rooster TV Connect uses the local network.",
                              status: 0, retryable: false, retryAfterMs: nil, operationId: nil)
        #else
        let scheme = URL(string: base + path)?.scheme?.lowercased()
        let host = URL(string: base + path)?.host?.lowercased()
        let secureScheme = scheme == "https" || (scheme == "http" && (host == "localhost" || host == "127.0.0.1"))
        guard let url = URL(string: base + path), secureScheme,
              url.user == nil, url.password == nil else {
            throw ConnectAPIError(code: "INVALID_REQUEST", message: "The Connect service address is not valid.",
                                  status: 0, retryable: false, retryAfterMs: nil, operationId: nil)
        }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        if let token, !token.isEmpty {
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        }
        if let body {
            guard JSONSerialization.isValidJSONObject(body) else {
                throw ConnectAPIError(code: "INVALID_REQUEST", message: "The request could not be prepared.",
                                      status: 0, retryable: false, retryAfterMs: nil, operationId: nil)
            }
            let data = try JSONSerialization.data(withJSONObject: body)
            guard data.count <= ConnectRules.maxBodyBytes else {
                throw ConnectAPIError(code: "INVALID_REQUEST", message: "The request is too large.",
                                      status: 0, retryable: false, retryAfterMs: nil, operationId: nil)
            }
            request.httpBody = data
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw ConnectAPIError(code: "UNAVAILABLE", message: "The TV could not reach Rooster TV Connect. Check the network and retry.",
                                  status: 0, retryable: true, retryAfterMs: nil, operationId: nil)
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let envelope = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        guard let envelope else {
            throw ConnectAPIError(code: "UNAVAILABLE", message: "The Connect service returned an invalid answer.",
                                  status: status, retryable: true, retryAfterMs: nil, operationId: nil)
        }
        if (envelope["ok"] as? Bool) == true {
            return (envelope["result"] as? [String: Any]) ?? [:]
        }
        let error = (envelope["error"] as? [String: Any]) ?? [:]
        let code = ConnectRules.sanitizedDisplay(error["code"] as? String, limit: 40) ?? "UNAVAILABLE"
        let message = ConnectRules.sanitizedDisplay(error["message"] as? String, limit: 200)
            ?? "The Connect service could not complete the request."
        throw ConnectAPIError(
            code: code, message: message, status: status,
            retryable: (error["retryable"] as? Bool) == true,
            retryAfterMs: ConnectRules.integer(error["retryAfterMs"]),
            operationId: ConnectRules.sanitizedDisplay(error["operationId"] as? String, limit: 96)
        )
        #endif
    }
}
