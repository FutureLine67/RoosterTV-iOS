import SwiftUI

@MainActor struct MySportsFixture: View {
    static let follows: [Row] = (1...9).map { ["l":$0 == 9 ? "hockey/nhl" : "baseball/mlb","id":String($0),"n":"Team \($0)"] }
    static let manyFollows: [Row] = (1...66).map { ["l":$0 == 66 ? "hockey/nhl" : "baseball/mlb","id":String($0),"n":"Team \($0)"] }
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
    static func seasonFeed(_ path: String) async throws -> Row {
        let original=try await feed(path)
        let template=(original["events"] as! [Row])[0]
        let formatter=ISO8601DateFormatter()
        var rows: [Row] = []
        for index in 0..<200 {
            var row=template
            row["id"]=template.text("id")+"-season-\(index)"
            let offset: Double=index == 0 ? -60 : index<100 ? 180*86400+Double(index)*60 : -180*86400-Double(index)*60
            row["date"]=formatter.string(from:Date().addingTimeInterval(offset))
            row["status"]=["type":["state":index == 0 ? "in" : index<100 ? "pre" : "post"]]
            rows.append(row)
        }
        return ["events":rows]
    }
    static func checkSeason() async throws {
        var calls=0
        let source=CalendarSportsDates(reader:{ path in calls += 1;return try await seasonFeed(path) })
        let team=CalendarTeam.targets(follows)[0]
        var ids=Set<String>()
        for start in stride(from:0,to:200,by:6) {
            let page=try await source.seasonPage(team,account:account,start:start)
            precondition(page.total == 200 && page.events.count<=6 && page.start == start)
            for event in page.events { precondition(ids.insert(event.id).inserted) }
            if start == 198 { precondition(page.events.allSatisfy { ($0.start ?? .distantFuture)<Date().addingTimeInterval(-120*86400) }) }
        }
        precondition(ids.count == 200 && calls == 68)
        _=try await source.seasonPage(team,account:account,start:198)
        precondition(calls == 68,"Latest compact page must be cached")
        _=try await source.seasonPage(team,account:account,start:0)
        precondition(calls == 70,"Older than sixteen pages must be evicted")
        let calendar=try await source.events(team,account:account)
        precondition(calendar.events.count == 1,"Calendar keeps its original window")
        var failures=0
        let failed=CalendarSportsDates(reader:{ _ in failures += 1;throw Failure("Fixture failure") })
        for _ in 0..<2 {
            do { _=try await failed.seasonPage(team,account:account);preconditionFailure("Failed page accepted") } catch { }
        }
        precondition(failures == 2,"Failures must not be cached")
    }
    static func checkAllFollows() async throws {
        let raw=manyFollows+[manyFollows[0],["l":"baseball/mlb","id":"../invalid","n":"Invalid"]]
        precondition(CalendarTeam.targets(raw).count == 32,"Calendar retains its loading bound")
        var calls=0,active=0,peak=0
        let source=CalendarSportsDates(reader:{ path in
            calls += 1;active += 1;peak=max(peak,active)
            await Task.yield()
            defer { active -= 1 }
            return try await feed(path)
        })
        let store=MySportsStore()
        await store.load(account:account,follows:raw,source:source)
        precondition(store.teams.count == 66 && calls == 132 && peak == 1)
        precondition(store.events.count == 500 && store.warning.isEmpty)
        let last=store.teams.last!
        precondition(last.teamID == "66" && last.league.sport == "Hockey")
        let late=try await source.seasonPage(last,account:account)
        precondition(late.total == 13 && late.events.count == 6)
        precondition(late.events.allSatisfy { MySportsStore.matches($0,team:last) })
        precondition(Set(store.teams.map(\.id)).count == 66)
        await store.load(account:account,follows:[manyFollows.last!],source:source,force:true)
        _=try await source.seasonPage(last,account:account)
        precondition(calls == 138,"Refresh invalidates the visible season page too")
    }
    var body: some View {
        NavigationStack {
            if checked {
                if ProcessInfo.processInfo.environment["MY_SPORTS_MODE"] == "season" {
                    MySportsSeasonRow(team:CalendarTeam.targets(Self.follows)[0],games:[],hideScores:false).padding(48)
                } else if ProcessInfo.processInfo.environment["MY_SPORTS_MODE"] == "late" {
                    MySportsSeasonRow(team:CalendarTeam.targets(Self.manyFollows,limit:nil).last!,games:[],hideScores:false).padding(48)
                } else { SportsHub().padding(36) }
            } else { ProgressView() }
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
            do { try await Self.checkSeason();try await Self.checkAllFollows() } catch { preconditionFailure("Season/follow checks: \(error)") }
            try? Data("117 overview games; 9 teams; 200-game season pages; cache eviction; Calendar window; 66 follows; 500 overview bound; serial overview reads; late-team six-game page; exact team identity; owner and cancellation passed".utf8).write(to:FileManager.default.temporaryDirectory.appendingPathComponent("my-sports-models.txt"))
            checked=true
        }
    }
}
