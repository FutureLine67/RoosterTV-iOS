import SwiftUI

@MainActor struct MySportsFixture: View {
    static let follows: [Row] = (1...9).map { ["l":$0 == 9 ? "hockey/nhl" : "baseball/mlb","id":String($0),"n":"Team \($0)"] }
    static let account: Account = {
        let value=Account();value.guest=true;value.profile=91
        UserDefaults.standard.set(follows,forKey:"guestSportsTeams")
        value.channels=[Channel(id:"fox",name:"KTVI FOX",logo:"",guide:"",playlist:"fixture",stream:"",direct:URL(string:"https://example.test/live.m3u8"))]
        return value
    }()
    @State private var checked=false
    static func feed(_ path: String) async throws -> Row {
        let id=String(path.components(separatedBy:"/teams/").last?.split(separator:"/").first ?? "1")
        let formatter=ISO8601DateFormatter()
        let rows: [Row]=(0..<13).map { index in
            let home: Row=["homeAway":"home","score":"10","team":["id":id,"displayName":"Team \(id)","shortDisplayName":"Team \(id)","color":"a51c30"]]
            let away: Row=["homeAway":"away","score":"7","team":["id":"99","displayName":"Visitor","shortDisplayName":"Visitor","color":"164f93"]]
            let competition: Row=["competitors":[away,home],"broadcasts":[["names":["FOX"]]],"status":["type":["state":index == 0 ? "in" : "pre"]]]
            return ["id":id+"-"+String(index),"date":formatter.string(from:Date().addingTimeInterval(index == 0 ? -600 : 95*86400+Double(index)*3600)),"competitions":[competition]]
        }
        return ["events":rows]
    }
    static var standings: Row {
        var ids=["99"]
        for index in 1...9 { ids.append(String(index)) }
        var entries: [Row] = []
        for id in ids {
            let name=id == "99" ? "Visitor" : "Team " + id
            let team: Row=["id":id,"displayName":name]
            let wins: Row=["name":"wins","abbreviation":"W","displayValue":"9"]
            let losses: Row=["name":"losses","abbreviation":"L","displayValue":"2"]
            let stats: [Row]=[wins,losses]
            let entry: Row=["team":team,"stats":stats]
            entries.append(entry)
        }
        return ["name":"League","standings":["entries":entries]]
    }
    var body: some View {
        NavigationStack {
            if checked { SportsHub().padding(36) } else { ProgressView() }
        }.environmentObject(Self.account).preferredColorScheme(.dark).task {
            var calls=0
            let source=CalendarSportsDates(reader:{ path in calls += 1;return try await Self.feed(path) })
            let store=MySportsStore()
            await store.load(account:Self.account,follows:Self.follows,source:source)
            precondition(store.teams.count == 9 && store.events.count == 117 && calls == 18)
            precondition(store.events.prefix(9).allSatisfy { $0.state == "in" })
            precondition(store.events.contains { ($0.start ?? .distantPast)>Date().addingTimeInterval(90*86400) })
            for team in store.teams { precondition(store.events.filter { MySportsStore.matches($0,team:team) }.count == 13) }
            await store.load(account:Self.account,follows:Self.follows,source:source)
            precondition(calls == 18,"Public schedule cache must be reused")
            let stale=MySportsStore()
            let changed=CalendarSportsDates(reader:{ path in Self.account.profile=92;return try await Self.feed(path) })
            await stale.load(account:Self.account,follows:Self.follows,source:changed)
            precondition(stale.events.isEmpty && !stale.belongs(to:Self.account),"Old-owner schedules must not publish or display")
            Self.account.profile=91
            let cancelled=MySportsStore()
            let delayed=CalendarSportsDates(reader:{ path in try await Task.sleep(for:.milliseconds(200));return try await Self.feed(path) })
            let work=Task { await cancelled.load(account:Self.account,follows:Self.follows,source:delayed) }
            try? await Task.sleep(for:.milliseconds(20));work.cancel();await work.value
            precondition(cancelled.events.isEmpty)
            try? Data("117 games; 9 teams; next-season dates; exact team identity; cache; owner and cancellation passed".utf8).write(to:FileManager.default.temporaryDirectory.appendingPathComponent("my-sports-models.txt"))
            checked=true
        }
    }
}
