import SwiftUI

struct SportsLeague: Codable, Identifiable {
    let id, name, sport, short: String
    let espnPath: String?
    let regions: [String]?
    let query: String?
    var homeFirst: Bool { Self.homeFirst(sport:sport) }
    static func homeFirst(sport: String) -> Bool {
        ["Football", "Rugby", "Cricket", "Aussie Rules", "Handball"].contains(sport)
    }
    static let byID = Dictionary(((try? bundled()) ?? []).map { ($0.id,$0) }, uniquingKeysWith: { first,_ in first })

    static func bundled() throws -> [SportsLeague] {
        guard let url = Bundle.main.url(forResource:"sportsLeagues", withExtension:"json") else { throw Failure("League list unavailable.") }
        return try JSONDecoder().decode([SportsLeague].self, from:Data(contentsOf:url))
    }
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
        for league in byLeague.keys.sorted() {
            try Task.checkCancellation()
            guard league.range(of: "^[a-zA-Z0-9.-]+/[a-zA-Z0-9.-]+$", options: .regularExpression) != nil else { continue }
            let feed = try await object("https://site.api.espn.com/apis/site/v2/sports/" + league + "/scoreboard")
            let ids = Set((byLeague[league] ?? []).map { $0.text("id") })
            games.append(contentsOf:sportsCards(feed, league:league, followed:ids))
        }
        return games
    }
}

struct SportsHub: View {
    @EnvironmentObject private var account: Account
    @State private var teams: [Row] = []
    @State private var games: [Card] = []
    @State private var reload = 0
    @State private var hideScores = false
    @State private var loading = true
    @State private var error = ""
    @State private var tab = "my"
    @State private var allRevision = 0
    init(initialTab: String = "my") { _tab = State(initialValue:initialTab) }
    var body: some View {
        VStack(alignment: .leading) {
            HStack {
                SportsPill(title:"My Sports",selected:tab == "my",focusInitially:tab == "my") { tab = "my" }
                SportsPill(title:"All Events",selected:tab == "all",focusInitially:tab == "all") { tab = "all" }
                SportsPill(title:"Tables",selected:tab == "tables") { tab = "tables" }
                SportsPill(title:"League Networks",selected:tab == "networks") { tab = "networks" }
                Spacer()
                if tab == "my" || tab == "all" {
                    SportsIcon(title:hideScores ? "Show Scores" : "Hide Scores",symbol:hideScores ? "eye.slash" : "eye") { hideScores.toggle() }
                    SportsIcon(title:"Refresh",symbol:"arrow.clockwise") { if tab == "all" { allRevision += 1 } else { reload += 1 } }
                }
            }
            if tab == "my" {
                HStack {
                    NavigationLink("Follow Teams & Leagues") { SportsTeams(reload: $reload) }
                }
                if !error.isEmpty { Text(error) }
                if loading { ProgressView() }
                else if games.isEmpty {
                    Text(teams.isEmpty ? "Choose a team to see its games." : "No games for your followed teams.")
                }
                Listings(cards:games, hideScores:hideScores)
            } else if tab == "all" {
                SportsEvents(hideScores:$hideScores,revision:$allRevision)
            } else if tab == "tables" {
                SportsTables()
            } else {
                SportsNetworks()
            }
        }.navigationTitle("").background(Color(white:0.065).ignoresSafeArea()).tint(.white)
        .onChange(of:hideScores) { _, value in
            UserDefaults.standard.set(value, forKey:"sportsHideScores-" + String(account.profile))
        }
        .task(id:"\(tab)-\(reload)-\(account.generation)-\(account.profile)") {
            hideScores = UserDefaults.standard.bool(forKey:"sportsHideScores-" + String(account.profile))
            guard tab == "my" else { return }
            loading = true; error = ""
            do {
                let follows = try await account.followedTeams()
                let rows = try await account.followedGames(follows)
                try Task.checkCancellation()
                teams = follows; games = rows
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
                    leagues = try JSONDecoder().decode([SportsLeague].self, from: Data(contentsOf: url)).filter { $0.espnPath != nil }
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
