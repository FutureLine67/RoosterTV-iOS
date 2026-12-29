import AVFoundation
import XCTest
@testable import RoosterTV

@MainActor
final class AirPlayStreamConversionTests: XCTestCase {
    func testPreselectedAirPlayDoesNotStartPlayingOnPhoneWhenRouteIsMissing() async throws {
        guard !ConnectAirPlayPresenterImpl.shared.hasSelectedRoute() else {
            throw XCTSkip("This test requires the phone's local output.")
        }
        let source = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "video", withExtension: "mp4"))
        let route = AirPlayVideoRouteController()
        defer { route.teardown() }
        route.load(
            url: source, headers: [:], startPositionMs: 0, autoplay: true,
            isLive: false, requiresSelectedRoute: true
        )
        let deadline = ContinuousClock.now + .seconds(10)
        while route.state != .failed && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertEqual(route.state, .failed)
        XCTAssertEqual(route.failureMessage, "Choose an AirPlay device again to play this title.")
        XCTAssertEqual(route.player.rate, 0)
    }

    func testIncompatibleMatroskaConvertsToPlayableHLS() async throws {
        #if !targetEnvironment(simulator)
        throw XCTSkip("The test uses the simulator’s loopback origin.")
        #else
        let source = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "video_srt", withExtension: "mkv"))
        let original = AVPlayer(url: source)
        let originalDeadline = ContinuousClock.now + .seconds(10)
        while original.currentItem?.status == .unknown && ContinuousClock.now < originalDeadline {
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTAssertEqual(original.currentItem?.status, .failed)

        let route = AirPlayVideoRouteController()
        defer { route.teardown() }
        route.load(url: source, headers: [:], startPositionMs: 0, autoplay: true, isLive: false)
        let deadline = ContinuousClock.now + .seconds(15)
        while route.state != .failed && ContinuousClock.now < deadline {
            if route.player.currentTime().seconds >= 0.1 { break }
            try await Task.sleep(for: .milliseconds(100))
        }
        XCTAssertEqual(route.player.currentItem?.status, .readyToPlay)
        XCTAssertGreaterThanOrEqual(route.player.currentTime().seconds, 0.1)
        let asset = try XCTUnwrap(route.player.currentItem?.asset as? AVURLAsset)
        let playlist = asset.url
        XCTAssertEqual(playlist.pathExtension, "m3u8")
        let (manifestData, response) = try await URLSession.shared.data(from: playlist)
        XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
        let manifest = try XCTUnwrap(String(data: manifestData, encoding: .utf8))
        XCTAssertTrue(manifest.contains("#EXT-X-STREAM-INF"))
        let variant = try XCTUnwrap(manifest.split(whereSeparator: \.isNewline).first { $0.hasSuffix(".m3u8") })
        let variantURL = try XCTUnwrap(URL(string: String(variant), relativeTo: playlist))
        let (variantData, variantResponse) = try await URLSession.shared.data(from: variantURL)
        XCTAssertEqual((variantResponse as? HTTPURLResponse)?.statusCode, 200)
        let segments = try XCTUnwrap(String(data: variantData, encoding: .utf8))
        XCTAssertTrue(segments.contains("#EXT-X-MAP:"))
        let segment = try XCTUnwrap(segments.split(whereSeparator: \.isNewline).first { $0.hasSuffix(".m4s") })
        let segmentURL = try XCTUnwrap(URL(string: String(segment), relativeTo: variantURL))
        let (video, videoResponse) = try await URLSession.shared.data(from: segmentURL)
        XCTAssertEqual((videoResponse as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertNotNil(video.range(of: Data("moof".utf8)), "The output contains a fragmented MP4 segment.")

        let otherSessionURL = try XCTUnwrap(URL(string: "/unused/master.m3u8", relativeTo: playlist))
        let (_, otherResponse) = try await URLSession.shared.data(from: otherSessionURL)
        XCTAssertEqual((otherResponse as? HTTPURLResponse)?.statusCode, 404)
        #endif
    }
}
