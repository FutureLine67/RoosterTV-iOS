import SwiftUI
import AVFoundation

@MainActor struct HistoryPlaybackFixture: View {
    @StateObject private var account = Account()
    @StateObject private var preview = GuidePreview()
    @State private var started = false
    private let folder = FileManager.default.temporaryDirectory
    var body: some View {
        VStack {
            Text("Checking live playback history")
            GuidePreviewPanel(preview:preview).environmentObject(account)
        }
            .onAppear {
                guard !started else { return }
                started = true
                Task { @MainActor in await check() }
            }
            .fullScreenCover(item:$account.playing) { item in
                Watch(item:item).environmentObject(account)
            }
    }
    private func check() async {
        do {
            account.guest = true; account.profile = 991
            for field in ["Favorites","Recents","Last","Previous"] {
                UserDefaults.standard.removeObject(forKey:"guestGuide"+field+"-991")
            }
            UserDefaults.standard.set(0,forKey:"historyFixtureWrites")
            let channel = Channel(id:"history-fixture",name:"History fixture",logo:"",guide:"history-guide",playlist:"fixture",stream:"",
                                  direct:URL(string:"http://127.0.0.1:8765/watch.m3u8"))
            try await account.loadGuidePreferences()
            preview.activate(channel,account:account)
            for _ in 0..<250 {
                if preview.phase == .playing && preview.player.currentTime().seconds > 1 { break }
                try await Task.sleep(nanoseconds:100_000_000)
            }
            guard preview.phase == .playing, preview.player.currentTime().seconds > 1,
                  account.guideRecents.isEmpty, UserDefaults.standard.integer(forKey:"historyFixtureWrites") == 0 else {
                let current = preview.player.currentItem
                let details = "phase=\(preview.phase), time=\(preview.player.currentTime().seconds), status=\(preview.player.timeControlStatus.rawValue), recents=\(account.guideRecents.count), writes=\(UserDefaults.standard.integer(forKey: "historyFixtureWrites")), item=\(current?.status.rawValue ?? -1), error=\(current?.error?.localizedDescription ?? "none"), log=\(current?.errorLog()?.events.last?.errorComment ?? "none")"
                throw Failure("Preview must play without saving history. " + details)
            }
            preview.fullscreen(account:account)
            for _ in 0..<250 {
                if account.guideRecents == [channel.calendarKey],
                   FileManager.default.fileExists(atPath:folder.appendingPathComponent("history-playing.txt").path) { break }
                try await Task.sleep(nanoseconds:100_000_000)
            }
            guard account.guideRecents == [channel.calendarKey],
                  FileManager.default.fileExists(atPath:folder.appendingPathComponent("history-playing.txt").path),
                  UserDefaults.standard.stringArray(forKey:"guestGuideRecents-991") == [channel.calendarKey],
                  UserDefaults.standard.string(forKey:"guestGuideLast-991") == channel.calendarKey,
                  UserDefaults.standard.integer(forKey:"historyFixtureWrites") == 1 else {
                throw Failure("Confirmed fullscreen playback must save the original channel once.")
            }
            account.playing = nil
            preview.stop()
            try await Task.sleep(nanoseconds:500_000_000)
            guard UserDefaults.standard.integer(forKey:"historyFixtureWrites") == 1 else { throw Failure("Exit duplicated history.") }
            try Data("Actual preview/fullscreen HLS, private history and one write passed".utf8)
                .write(to:folder.appendingPathComponent("history-ready.txt"))
        } catch {
            try? Data(error.localizedDescription.utf8).write(to:folder.appendingPathComponent("history-failed.txt"))
        }
    }
}
