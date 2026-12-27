import Foundation
import Network
import Darwin

/// A session-scoped HTTP origin for AVPlayer and the receiver, which may fetch HLS itself.
@MainActor
final class AirPlaySegmentServer {
    private let directory: URL
    private let listener: NWListener
    private let address: String
    private let queue = DispatchQueue(label: "app.roostertv.airplay.segments")
    private let token = UUID().uuidString
    private var clients: [ObjectIdentifier: NWConnection] = [:]
    private var stopped = false
    private(set) var playlistURL: URL?
    private(set) var failed = false

    init(directory: URL) throws {
        guard let address = Self.localAddress() else { throw AirPlayStreamConversion.Failure.networkUnavailable }
        self.directory = directory
        self.address = address
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(address), port: .any)
        listener = try NWListener(using: parameters)
    }

    func start() {
        listener.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in self?.handle(state) }
        }
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self, !self.stopped, self.clients.count < 16 else {
                    connection.cancel()
                    return
                }
                self.accept(connection)
            }
        }
        listener.start(queue: queue)
    }

    func stop() {
        stopped = true
        listener.cancel()
        for connection in clients.values { connection.cancel() }
        clients.removeAll()
    }

    private func handle(_ state: NWListener.State) {
        guard !stopped else { return }
        switch state {
        case .ready:
            guard let port = listener.port else { failed = true; return }
            playlistURL = URL(string: "http://\(address):\(port.rawValue)/\(token)/master.m3u8")
        case .failed, .waiting:
            failed = true
        default:
            break
        }
    }

    private func accept(_ connection: NWConnection) {
        let id = ObjectIdentifier(connection)
        clients[id] = connection
        let directory = self.directory
        let prefix = "/\(token)/"
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                Task { @MainActor in self?.clients[id] = nil }
            default:
                break
            }
        }
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 15) { connection.cancel() }
        Self.readRequest(connection, data: Data(), directory: directory, prefix: prefix)
    }

    nonisolated private static func readRequest(_ connection: NWConnection, data: Data, directory: URL, prefix: String) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 8192) { chunk, _, done, error in
            var request = data
            if let chunk { request.append(chunk) }
            guard error == nil, request.count <= 8192 else { connection.cancel(); return }
            guard let end = request.range(of: Data("\r\n\r\n".utf8)) else {
                if done { connection.cancel() }
                else { readRequest(connection, data: request, directory: directory, prefix: prefix) }
                return
            }
            let requestLine = String(decoding: request[..<end.lowerBound], as: UTF8.self)
                .components(separatedBy: "\r\n")[0].split(separator: " ")
            guard requestLine.count == 3, requestLine[0] == "GET" || requestLine[0] == "HEAD",
                  requestLine[1].hasPrefix(prefix) else {
                respond(connection, status: "404 Not Found")
                return
            }
            let name = String(requestLine[1].dropFirst(prefix.count))
            let isPlaylist = name == "master.m3u8" || name.range(of: #"^media_[0-9]+\.m3u8$"#, options: .regularExpression) != nil
            guard isPlaylist || name.range(of: #"^(init-stream[0-9]+|chunk-stream[0-9]+-[0-9]+)\.m4s$"#, options: .regularExpression) != nil,
                  let media = try? Data(contentsOf: directory.appendingPathComponent(name), options: .mappedIfSafe) else {
                respond(connection, status: "404 Not Found")
                return
            }
            respond(connection, status: "200 OK", type: isPlaylist ? "application/vnd.apple.mpegurl" : "video/mp4",
                    data: media, head: requestLine[0] == "HEAD")
        }
    }

    nonisolated private static func respond(_ connection: NWConnection, status: String,
                                           type: String = "text/plain", data: Data = Data(), head: Bool = false) {
        let headers = "HTTP/1.1 \(status)\r\nContent-Type: \(type)\r\nContent-Length: \(data.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        connection.send(content: Data(headers.utf8), isComplete: head || data.isEmpty, completion: .contentProcessed { error in
            guard error == nil, !head, !data.isEmpty else { connection.cancel(); return }
            connection.send(content: data, isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
        })
    }

    private static func localAddress() -> String? {
        #if targetEnvironment(simulator)
        return "127.0.0.1"
        #else
        var addresses: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&addresses) == 0, let first = addresses else { return nil }
        defer { freeifaddrs(first) }
        for entry in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let value = entry.pointee
            guard String(cString: value.ifa_name) == "en0",
                  let address = value.ifa_addr, address.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                return String(cString: host)
            }
        }
        return nil
        #endif
    }
}
