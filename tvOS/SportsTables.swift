import SwiftUI

struct StandingStat: Identifiable {
    let id, label, value: String
}

struct StandingTeam: Identifiable {
    let id, name: String
    let stats: [StandingStat]
    var record: String {
        stats.filter { ["wins", "losses", "ties", "points", "winPercent"].contains($0.id) }
            .map { $0.label + " " + $0.value }.joined(separator: "   ")
    }
}

struct StandingGroup: Identifiable {
    let id, name: String
    let teams: [StandingTeam]

    static func parse(_ data: Row, league: String) -> [StandingGroup] {
        var pending = [data]
        var groups: [StandingGroup] = []
        var index = 0
        while index < pending.count {
            let node = pending[index]
            index += 1
            pending.append(contentsOf: node.rows("children"))
            let entries = (node["standings"] as? Row)?.rows("entries") ?? []
            let teams = entries.enumerated().compactMap { offset, entry -> StandingTeam? in
                guard let team = entry["team"] as? Row ?? entry["athlete"] as? Row else { return nil }
                var seen = Set<String>()
                let stats = entry.rows("stats").compactMap { stat -> StandingStat? in
                    let key = stat.text("name")
                    guard !key.isEmpty, seen.insert(key).inserted else { return nil }
                    let label = stat.text("abbreviation")
                    let value = stat.text("displayValue")
                    return StandingStat(id:key, label:label.isEmpty ? stat.text("displayName") : label,
                                        value:value.isEmpty ? stat.text("value") : value)
                }
                let name = team.text("displayName")
                let id = team.text("id")
                return StandingTeam(id:id.isEmpty ? String(offset) : id,
                                    name:name.isEmpty ? team.text("fullName") : name, stats:stats)
            }
            if !teams.isEmpty {
                let name = node.text("name")
                groups.append(StandingGroup(id:String(groups.count), name:name.isEmpty ? league : name, teams:teams))
            }
        }
        return groups
    }
}

struct SportsTables: View {
    @EnvironmentObject private var account: Account
    @State private var leagues: [SportsLeague] = []
    @State private var selected = "football/nfl"
    @State private var groups: [StandingGroup] = []
    @State private var group = "0"
    @State private var page = 0
    @State private var revision = 0
    @State private var loading = true
    @State private var failure = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            HStack {
                Picker("League", selection: $selected) {
                    ForEach(leagues) { league in Text(league.sport + " · " + league.name).tag(league.id) }
                }
                if groups.count > 1 {
                    Picker("Group", selection: $group) {
                        ForEach(groups) { item in Text(item.name).tag(item.id) }
                    }.onChange(of: group) { _, _ in page = 0 }
                }
                Button("Refresh") { revision += 1 }
            }
            if loading { ProgressView() }
            if !failure.isEmpty { Text(failure) }
            if let current = groups.first(where: { $0.id == group }) {
                List {
                    ForEach(Array(current.teams.dropFirst(page * 30).prefix(30))) { team in
                        NavigationLink {
                            List(team.stats) { stat in
                                HStack { Text(stat.label); Spacer(); Text(stat.value) }
                            }.navigationTitle(team.name)
                        } label: {
                            HStack { Text(team.name); Spacer(); Text(team.record).font(.caption) }
                        }
                    }
                    if page > 0 { Button("Previous teams") { page -= 1 } }
                    if (page + 1) * 30 < current.teams.count { Button("More teams") { page += 1 } }
                }
            }
        }.navigationTitle("Tables").task(id: "\(selected)-\(revision)") {
            loading = true
            failure = ""
            groups = []
            group = "0"
            page = 0
            do {
                if leagues.isEmpty {
                    guard let url = Bundle.main.url(forResource: "sportsLeagues", withExtension: "json") else { throw Failure("League list unavailable.") }
                    leagues = try JSONDecoder().decode([SportsLeague].self, from: Data(contentsOf: url)).filter { $0.espnPath != nil }
                        .filter { $0.id.range(of: "^[a-z.-]+/[a-z0-9.-]+$", options: [.regularExpression, .caseInsensitive]) != nil }
                }
                let divisionLeagues = ["football/nfl", "basketball/nba", "hockey/nhl", "baseball/mlb"]
                let suffix = divisionLeagues.contains(selected) ? "?level=3" : ""
                let data = try await account.object("https://site.api.espn.com/apis/v2/sports/" + selected + "/standings" + suffix)
                try Task.checkCancellation()
                groups = StandingGroup.parse(data, league:leagues.first { $0.id == selected }?.name ?? selected)
                if groups.isEmpty { failure = "No standings available for this league." }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
            if !Task.isCancelled { loading = false }
        }
    }
}
