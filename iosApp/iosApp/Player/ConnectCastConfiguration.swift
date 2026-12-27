import Foundation
import GoogleCastDynamic

/// Isolated Google Cast configuration boundary. The Google Cast iOS SDK must be linked to the app
/// target and `GCKReceiverAppID` must hold the registered receiver application ID before Cast is
/// enabled. Without both values the UI must not show or fake a Google Cast destination.
enum ConnectCastConfiguration {
    static let receiverAppIDInfoKey = "GCKReceiverAppID"

    // The shipped route deliberately uses Google's public Default Media Receiver.
    // A custom receiver requires a separately reviewed app ID and matching Bonjour service.
    static var receiverApplicationId: String? { kGCKDefaultMediaReceiverApplicationID }
    static var isConfigured: Bool { true }

    /// Bonjour services required when the Cast SDK is linked. The app-ID-specific service can only be
    /// declared once the real receiver application ID is known; do not ship a placeholder.
    static let requiredBonjourServices = ["_googlecast._tcp", "_CC1AD845._googlecast._tcp"]
}
