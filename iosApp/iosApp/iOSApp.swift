import SwiftUI
import ComposeApp

@main
struct iOSApp: App {
    @State private var showOpening = true
    @UIApplicationDelegateAdaptor(OrientationLockAppDelegate.self) private var appDelegate

    var body: some Scene {
        WindowGroup {
            ContentView()
                .preferredColorScheme(.dark)
                .overlay {
                    if showOpening { RoosterOpening(visible: $showOpening) }
                }
                .onOpenURL { url in
                    showOpening = false
                    AppUrlBridgeKt.handleAppUrl(url: url.absoluteString)
                }
        }
    }
}
