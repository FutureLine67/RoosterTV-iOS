import SwiftUI

extension Account {
    func sportsCards(_ feed: Row, league: String, followed: Set<String>? = nil) -> [Card] {
        let excluded = Set(["REPLAY", "REPLAYS", "CLASSIC", "VAULT", "ENCORE", "HIGHLIGHTS"])
        let indexed = channels.filter { channel in
            let words = Set(channel.name.uppercased().components(separatedBy:.alphanumerics.inverted))
            return words.isDisjoint(with:excluded)
        }.map { ($0, $0.terms) }
        return feed.rows("events").compactMap { event in
            guard let match = event.rows("competitions").first else { return nil }
            let competitors = match.rows("competitors")
            if let followed, !competitors.contains(where: { followed.contains(($0["team"] as? Row)?.text("id") ?? "") }) { return nil }
            let networks = match.rows("broadcasts").flatMap { $0["names"] as? [String] ?? [] }
            let matches = indexed.filter { _, words in
                networks.contains { name in
                    let terms = Set(name.uppercased().components(separatedBy: .alphanumerics.inverted).filter { !$0.isEmpty })
                    return !terms.isEmpty && terms.isSubset(of: words)
                }
            }.map { $0.0 }
            let status = (event["status"] as? Row)?["type"] as? Row ?? [:]
            let state = status.text("state")
            let phase = state == "in" ? "Live" : state == "post" ? "Final" : "Upcoming"
            let start = ISO8601DateFormatter().date(from: event.text("date"))
            let when = start?.formatted(date: .abbreviated, time: .shortened) ?? ""
            let score = competitors.map { $0.text("score") }
            let shownScore = state != "pre" && score.count == 2 && score.allSatisfy { !$0.isEmpty } ? score.joined(separator: " – ") : ""
            return Card(id:league + ":" + event.text("id"), title:event.text("name"),
                        subtitle:([phase, when] + networks).filter { !$0.isEmpty }.joined(separator: " · "),
                        logo:matches.first?.logo ?? "", channels:matches, score:shownScore)
        }
    }
}

struct SportsEvents: View {
    @EnvironmentObject private var account: Account
    @Binding var hideScores: Bool
    @State private var leagues: [SportsLeague] = []
    @State private var selected = "football/nfl"
    @State private var day = 0
    @State private var revision = 0
    @State private var games: [Card] = []
    @State private var loading = true
    @State private var failure = ""
    private var date: Date { Calendar.current.date(byAdding: .day, value:day, to:Date()) ?? Date() }
    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            HStack {
                Picker("League", selection: $selected) {
                    ForEach(leagues) { league in Text(league.sport + " · " + league.name).tag(league.id) }
                }
                Button("Previous day") { day -= 1 }
                Button("Today") { day = 0 }
                Button("Next day") { day += 1 }
                Toggle("Hide Scores", isOn: $hideScores)
                Button("Refresh") { revision += 1 }
            }
            Text(date.formatted(date: .complete, time: .omitted))
            if loading { ProgressView() }
            if !failure.isEmpty { Text(failure) }
            if !loading && failure.isEmpty && games.isEmpty { Text("No events scheduled.") }
            Listings(cards:games, hideScores:hideScores)
        }.navigationTitle("All Events").task(id:"\(selected)-\(day)-\(revision)") {
            loading = true
            games = []
            failure = ""
            do {
                if leagues.isEmpty {
                    guard let url = Bundle.main.url(forResource:"sportsLeagues", withExtension:"json") else { throw Failure("League list unavailable.") }
                    leagues = try JSONDecoder().decode([SportsLeague].self, from:Data(contentsOf:url))
                        .filter { $0.id.range(of:"^[a-z.-]+/[a-z0-9.-]+$", options:[.regularExpression,.caseInsensitive]) != nil }
                }
                let formatter = DateFormatter()
                formatter.locale = Locale(identifier:"en_US_POSIX")
                formatter.dateFormat = "yyyyMMdd"
                let feed = try await account.object("https://site.api.espn.com/apis/site/v2/sports/" + selected + "/scoreboard?dates=" + formatter.string(from:date) + "&limit=50")
                try Task.checkCancellation()
                games = account.sportsCards(feed, league:selected)
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
            if !Task.isCancelled { loading = false }
        }
    }
}
