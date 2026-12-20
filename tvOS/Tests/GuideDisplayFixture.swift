import SwiftUI

@MainActor struct GuideDisplayFixture: View {
    static var requests=0,readerStarted=false,readerCancelled=false
    static let account: Account = {
        UserDefaults.standard.removeObject(forKey:"guide-display-guest-values")
        UserDefaults.standard.removeObject(forKey:"guide-display-guest-policy")
        let value=Account();value.guest=true;value.profile=91
        value.playlists=[["id":"fixture","name":"My TV"]]
        value.channels=(1...3).map { Channel(id:String($0),name:"Channel \($0)",logo:"",guide:String($0),playlist:"fixture",stream:"",direct:URL(string:"https://example.test/live.m3u8"),group:"Entertainment",number:String($0)) }
        return value
    }()
    static func programmes(_ channel: Channel) -> [TVProgramme] {
        requests += 1
        return (0...2).map { index in
            let start=Date().addingTimeInterval(-600+Double(index)*3600)
            return TVProgramme(title:"Programme \(channel.name.suffix(1))",start:start,stop:start.addingTimeInterval(3600),
                description:"A detailed programme description with people, places and stories from around the world.",category:"Drama",episode:"S2E5")
        }
    }
    @StateObject private var store=GuideDisplayStore()
    @StateObject private var preview=GuidePreview()
    private var mode: String { ProcessInfo.processInfo.environment["GUIDE_DISPLAY_MODE"] ?? "default" }
    var body: some View {
        Group {
            if mode == "panel" { GuideDisplayPanel(store:store) }
            else { NavigationStack { TVGuide(channels:Self.account.channels,display:store,preview:preview).padding(28) } }
        }.environmentObject(Self.account).preferredColorScheme(.dark).task {
            if mode == "panel" { await store.load(account:Self.account) }
            for _ in 0..<200 {
                if store.loaded && (mode == "panel" || Self.requests>=3) { break }
                try? await Task.sleep(for:.milliseconds(50))
            }
            precondition(store.loaded && (mode == "panel" || Self.requests>=3))
            switch mode {
            case "lightest", "standard", "darkest":
                let level = mode == "lightest" ? "standard" : mode == "darkest" ? "solid" : "darker"
                await store.save(.backdrop,value:.text("arctic"),account:Self.account)
                await store.save(.darkness,value:.text(level),account:Self.account)
                precondition(store.text(.darkness) == level)
            case "legacy-auto":
                await store.save(.backdrop,value:.text("oled"),account:Self.account)
                precondition(GuideDisplayPalette.normalized(store.text(.backdrop)) == "auto")
            case "compact":
                await store.save(.small,value:.flag(true),account:Self.account)
                await store.save(.backdrop,value:.text("arctic"),account:Self.account)
                precondition(store.flag(.small) && store.text(.backdrop) == "arctic")
            case "clock":
                await store.save(.clock,value:.flag(true),account:Self.account)
                await store.save(.episodes,value:.flag(false),account:Self.account)
                precondition(store.flag(.clock) && !store.flag(.episodes))
            case "hidden":
                await store.save(.info,value:.flag(false),account:Self.account)
                await store.save(.preview,value:.flag(false),account:Self.account)
                precondition(!store.flag(.info) && !store.flag(.preview))
            case "preview-off":
                preview.start(Self.account.channels[0],account:Self.account,reader:{ _ in
                    Self.readerStarted=true
                    do { try await Task.sleep(for:.seconds(30)) }
                    catch { Self.readerCancelled=true;throw error }
                    return Playing(url:URL(string:"https://example.test/live.m3u8")!)
                })
                for _ in 0..<100 { if Self.readerStarted { break };try? await Task.sleep(for:.milliseconds(20)) }
                precondition(Self.readerStarted && preview.phase == .loading)
                await store.save(.preview,value:.flag(false),account:Self.account)
                for _ in 0..<100 { if preview.phase == .idle && Self.readerCancelled { break };try? await Task.sleep(for:.milliseconds(20)) }
                precondition(preview.phase == .idle && preview.player.currentItem == nil && Self.readerCancelled)
            default: break
            }
            precondition(store.warning.isEmpty)
            try? Data(("Guide display ready: "+mode).utf8).write(to:FileManager.default.temporaryDirectory.appendingPathComponent("guide-display-ready.txt"))
        }
    }
}
