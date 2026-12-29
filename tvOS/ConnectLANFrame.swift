import Foundation

struct ConnectLANFrame {
    static let maximumPayload = 65_536

    let type: String
    let requestId: String
    let sequence: Int
    let body: [String: Any]

    enum Failure: Error { case malformed }

    static func payloadLength(_ header: Data) throws -> Int {
        guard header.count == 4 else { throw Failure.malformed }
        let count = header.reduce(0) { ($0 << 8) | Int($1) }
        guard (1...maximumPayload).contains(count) else { throw Failure.malformed }
        return count
    }

    static func decode(_ payload: Data, expectedSequence: Int) throws -> Self {
        guard (1...maximumPayload).contains(payload.count),
              String(data: payload, encoding: .utf8) != nil,
              let object = try JSONSerialization.jsonObject(with: payload) as? [String: Any],
              object["v"] as? Int == 1,
              object["seq"] as? Int == expectedSequence,
              let type = object["type"] as? String, !type.isEmpty, type.utf8.count <= 32,
              let request = object["requestId"] as? String, !request.isEmpty, request.utf8.count <= 128,
              let body = object["body"] as? [String: Any]
        else { throw Failure.malformed }
        return Self(type: type, requestId: request, sequence: expectedSequence, body: body)
    }

    func reply(type: String, body: [String: Any]) throws -> Data {
        let payload = try JSONSerialization.data(withJSONObject: [
            "v": 1, "type": type, "seq": sequence, "requestId": requestId, "body": body
        ])
        guard (1...Self.maximumPayload).contains(payload.count) else { throw Failure.malformed }
        var length = UInt32(payload.count).bigEndian
        var encoded = withUnsafeBytes(of: &length) { Data($0) }
        encoded.append(payload)
        return encoded
    }
}
