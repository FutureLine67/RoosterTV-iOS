import SwiftUI

struct SportsLeague: Codable, Identifiable {
    let id, name, sport, short: String
}

private struct LeagueNetwork: Decodable {
    let id, name, sport: String
    let words, exclude: [String]
}

extension Account {
    func leagueNetworkCards() throws -> [Card] {
        guard let url = Bundle.main.url(forResource: "leagueNetworks", withExtension: "json") else {
            throw Failure("League networks unavailable.")
        }
        let networks = try JSONDecoder().decode([LeagueNetwork].self, from: Data(contentsOf: url))
        func normalized(_ value: String) -> String {
            let words = value.lowercased().replacingOccurrences(of: "+", with: " plus ")
                .components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
            return " " + words.joined(separator: " ") + " "
        }
        let excluded = ["replay", "replays", "24 7", "classic", "vault", "encore", "highlights"]
        let indexed = channels.map { ($0, normalized($0.name)) }
        return networks.map { network in
            let matches = indexed.filter { _, name in
                network.words.contains { name.contains(normalized($0)) } &&
                    !(network.exclude + excluded).contains { name.contains(normalized($0)) }
            }.map { $0.0 }
            return Card(id: network.id, title: network.name, subtitle: network.sport,
                        logo: matches.first?.logo ?? "", channels: matches)
        }
    }
}

extension Account {
    func followedTeams() async throws -> [Row] {
        if guest { return UserDefaults.standard.array(forKey: "guestSportsTeams") as? [Row] ?? [] }
        return try await object(backend + "/api/account/sports/follows?profile=\(profile)").rows("teams")
    }

    func setFollow(_ team: Row, followed: Bool) async throws {
        let session = generation
        let path = backend + "/api/account/sports/follows"
        let document: Row = guest ? [:] : try await object(path + "?profile=\(profile)")
        guard session == generation else { throw CancellationError() }
        if document["capped"] as? Bool == true { throw Failure("Manage your full team list on the account dashboard.") }
        let original = guest ? UserDefaults.standard.array(forKey: "guestSportsTeams") as? [Row] ?? [] : document.rows("teams")
        var teams = original.filter { $0.text("l") != team.text("l") || $0.text("id") != team.text("id") }
        if followed { teams.append(team) }
        if guest { UserDefaults.standard.set(teams, forKey: "guestSportsTeams") }
        else {
            _ = try await request(path, ["teams": teams, "profile": profile, "baseRevision": document["revision"] ?? 0], method: "PUT")
        }
    }

    func followedGames(_ teams: [Row]) async throws -> [Card] {
        var games: [Card] = []
        let byLeague = Dictionary(grouping: teams) { $0.text("l") }
        let indexed = channels.map { ($0, $0.terms) }
        for league in byLeague.keys.sorted() {
            try Task.checkCancellation()
            guard league.range(of: "^[a-zA-Z0-9.-]+/[a-zA-Z0-9.-]+$", options: .regularExpression) != nil else { continue }
            let feed = try await object("https://site.api.espn.com/apis/site/v2/sports/" + league + "/scoreboard")
            let ids = Set((byLeague[league] ?? []).map { $0.text("id") })
            for event in feed.rows("events") {
                guard let match = event.rows("competitions").first,
                      match.rows("competitors").contains(where: { ids.contains(($0["team"] as? Row)?.text("id") ?? "") }) else { continue }
                let networks = match.rows("broadcasts").flatMap { $0["names"] as? [String] ?? [] }
                let matches = indexed.filter { _, words in
                    networks.contains { name in
                        let terms = name.uppercased().components(separatedBy: .alphanumerics.inverted).filter { !$0.isEmpty }
                        return !terms.isEmpty && Set(terms).isSubset(of: words)
                    }
                }.map { $0.0 }
                let status = ((event["status"] as? Row)?["type"] as? Row)?.text("shortDetail") ?? ""
                games.append(Card(id: league + ":" + event.text("id"), title: event.text("name"),
                                  subtitle: ([status] + networks).filter { !$0.isEmpty }.joined(separator: " · "),
                                  logo: matches.first?.logo ?? "", channels: matches))
            }
        }
        return games
    }
}

struct SportsHub: View {
    @EnvironmentObject private var account: Account
    @State private var teams: [Row] = []
    @State private var games: [Card] = []
    @State private var reload = 0
    @State private var allGames = false
    @State private var loading = true
    @State private var error = ""
    var body: some View {
        VStack(alignment: .leading) {
            HStack {
                NavigationLink("League Networks") { SportsNetworks() }
                NavigationLink("Tables") { SportsTables() }
                NavigationLink("Follow Teams & Leagues") { SportsTeams(reload: $reload) }
                if !account.guest { Toggle("All games", isOn: $allGames) }
                Button("Refresh") { reload += 1 }
            }
            if !error.isEmpty { Text(error) }
            if loading { ProgressView() }
            else if !allGames && games.isEmpty {
                Text(teams.isEmpty ? "Choose a team to see its games." : "No games for your followed teams.")
            }
            Listings(cards: allGames ? account.sports : games)
        }.navigationTitle("Sports").task(id: "\(reload)-\(allGames)") {
            loading = true; error = ""
            do {
                if allGames { try await account.loadSports() }
                else {
                    let follows = try await account.followedTeams()
                    let rows = try await account.followedGames(follows)
                    try Task.checkCancellation()
                    teams = follows; games = rows
                }
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
            if !Task.isCancelled { loading = false }
        }
    }
}

private struct SportsNetworks: View {
    @EnvironmentObject var account: Account
    @State private var cards: [Card] = []
    @State private var failure = ""
    var body: some View {
        VStack {
            if !failure.isEmpty { Text(failure) }
            Listings(cards: cards)
        }.navigationTitle("League Networks").task(id: account.generation) {
            do { cards = try account.leagueNetworkCards() }
            catch { failure = error.localizedDescription }
        }
    }
}

private struct SportsTeams: View {
    @EnvironmentObject var account: Account
    @Binding var reload: Int
    @State private var leagues: [SportsLeague] = []
    @State private var selected = "football/nfl"
    @State private var page = 1
    @State private var more = false
    @State private var choices: [Row] = []
    @State private var follows: [Row] = []
    @State private var error = ""
    var body: some View {
        List {
            Picker("League", selection: $selected) {
                ForEach(leagues) { league in Text(league.sport + " · " + league.name).tag(league.id) }
            }.onChange(of: selected) { _, _ in page = 1 }
            if !error.isEmpty { Text(error) }
            ForEach(choices.indices, id: \.self) { index in
                let team = choices[index]
                let saved = follows.contains { $0.text("l") == selected && $0.text("id") == team.text("id") }
                Button((saved ? "✓ " : "") + team.text("n")) {
                    account.run {
                        try await account.setFollow(team, followed: !saved)
                        follows = try await account.followedTeams()
                        reload += 1
                    }
                }
            }
            if page > 1 { Button("Previous teams") { page -= 1 } }
            if more { Button("More teams") { page += 1 } }
        }.navigationTitle("Follow Teams & Leagues").task(id: "\(selected):\(page)") {
            error = ""; choices = []; more = false
            do {
                if leagues.isEmpty {
                    guard let url = Bundle.main.url(forResource: "sportsLeagues", withExtension: "json") else { throw Failure("League list unavailable.") }
                    leagues = try JSONDecoder().decode([SportsLeague].self, from: Data(contentsOf: url))
                }
                let saved = try await account.followedTeams()
                let data = try await account.object("https://site.api.espn.com/apis/site/v2/sports/" + selected + "/teams?limit=40&page=\(page)")
                try Task.checkCancellation()
                follows = saved
                let entries = data.rows("sports").first?.rows("leagues").first?.rows("teams") ?? []
                let league = leagues.first { $0.id == selected }
                choices = entries.compactMap { entry -> Row? in
                    guard let team = entry["team"] as? Row, !team.text("id").isEmpty else { return nil }
                    return ["l":selected, "s":league?.sport ?? "", "k":league?.short ?? "", "n":team.text("displayName"),
                            "id":team.text("id"), "a":team.text("abbreviation"), "logo":team.rows("logos").first?.text("href") ?? ""]
                }
                more = Int(data.text("pageCount")).map { page < $0 } ?? (entries.count == 40)
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }
}
