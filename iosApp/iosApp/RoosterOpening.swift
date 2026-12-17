import AVFoundation
import SwiftUI
import UIKit

// Use a bare player layer so the opening never presents transport controls.
private final class OpeningSurface: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}

private struct OpeningVideo: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> OpeningSurface {
        let view = OpeningSurface()
        view.playerLayer.videoGravity = .resizeAspect
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ view: OpeningSurface, context: Context) {}

    static func dismantleUIView(_ view: OpeningSurface, coordinator: ()) {
        view.playerLayer.player = nil
    }
}

struct RoosterOpening: View {
    @Binding var visible: Bool
    @State private var player = AVPlayer()

    var body: some View {
        ZStack {
            Color.black
            OpeningVideo(player: player)
        }
        .ignoresSafeArea()
        .onTapGesture { visible = false }
        .onReceive(NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification)) {
            if let item = $0.object as? AVPlayerItem, item === player.currentItem { visible = false }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification)) {
            if let item = $0.object as? AVPlayerItem, item === player.currentItem { visible = false }
        }
        .task {
            guard let url = Bundle.main.url(forResource: "rooster-tv-opening", withExtension: "mp4") else {
                visible = false
                return
            }
            player.replaceCurrentItem(with: AVPlayerItem(url: url))
            player.play()
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            if !Task.isCancelled { visible = false }
        }
        .onDisappear {
            player.pause()
            player.replaceCurrentItem(with: nil)
        }
    }
}
