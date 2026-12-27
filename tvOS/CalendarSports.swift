import Foundation
import Combine

struct CalendarTeam: Identifiable {
    let id, teamID, name, poster: String
    let league: SportsLeague
    var seed: CalendarSeed { CalendarSeed(id:id,type:"game",name:name,poster:poster,background:"",reason:"Following team") }
    static func targets(_ rows: [Row], leagues: [String:SportsLeague] = SportsLeague.byID, limit: Int? = 32) -> [Self] {
        var seen=Set<String>(),output: [Self] = []
        for row in rows {
            guard let league=leagues[row.text("l")],league.espnPath != nil else { continue }
            let team=row.text("id").isEmpty ? row.text("a") : row.text("id")
            guard team.range(of:"^[A-Za-z0-9_-]{1,20}$",options:.regularExpression) != nil else { continue }
            let key="team|\(league.id)|\(team)"
            guard seen.insert(key).inserted else { continue }
            if let limit,output.count>=max(0,limit) { break }
            output.append(Self(id:key,teamID:team,name:row.text("n"),poster:row.text("logo"),league:league))
        }
        return output
    }
}

@MainActor final class CalendarSportsDates {
    static let shared=CalendarSportsDates()
    typealias Reader = (String) async throws -> Row
    private let reader: Reader?
    private struct Cached { let at: Date; let events: [SportsEvent] }
    private var cache: [String:Cached] = [:]
    private var order: [String] = []
    struct SeasonPage { let start, total: Int; let events: [SportsEvent] }
    private var seasonPages: [String:(at:Date,page:SeasonPage)] = [:]
    private var seasonOrder: [String] = []
    init(reader: Reader? = nil) { self.reader=reader }
    func invalidateSeasonPages() { seasonPages.removeAll();seasonOrder.removeAll() }
    static func decode(_ data: Data) throws -> Row {
        guard data.count<=4*1024*1024 else { throw Failure("Team schedule unavailable.") }
        return try JSONSerialization.jsonObject(with:data) as? Row ?? [:]
    }
    private func read(_ path: String) async throws -> Row {
        try Task.checkCancellation()
        if let reader { return try await reader(path) }
        guard let url=URL(string:"https://site.api.espn.com/apis/site/v2/sports/"+path) else { throw Failure("Invalid team schedule.") }
        var request=URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData,timeoutInterval:20)
        request.httpShouldHandleCookies=false
        let (data,response)=try await URLSession.shared.data(for:request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw Failure("Team schedule unavailable.") }
        return try Self.decode(data)
    }
    func seasonPage(_ team: CalendarTeam, account: Account, start: Int = 0, now: Date = .now, force: Bool = false) async throws -> SeasonPage {
        try Task.checkCancellation()
        let requested=max(0,start/6*6),prefix=team.id+"|",key=prefix+String(requested)
        if force {
            seasonPages=seasonPages.filter { !$0.key.hasPrefix(prefix) }
            seasonOrder.removeAll { $0.hasPrefix(prefix) }
        }
        if let saved=seasonPages[key],now.timeIntervalSince(saved.at)<600 {
            seasonOrder.removeAll { $0 == key };seasonOrder.append(key)
            return saved.page
        }
        guard let path=team.league.espnPath,path.range(of:"^[A-Za-z0-9.-]+/[A-Za-z0-9.-]+$",options:.regularExpression) != nil,
              team.teamID.range(of:"^[A-Za-z0-9_-]{1,20}$",options:.regularExpression) != nil else { throw Failure("Team schedule unavailable.") }
        var found: [String:SportsEvent] = [:]
        for suffix in ["","?fixture=true"] {
            let feed=try await read(path+"/teams/"+team.teamID+"/schedule"+suffix)
            try Task.checkCancellation()
            let cards=account.sportsCards(feed,league:team.league.id,followed:[team.teamID],matchSources:false)
            for event in SportsEvent.parse(feed,league:team.league,cards:cards) {
                if event.start != nil { found[event.id]=event }
            }
        }
        let events=MySportsStore.ordered(Array(found.values))
        let first=min(requested,max(0,(events.count-1)/6*6))
        let page=SeasonPage(start:first,total:events.count,events:Array(events.dropFirst(first).prefix(6)))
        try Task.checkCancellation()
        seasonPages[key]=(now,page);seasonOrder.removeAll { $0 == key };seasonOrder.append(key)
        while seasonOrder.count>16 { seasonPages.removeValue(forKey:seasonOrder.removeFirst()) }
        return page
    }
    func events(_ team: CalendarTeam, account: Account, now: Date = .now, force: Bool = false) async throws -> (events: [SportsEvent], failed: Bool) {
        if !force,let saved=cache[team.id],now.timeIntervalSince(saved.at)<600 { return (saved.events,false) }
        guard let path=team.league.espnPath,path.range(of:"^[A-Za-z0-9.-]+/[A-Za-z0-9.-]+$",options:.regularExpression) != nil else { return ([],false) }
        var output: [String:SportsEvent] = [:],failed=false
        for suffix in ["","?fixture=true"] {
            try Task.checkCancellation()
            do {
                let feed=try await read(path+"/teams/"+team.teamID+"/schedule"+suffix)
                let cards=account.sportsCards(feed,league:team.league.id,followed:[team.teamID],matchSources:false)
                for event in SportsEvent.parse(feed,league:team.league,cards:cards) { output[event.id]=event }
            } catch { if Task.isCancelled { throw CancellationError() };failed=true }
        }
        try Task.checkCancellation()
        let from=Calendar.current.date(byAdding:.day,value:-30,to:now) ?? now
        let to=Calendar.current.date(byAdding:.day,value:120,to:now) ?? now
        let events=Array(output.values.filter { $0.start.map { $0>=from && $0<=to } ?? false }.sorted { ($0.start ?? .distantFuture)<($1.start ?? .distantFuture) }.prefix(150))
        if !failed {
            cache[team.id]=Cached(at:now,events:events);order.removeAll { $0 == team.id };order.append(team.id)
            while order.count>16 { cache.removeValue(forKey:order.removeFirst()) }
        }
        return (events,failed)
    }
}

@MainActor final class CalendarSportsStore: ObservableObject {
    @Published var entries: [CalendarRelease] = []
    @Published var following: [CalendarSeed] = []
    @Published var loading=false
    @Published var warning=""
    private var request=UUID()
    func load(account: Account,source: CalendarSportsDates? = nil,force: Bool = false) async {
        let source=source ?? CalendarSportsDates.shared
        let scope=CalendarFeedStore.key(account),token=UUID();request=token
        entries=[];following=[];warning="";loading=true
        defer { if request == token { loading=false } }
        func owned() -> Bool { !Task.isCancelled && request == token && CalendarFeedStore.key(account) == scope }
        do {
            let raw=try await account.followedTeams()
            guard owned() else { return }
            let teams=CalendarTeam.targets(raw);following=teams.map(\.seed)
            var events: [String:SportsEvent] = [:],failures=0
            for team in teams {
                guard owned() else { return }
                let result=try await source.events(team,account:account,force:force)
                guard owned() else { return }
                if result.failed { failures += 1 }
                for event in result.events { events[event.id]=event }
                let sorted=events.values.sorted { ($0.start ?? .distantFuture)<($1.start ?? .distantFuture) }
                entries=sorted.prefix(500).map { event in
                    CalendarRelease(id:"game|"+event.id,contentID:event.id,type:"game",name:event.card.title,title:event.start?.formatted(date:.omitted,time:.shortened) ?? "",
                        poster:event.orderedSides.first?.logo ?? "",background:"",network:event.network,summary:event.card.subtitle,
                        channelKey:account.sportsChannels(event.networks).first?.calendarKey ?? "",date:event.start,tags:[event.leagueName],game:event)
                }
                if events.count>500 { events=Dictionary(sorted.prefix(500).map { ($0.id,$0) },uniquingKeysWith:{first,_ in first}) }
            }
            if failures>0 { warning="Some team schedules could not load. Refresh to try again." }
        } catch { if owned() { warning="Team schedules could not load. Refresh to try again." } }
    }
}
