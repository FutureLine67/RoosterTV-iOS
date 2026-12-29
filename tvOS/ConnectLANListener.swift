import Foundation
import Network
import Security

@MainActor
final class ConnectLANListener {
    private var listener: NWListener?
    private var peerTask: Task<Void, Never>?
    private var peer: NWConnection?
    private let queue = DispatchQueue(label: "app.roostertv.connect.lan.listener")

    func start(
        identity: SecIdentity,
        label: String,
        address: IPv4Address,
        authenticate: @escaping (ConnectLANFrame) -> [String: Any]?,
        isAuthorized: @escaping (String) -> Bool,
        command: @escaping (ConnectLANFrame) async -> [String: Any],
        disconnect: @escaping (String) -> Void
    ) throws {
        stop()
        guard let localIdentity = sec_identity_create(identity) else { throw ConnectLANFrame.Failure.malformed }
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, localIdentity)
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv13)
        sec_protocol_options_set_max_tls_protocol_version(tls.securityProtocolOptions, .TLSv13)
        let parameters = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        parameters.prohibitedInterfaceTypes = [.cellular, .loopback, .other]
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(address), port: NWEndpoint.Port(integerLiteral: 47652))
        let listener = try NWListener(using: parameters)
        listener.service = NWListener.Service(
            name: label, type: "_roostertv-connect._tcp",
            txtRecord: NetService.data(fromTXTRecord: ["v": Data("1".utf8)])
        )
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self, self.listener === listener, self.peer == nil else {
                    connection.cancel()
                    return
                }
                self.peer = connection
                connection.start(queue: self.queue)
                self.peerTask = Task {
                    defer {
                        connection.cancel()
                        if self.peer === connection { self.peer = nil; self.peerTask = nil }
                    }
                    var controller: String?
                    defer { if let controller { disconnect(controller) } }
                    do {
                        let hello = try await Self.read(connection, sequence: 1, timeout: 5)
                        guard ["pair", "authenticate"].contains(hello.type),
                              let authorized = authenticate(hello),
                              let id = authorized["controllerId"] as? String, isAuthorized(id)
                        else { return }
                        controller = id
                        try await Self.send(connection, bytes: hello.reply(type: "authenticated", body: authorized))
                        var sequence = 2
                        while !Task.isCancelled {
                            let frame = try await Self.read(connection, sequence: sequence, timeout: 15)
                            guard isAuthorized(id) else { return }
                            let body = frame.type == "ping" ? [:] : await command(frame)
                            try await Self.send(connection, bytes: frame.reply(type: "result", body: body))
                            sequence += 1
                        }
                    } catch {
                        // The next authenticated connection can attach to the existing player.
                    }
                }
            }
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    func stop() {
        listener?.newConnectionHandler = nil
        listener?.cancel()
        listener = nil
        peer?.cancel()
        peerTask?.cancel()
    }

    private static func read(_ connection: NWConnection, sequence: Int, timeout: Int) async throws -> ConnectLANFrame {
        let timer = Task {
            do {
                try await Task.sleep(for: .seconds(timeout))
                connection.cancel()
            } catch {}
        }
        defer { timer.cancel() }
        let header = try await receive(connection, count: 4)
        let length = try ConnectLANFrame.payloadLength(header)
        return try ConnectLANFrame.decode(await receive(connection, count: length), expectedSequence: sequence)
    }

    private static func receive(_ connection: NWConnection, count: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { continuation in
            connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, error in
                if let data, data.count == count, error == nil { continuation.resume(returning: data) }
                else { continuation.resume(throwing: ConnectLANFrame.Failure.malformed) }
            }
        }
    }

    private static func send(_ connection: NWConnection, bytes: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            connection.send(content: bytes, completion: .contentProcessed { error in
                if let error { continuation.resume(throwing: error) }
                else { continuation.resume() }
            })
        }
    }
}
