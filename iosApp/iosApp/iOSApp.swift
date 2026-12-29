import SwiftUI
import ComposeApp
import os

final class ProcessMemory: NSObject, AppHeadroomProvider {
    static let shared = ProcessMemory()
    private var timer: Timer?
    private var low = false
    private var playing = false
    private var warningUntil: TimeInterval = 0
    private var nextLog: TimeInterval = 0

    func start() {
        guard timer == nil else { return }
        AppHeadroomBridge.shared.install(provider: self)
        NotificationCenter.default.addObserver(self, selector: #selector(memoryWarning(_:)),
                                               name: UIApplication.didReceiveMemoryWarningNotification, object: nil)
        sample()
        let timer = Timer(timeInterval: 2, repeats: true) { _ in ProcessMemory.shared.sample() }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    @objc private func memoryWarning(_ notification: Notification) {
        warningUntil = ProcessInfo.processInfo.systemUptime + 30
        low = true
        record("warning")
        AppMemoryBridge.shared.warning()
    }

    private func sample() {
        let now = ProcessInfo.processInfo.systemUptime
        // Hysteresis avoids repeatedly evicting caches near the threshold.
        let constrained = now < warningUntil || availableBytes() < (low ? 768 : 512) * 1024 * 1024
        let active = AppMemoryBridge.shared.sample(low: constrained)
        if now >= nextLog || low != constrained || playing != active {
            record(active ? "playback" : "browse")
            nextLog = now + (active || constrained ? 4 : 15)
        }
        low = constrained
        playing = active
    }

    // No URLs, account information, titles or subtitle text in diagnostics.
    func record(_ event: String) {
        #if DEBUG
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        let capacity = Int(count)
        let result = withUnsafeMutablePointer(to: &info) { pointer in
            pointer.withMemoryRebound(to: integer_t.self, capacity: capacity) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        let used = result == KERN_SUCCESS ? Int64(info.phys_footprint / 1048576) : -1
        let heap = AppMemoryBridge.shared.lastHeapBytes()
        let line = "NuvioMemory \(event) footprintMiB=\(used) availableMiB=\(availableBytes() / 1048576) lastKotlinHeapBytes=\(heap)"
        os_log("%{public}@", log: .default, type: .default, line)
        #endif
    }

    func availableBytes() -> Int64 {
        Int64(clamping: os_proc_available_memory())
    }
}

@main
struct iOSApp: App {
    @State private var showOpening = true
    @UIApplicationDelegateAdaptor(OrientationLockAppDelegate.self) private var appDelegate

    init() {
        ProcessMemory.shared.start()
        ConnectAirPlayPlatform.shared.install(presenter: ConnectAirPlayPresenterImpl.shared)
        ConnectLanPreviewPlatform.shared.install(presenter: ConnectLANPreview.shared)
    }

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
