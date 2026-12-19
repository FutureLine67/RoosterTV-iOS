import SwiftUI
import AVFoundation
import UIKit

@MainActor final class GuidePreview: ObservableObject {
    enum Phase:Equatable { case idle,loading,playing,failed }
    @Published private(set) var phase=Phase.idle
    @Published private(set) var channel:Channel?
    let player=AVPlayer()
    private var item:Playing?
    private var owner=""
    private var request=UUID()
    private var worker:Task<Void,Never>?
    private var readyTimeout:Task<Void,Never>?
    private var observation:NSKeyValueObservation?
    private var expandWhenReady=false
    func activate(_ channel:Channel,account:Account) {
        if self.channel?.id == channel.id && owner == account.guideOwner {
            if phase != .failed,item != nil { fullscreen(account:account);return }
            if phase == .loading { expandWhenReady=true;return }
        }
        start(channel,account:account)
    }
    func start(_ channel:Channel,account:Account,fullscreen:Bool = false,reader:((Channel) async throws -> Playing)? = nil) {
        stop()
        let token=UUID(),scope=account.guideOwner
        request=token;owner=scope;self.channel=channel;phase = .loading
        expandWhenReady=fullscreen
        worker=Task { [weak self] in
            do {
                let result:Playing
                if let reader { result=try await reader(channel) }
                else { result=try await account.channelPlayback(channel) }
                try Task.checkCancellation()
                guard let self,self.request == token else { return }
                guard account.guideOwner == scope else { self.stop();return }
                self.item=result
                account.rememberGuideChannel(channel)
                if self.expandWhenReady { self.fullscreen(account:account);return }
                let asset=AVPlayerItem(url:result.url)
                asset.preferredForwardBufferDuration=3
                asset.canUseNetworkResourcesForLiveStreamingWhilePaused=false
                self.observation=asset.observe(\.status,options:[.initial,.new]) { [weak self] asset,_ in
                    Task { @MainActor [weak self] in
                        guard let self,self.request == token,self.player.currentItem === asset else { return }
                        guard account.guideOwner == scope else { self.stop();return }
                        if asset.status == .readyToPlay {
                            self.readyTimeout?.cancel();self.readyTimeout=nil
                            self.phase = .playing;self.player.play()
                        } else if asset.status == .failed {
                            self.readyTimeout?.cancel();self.readyTimeout=nil
                            self.phase = .failed;self.player.pause()
                        }
                    }
                }
                self.player.replaceCurrentItem(with:asset)
                self.player.play()
                self.readyTimeout=Task { [weak self] in
                    do { try await Task.sleep(nanoseconds:20_000_000_000) } catch { return }
                    guard let self,self.request == token,self.phase == .loading else { return }
                    self.observation?.invalidate();self.observation=nil
                    self.player.pause();self.player.replaceCurrentItem(with:nil);self.phase = .failed
                }
            } catch {
                guard !Task.isCancelled,let self,self.request == token else { return }
                if account.guideOwner != scope { self.stop();return }
                self.phase = .failed
            }
        }
    }
    func fullscreen(account:Account) {
        guard owner == account.guideOwner,let item else { return }
        player.pause()
        account.playing=item
    }
    func stop() {
        request=UUID();worker?.cancel();worker=nil
        readyTimeout?.cancel();readyTimeout=nil
        observation?.invalidate();observation=nil
        player.pause();player.replaceCurrentItem(with:nil)
        item=nil;channel=nil;owner="";phase = .idle;expandWhenReady=false
    }
}

private final class GuidePlayerLayerView:UIView {
    override class var layerClass:AnyClass { AVPlayerLayer.self }
    var videoLayer:AVPlayerLayer { layer as! AVPlayerLayer }
}

private struct GuidePlayerSurface:UIViewRepresentable {
    let player:AVPlayer
    func makeUIView(context:Context) -> GuidePlayerLayerView {
        let view=GuidePlayerLayerView();view.videoLayer.videoGravity = .resizeAspect
        view.videoLayer.player=player
        return view
    }
    func updateUIView(_ view:GuidePlayerLayerView,context:Context) { view.videoLayer.player=player }
    static func dismantleUIView(_ view:GuidePlayerLayerView,coordinator:()) { view.videoLayer.player=nil }
}

struct GuidePreviewPanel:View {
    @EnvironmentObject private var account:Account
    @ObservedObject var preview:GuidePreview
    var body:some View {
        ZStack {
            Color.black
            GuidePlayerSurface(player:preview.player).allowsHitTesting(false)
            if preview.phase == .idle {
                Text("Press OK on a channel to preview").font(.system(size:18)).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(20)
            } else if preview.phase == .loading {
                ProgressView("Loading preview...").font(.system(size:18))
            } else if preview.phase == .failed {
                VStack(spacing:8) {
                    Text("Preview unavailable").font(.system(size:18))
                    Button("Try again") { if let channel=preview.channel { preview.start(channel,account:account) } }.font(.system(size:18))
                }
            }
        }.frame(width:340,height:191).clipShape(RoundedRectangle(cornerRadius:18))
            .accessibilityLabel(preview.phase == .playing ? "Live channel preview" : "Channel preview")
    }
}
