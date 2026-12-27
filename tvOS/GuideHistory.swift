import Foundation

struct LivePlaybackHistory: Equatable, Sendable {
    let key: String
    let profile: Int
    let session: UUID
    let addToRecent: Bool
}

enum GuideHistory {
    enum Invalid: Error { case key, preferences }
    static func slot(_ name: String, profile: Int) -> String {
        profile > 1 ? name + "_p" + String(profile) : name
    }
    static func value(_ data: [String:Any], _ name: String, profile: Int) -> Any? {
        let raw = data[slot(name,profile:profile)]
        return (raw as? [String:Any])?["v"] ?? raw
    }
    static func recent(_ data: [String:Any], profile: Int) throws -> [String] {
        guard let raw = value(data,"recent",profile:profile) else { return [] }
        let rows: [String]
        if let array = raw as? [String] { rows = array }
        else if let text = raw as? String, text.isEmpty { rows = [] }
        else if let text = raw as? String,
                let array = try JSONSerialization.jsonObject(with:Data(text.utf8)) as? [String] { rows = array }
        else { throw Invalid.preferences }
        var seen = Set<String>()
        return Array(rows.filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(30))
    }
    static func updated(_ data: [String:Any], playback: LivePlaybackHistory) throws -> [String:Any] {
        var key = playback.key
        if let newline = key.firstIndex(of:"\n"), key[key.index(after:newline)...].hasPrefix("copy:") {
            key = String(key[..<newline])
        }
        guard !key.isEmpty, key.utf8.count <= 4096, playback.profile > 0 else { throw Invalid.key }
        let recent = try recent(data,profile:playback.profile)
        var result = data
        func wrapped(_ text: String) -> [String:Any] { ["t":"str","v":text] }
        if let last = value(data,"last_channel",profile:playback.profile) as? String, !last.isEmpty, last != key {
            result[slot("previous_channel",profile:playback.profile)] = wrapped(last)
        }
        result[slot("last_channel",profile:playback.profile)] = wrapped(key)
        if playback.addToRecent {
            let rows = Array(([key] + recent.filter { $0 != key }).prefix(30))
            result[slot("recent",profile:playback.profile)] = wrapped(String(decoding:try JSONSerialization.data(withJSONObject:rows),as:UTF8.self))
        }
        return result
    }
    static func includesInRecent(name: String, group: String) -> Bool {
        (group + " " + name).range(of:#"\bxxx\b|\badult\b|\bporn"#,options:[.regularExpression,.caseInsensitive]) == nil
    }
}
