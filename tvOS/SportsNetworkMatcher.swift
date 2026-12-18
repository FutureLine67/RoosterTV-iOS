import Foundation

/// Android's broadcaster-name rules. Guide-time and custom-binding matches are separate.
struct SportsNetworkMatcher {
    private struct Rule {
        let phrases: [String]
        let excluded: [String]
        let any: Bool

        func matches(_ name: String) -> Bool {
            let hit = any ? phrases.contains { name.contains(" \($0) ") }
                          : phrases.allSatisfy { name.contains(" \($0) ") }
            return hit && !excluded.contains { name.contains(" \($0) ") }
        }
    }

    private let rules: [Rule]
    private static let generic: Set<String> = ["sports", "network", "tv", "channel", "the", "regional", "home", "plus"]
    private static let archived: Set<String> = ["replay", "replays", "classic", "vault", "encore", "highlights"]
    private static let banner = try! NSRegularExpression(pattern: #"([#=*~_▬━─•■◆★|\-])\1{2,}"#)

    private static func words(_ value: String) -> [String] {
        value.lowercased().replacingOccurrences(of:"+",with:" plus ")
            .components(separatedBy:CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
    }

    /// Prepared once per channel list when matching multiple followed-team games.
    static func channelName(_ value: String) -> String? {
        let tokens = words(value)
        guard archived.isDisjoint(with:tokens),
              banner.firstMatch(in:value,range:NSRange(value.startIndex...,in:value)) == nil else { return nil }
        let letters = value.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) }.count
        guard value.count < 6 || letters * 10 >= value.count * 4 else { return nil }
        return " " + tokens.joined(separator:" ") + " "
    }

    init(_ networks: [String]) {
        rules = networks.compactMap { value in
            let key = Self.words(value).joined(separator:" ")
            guard !key.isEmpty else { return nil }
            let aliases = SportsNetworkRules.aliases[key]
            let distinct = key.split(separator:" ").map(String.init).filter { $0.count >= 3 && !Self.generic.contains($0) }
            let phrases = aliases ?? (distinct.isEmpty ? (key.count >= 3 ? [key] : []) : distinct)
            guard !phrases.isEmpty else { return nil }
            return Rule(phrases:phrases,excluded:SportsNetworkRules.excluded[key] ?? [],any:aliases != nil)
        }
    }

    func matches(_ preparedChannelName: String) -> Bool {
        rules.contains { $0.matches(preparedChannelName) }
    }
}
