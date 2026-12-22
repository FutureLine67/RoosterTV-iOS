import Foundation

/// Isolated Google Cast configuration boundary. The Google Cast iOS SDK must be linked to the app
/// target and `GCKReceiverAppID` must hold the registered receiver application ID before Cast is
/// enabled. Without both values the UI must not show or fake a Google Cast destination.
enum ConnectCastConfiguration {
    static let receiverAppIDInfoKey = "GCKReceiverAppID"

    static var receiverApplicationId: String? {
        guard let value = Bundle.main.object(forInfoDictionaryKey: receiverAppIDInfoKey) as? String else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.contains("$("), !trimmed.lowercased().contains("placeholder") else { return nil }
        return trimmed
    }

    static var isConfigured: Bool { receiverApplicationId != nil }

    /// Bonjour services required when the Cast SDK is linked. The app-ID-specific service can only be
    /// declared once the real receiver application ID is known; do not ship a placeholder.
    static let requiredBonjourServices = ["_googlecast._tcp"]
}
