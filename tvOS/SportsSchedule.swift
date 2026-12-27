import SwiftUI

struct SportsEventSettings: Codable, Equatable {
    var region: String
    var hiddenLeagues: [String] = []

    static let regions = [("US","United States"),("UK","United Kingdom"),("IE","Ireland"),("CA","Canada"),("AU","Australia & New Zealand"),("OTHER","Somewhere else")]
    static func deviceRegion(_ country: String = Locale.current.region?.identifier ?? "") -> String {
        let code = country.uppercased()
        return ["GB":"UK","NZ":"AU","PR":"US"][code] ?? (regions.contains { $0.0 == code } ? code : "OTHER")
    }
    func shown(_ league: SportsLeague) -> Bool {
        let regional = (league.regions ?? []).contains(region)
        return regional ? !hiddenLeagues.contains(league.id) : hiddenLeagues.contains("+" + league.id)
    }
    func active(_ leagues: [SportsLeague], followed: Set<String>) -> [SportsLeague] {
        leagues.filter { followed.contains($0.id) || shown($0) }
    }
    mutating func set(_ league: SportsLeague, on: Bool) {
        hiddenLeagues.removeAll { $0 == league.id || $0 == "+" + league.id }
        if !on && (league.regions ?? []).contains(region) { hiddenLeagues.append(league.id) }
        if on && !(league.regions ?? []).contains(region) { hiddenLeagues.append("+" + league.id) }
    }
    static func load(key: String) -> Self {
        guard let data = UserDefaults.standard.data(forKey:key), let value = try? JSONDecoder().decode(Self.self, from:data),
              regions.contains(where: { $0.0 == value.region }) else { return Self(region:deviceRegion()) }
        return value
    }
    func save(key: String) {
        if let data = try? JSONEncoder().encode(self) { UserDefaults.standard.set(data, forKey:key) }
    }
}

struct SportsSide {
    let id, name, record, logo, score, color: String
    init(_ row: Row) {
        let team = row["team"] as? Row ?? row["athlete"] as? Row ?? [:]
        id = team.text("id")
        name = [team.text("shortDisplayName"),team.text("displayName"),team.text("fullName")].first { !$0.isEmpty } ?? "Team"
        record = row.rows("records").first?.text("summary") ?? ""
        logo = team.text("logo").isEmpty ? team.rows("logos").first?.text("href") ?? "" : team.text("logo")
        score = (row["score"] as? Row)?.text("displayValue") ?? row.text("score")
        color = team.text("color")
    }
}

struct SportsEvent: Identifiable {
    let card: Card
    let leagueID, leagueName, sport, state: String
    let start: Date?
    let network: String
    let networks: [String]
    let home, away: SportsSide?
    var id: String { card.id }
    var orderedSides: [SportsSide] {
        SportsLeague.homeFirst(sport:sport) ? [home,away].compactMap { $0 } : [away,home].compactMap { $0 }
    }

    static func parse(_ feed: Row, league: SportsLeague, cards: [Card]) -> [Self] {
        let byID = Dictionary(cards.map { ($0.id,$0) }, uniquingKeysWith: { first,_ in first })
        let formatter = ISO8601DateFormatter()
        return feed.rows("events").compactMap { row in
            guard let card = byID[league.id+":"+row.text("id")], let competition = row.rows("competitions").first else { return nil }
            let sides = competition.rows("competitors")
            let pair = sides.count == 2
            let home = pair ? sides.first { $0.text("homeAway") == "home" } ?? sides.last : nil
            let away = pair ? sides.first { $0.text("homeAway") == "away" } ?? sides.first : nil
            let state = Self.state(row,competition:competition)
            let networks = competition.rows("broadcasts").flatMap { $0["names"] as? [String] ?? [] }
            return Self(card:card,leagueID:league.id,leagueName:league.short,sport:league.sport,state:state,
                        start:SportsEventDate.parse(row.text("date"),formatter:formatter),network:networks.joined(separator:", "),networks:networks,
                        home:home.map(SportsSide.init),away:away.map(SportsSide.init))
        }
    }
    static func state(_ event: Row, competition: Row) -> String {
        // Team schedules put status on the competition; scoreboards put it on the event.
        let status = (event["status"] as? Row)?["type"] as? Row
            ?? (competition["status"] as? Row)?["type"] as? Row ?? [:]
        let value = status.text("state")
        return value.isEmpty ? "pre" : value
    }
    static func filtered(_ events: [Self], sport: String, league: String) -> [Self] {
        let rank = ["in":0,"pre":1,"post":2]
        return events.filter { (sport == "all" || $0.sport == sport) && (league == "all" || $0.leagueID == league) }.sorted {
            let a = rank[$0.state] ?? 3, b = rank[$1.state] ?? 3
            if a != b { return a < b }
            return ($0.start ?? .distantFuture) < ($1.start ?? .distantFuture)
        }
    }
    static func page(_ events: [Self], index: Int) -> [Self] {
        let start = max(0,min(index,max(0,(events.count-1)/30))) * 30
        return Array(events.dropFirst(start).prefix(30))
    }
}

@MainActor final class SportsSchedule: ObservableObject {
    @Published var events: [SportsEvent] = []
    @Published var loading = false
    @Published var progress = ""
    @Published var updateIndex = 0
    private struct Cached { let until: Date; let events: [SportsEvent] }
    private var cache: [String:Cached] = [:]
    private var order: [String] = []
    private var scope = ""
    private var request = UUID()
    private var checked: [String:Date] = [:]
    private var selectedDay = ""

    func clear() {
        request = UUID()
        events = []
        loading = false
        progress = ""
        checked = [:]; selectedDay = ""
    }

    static func dayKey(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier:"en_US_POSIX")
        formatter.calendar = Calendar(identifier:.gregorian)
        formatter.dateFormat = "yyyyMMdd"
        return formatter.string(from:date)
    }

    static func due(_ leagues: [SportsLeague], events: [SportsEvent], checked: [String:Date], now: Date) -> [SportsLeague] {
        let fast = Set(events.filter { event in
            event.state == "in" || (event.state == "pre" && event.start.map { $0 >= now.addingTimeInterval(-900) && $0 <= now.addingTimeInterval(600) } == true)
        }.map(\.leagueID))
        return leagues.filter { $0.espnPath != nil && now.timeIntervalSince(checked[$0.id] ?? .distantPast) >= (fast.contains($0.id) ? 30 : 300) }
    }

    func refresh(account: Account, leagues: [SportsLeague], date: Date, now: Date = Date(),
                 fetch: (@MainActor (String) async throws -> Row)? = nil) async {
        guard !loading, scope == account.generation.uuidString + ":" + String(account.profile) else { return }
        guard selectedDay == Self.dayKey(date) else { await load(account:account,leagues:leagues,date:date,now:now,fetch:fetch); return }
        let due = Self.due(leagues,events:events,checked:checked,now:now)
        guard !due.isEmpty else { return }
        await load(account:account,leagues:due,date:date,force:true,preserve:true,now:now,fetch:fetch)
    }

    func load(account: Account, leagues: [SportsLeague], date: Date, force: Bool = false, preserve: Bool = false, now: Date = Date(),
              fetch: (@MainActor (String) async throws -> Row)? = nil) async {
        let token = UUID(), generation = account.generation, profile = account.profile
        request = token
        let currentScope = generation.uuidString + ":" + String(profile)
        let keeping = preserve && scope == currentScope && selectedDay == Self.dayKey(date)
        if scope != currentScope { cache = [:]; order = []; scope = currentScope }
        let day = Self.dayKey(date)
        selectedDay = day
        let feeds = leagues.filter { $0.espnPath != nil }
        var completed = 0, failures = 0, collected: [String:SportsEvent] = [:]
        if keeping { collected = Dictionary(events.map { ($0.id,$0) }, uniquingKeysWith:{ first,_ in first }) }
        else { events = []; checked = [:] }
        loading = true
        if !keeping { progress = "Loading events…" }
        defer { if request == token { loading = false } }
        func current() -> Bool { !Task.isCancelled && request == token && account.generation == generation && account.profile == profile }
        for offset in stride(from:0,to:feeds.count,by:2) {
            guard current() else { return }
            async let left = feed(feeds[offset], day:day, account:account, force:force, token:token, fetch:fetch)
            async let right: Result<[SportsEvent],Error>? = offset+1 < feeds.count ? feed(feeds[offset+1],day:day,account:account,force:force,token:token,fetch:fetch) : nil
            let first = await left, second = await right
            guard current() else { return }
            for (index,result) in [first,second].compactMap({ $0 }).enumerated() {
                completed += 1
                let league = feeds[offset+index]
                checked[league.id] = now
                switch result {
                case .success(let rows):
                    if !force { checked[league.id] = cache[day+":"+league.id]?.until.addingTimeInterval(-120) ?? now }
                    collected = collected.filter { $0.value.leagueID != league.id }
                    for row in rows { collected[row.id] = row }
                case .failure: failures += 1
                }
            }
            events = Array(collected.values)
            updateIndex += 1
            progress = keeping ? (failures > 0 ? "Some scores could not update. Retrying automatically." : "") : completed < feeds.count ? "Loading events… \(completed) of \(feeds.count) leagues" : failures > 0 ? "\(failures) league schedules could not load. Select Refresh to retry." : ""
        }
        if feeds.isEmpty { progress = "" }
    }

    private func feed(_ league: SportsLeague, day: String, account: Account, force: Bool, token: UUID,
                      fetch: (@MainActor (String) async throws -> Row)?) async -> Result<[SportsEvent],Error> {
        let key = day + ":" + league.id
        if !force, let entry = cache[key], entry.until > Date() { return .success(entry.events) }
        let scopeAtStart = scope
        do {
            try Task.checkCancellation()
            let path = "https://site.api.espn.com/apis/site/v2/sports/" + (league.espnPath ?? "") + "/scoreboard?dates=" + day + "&limit=1000" + (league.query ?? "")
            let data: Row
            if let fetch { data = try await fetch(path) } else { data = try await account.object(path) }
            try Task.checkCancellation()
            let rows = SportsEvent.parse(data,league:league,cards:account.sportsCards(data,league:league.id,matchSources:false))
            if scope == scopeAtStart && request == token {
                cache[key] = Cached(until:Date().addingTimeInterval(120),events:rows)
                order.removeAll { $0 == key }; order.append(key)
                var count = cache.values.reduce(0) { $0 + $1.events.count }
                while order.count > 96 || (count > 1500 && order.count > 1) {
                    let oldest = order.removeFirst()
                    count -= cache.removeValue(forKey:oldest)?.events.count ?? 0
                }
            }
            return .success(rows)
        } catch { return .failure(error) }
    }
}
