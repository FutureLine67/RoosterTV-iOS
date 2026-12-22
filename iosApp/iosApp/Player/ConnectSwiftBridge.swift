import Foundation
import UIKit
import AVFoundation
import AVKit
import ComposeApp

// Connect bridge between the local iOS player and the phone-side controller.
//
// The local player owns its media until the TV reports readiness. This bridge only reads a bounded
// snapshot and releases the local media surface when a handoff commits. It never forwards a URL,
// headers or credentials through navigation state or logs.

struct ConnectPlaybackSnapshot {
    let positionMs: Int64
    let keepsPlaybackInBackground: Bool
}

@MainActor
final class ConnectPlayerHandoffBridge {
    static let shared = ConnectPlayerHandoffBridge()

    private weak var bridge: MPVPlayerBridgeImpl?
    private(set) var handedOff = false

    private init() {}

    func attach(_ bridge: MPVPlayerBridgeImpl) {
        self.bridge = bridge
        handedOff = false
    }

    func detach() {
        bridge = nil
        handedOff = false
    }

    /// Reads the actual local position for handoff. Returns nil when no local player exists.
    func snapshot() -> ConnectPlaybackSnapshot? {
        guard let bridge else { return nil }
        return ConnectPlaybackSnapshot(
            positionMs: max(0, bridge.getPositionMs()),
            keepsPlaybackInBackground: bridge.getKeepsPlaybackInBackground()
        )
    }

    /// Stops local watch writes from this player before the TV takes ownership. Returns false when
    /// there is nothing to release, so callers keep local playback untouched on rejected requests.
    @discardableResult
    func releaseForHandoff() -> Bool {
        guard let bridge, !handedOff else { return false }
        bridge.pause()
        bridge.clearNowPlayingInfo()
        bridge.setSystemControlHandler(handler: nil)
        handedOff = true
        return true
    }

    /// Clears stale local Now Playing metadata while the TV owns playback. The app remote stays usable.
    func clearLocalSystemState() {
        bridge?.clearNowPlayingInfo()
    }
}

/// Ownership guard for audio and Now Playing: only the local media owner may activate the session.
@MainActor
final class ConnectAudioOwnershipGuard {
    private var localPlaybackAllowed = true

    func beginHandoff() {
        localPlaybackAllowed = false
        ConnectPlayerHandoffBridge.shared.clearLocalSystemState()
    }

    func restoreLocalPlayback() {
        localPlaybackAllowed = true
    }

    /// Interruptions may only pause local media when this phone still owns playback.
    func canHandleLocalInterruption() -> Bool { localPlaybackAllowed }
}
