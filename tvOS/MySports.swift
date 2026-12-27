import SwiftUI

@MainActor final class MySportsStore: ObservableObject {
    @Published var teams: [CalendarTeam] = []
    @Published var events: [SportsEvent] = []
    @Published private(set) var readyScope = ""
    @Published var loading = false
    @Published var warning = ""
    private var request = UUID()
    nonisolated static func ordered(_ events: [SportsEvent]) -> [SportsEvent] {
        func phase(_ event: SportsEvent) -> Int { event.state == "in" ? 0 : event.state == "post" ? 2 : 1 }
        return events.sorted {
            if phase($0) != phase($1) { return phase($0)<phase($1) }
            return $0.state == "post" ? ($0.start ?? .distantPast)>($1.start ?? .distantPast) : ($0.start ?? .distantFuture)<($1.start ?? .distantFuture)
        }
    }
    nonisolated static func matches(_ event: SportsEvent, team: CalendarTeam) -> Bool {
        event.leagueID == team.league.id && [event.home?.id,event.away?.id].contains(team.teamID)
    }
    func belongs(to account: Account) -> Bool { readyScope == CalendarFeedStore.key(account) }
    func load(account: Account, follows: [Row]? = nil, source: CalendarSportsDates? = nil, force: Bool = false) async {
        let source=source ?? CalendarSportsDates.shared
        if force { source.invalidateSeasonPages() }
        let scope=CalendarFeedStore.key(account),token=UUID();request=token
        readyScope=scope;teams=[];events=[];warning="";loading=true
        defer { if request == token { loading=false } }
        func current() -> Bool { !Task.isCancelled && request == token && CalendarFeedStore.key(account) == scope }
        do {
            let raw: [Row]
            if let follows { raw=follows } else { raw=try await account.followedTeams() }
            guard current() else { return }
            teams=CalendarTeam.targets(raw,limit:nil)
            var found: [String:SportsEvent] = [:],failures=0
            for team in teams {
                guard current() else { return }
                let result=try await source.events(team,account:account,force:force)
                guard current() else { return }
                if result.failed { failures += 1 }
                for event in result.events { found[event.id]=event }
                events=Array(Self.ordered(Array(found.values)).prefix(500))
                found=Dictionary(events.map { ($0.id,$0) },uniquingKeysWith:{ first,_ in first })
            }
            if failures>0 { warning="Some team schedules could not load. Refresh to retry." }
        } catch { if current() { warning=error.localizedDescription } }
    }
}

struct MySportsTeams: View {
    @ObservedObject var store: MySportsStore
    let hideScores: Bool
    var revision=0
    @State private var sport="all"
    @State private var teamPage=0
    @State private var starts: [String:Int] = [:]
    private var teams: [CalendarTeam] { store.teams.filter { sport == "all" || $0.league.sport == sport } }
    private var currentTeamPage: Int { min(max(0,teamPage),max(0,(teams.count-1)/8)) }
    private var events: [SportsEvent] { store.events.filter { sport == "all" || $0.sport == sport } }
    private var upcoming: [SportsEvent] { events.filter { $0.state != "post" } }
    private var hero: SportsEvent? { upcoming.first ?? events.first }
    var body: some View {
        ScrollView {
            LazyVStack(alignment:.leading,spacing:24) {
                ScrollView(.horizontal) {
                    HStack {
                        SportsPill(title:"All sports",selected:sport == "all") { sport="all";teamPage=0 }
                        ForEach(Array(Set(store.teams.map { $0.league.sport })).sorted(),id:\.self) { value in
                            SportsPill(title:value,selected:sport == value) { sport=value;teamPage=0 }
                        }
                    }
                }
                if let hero {
                    HStack(alignment:.top,spacing:24) {
                        MySportsTile(event:hero,hideScores:hideScores,large:true).frame(maxWidth:.infinity)
                        MySportsStandings(event:hero,revision:revision).frame(maxWidth:.infinity,alignment:.topLeading)
                    }
                }
                if !upcoming.isEmpty { gameRow("Live & Upcoming",key:"upcoming",games:upcoming) }
                ForEach(Array(teams.dropFirst(currentTeamPage*8).prefix(8))) { team in
                    MySportsSeasonRow(team:team,games:events.filter { MySportsStore.matches($0,team:team) },hideScores:hideScores,revision:revision)
                }
                HStack {
                    if currentTeamPage>0 { SportsPill(title:"Previous teams") { teamPage=currentTeamPage-1 } }
                    if teams.count>8 { Text("Teams page \(currentTeamPage+1) of \((teams.count+7)/8)").font(.system(size:20)) }
                    if (currentTeamPage+1)*8<teams.count { SportsPill(title:"More teams") { teamPage=currentTeamPage+1 } }
                }
            }.padding(8)
        }.onChange(of:store.loading) { _, loading in
            if !loading && sport != "all" && !store.teams.contains(where:{ $0.league.sport == sport }) { sport="all";teamPage=0 }
        }
    }
    private func gameRow(_ title: String,key: String,games: [SportsEvent]) -> some View {
        let start=min(starts[key] ?? 0,max(0,((games.count-1)/6)*6))
        return VStack(alignment:.leading,spacing:12) {
            HStack {
                Text(title).font(.system(size:27,weight:.bold));Text("\(games.count) games").font(.system(size:20)).foregroundStyle(.secondary);Spacer()
                if start>0 { SportsPill(title:"‹ Previous") { starts[key]=start-6 } }
                if start+6<games.count { SportsPill(title:"Next ›") { starts[key]=start+6 } }
            }
            if games.isEmpty { Text("No games in the available schedule.").font(.system(size:20)).foregroundStyle(.secondary) }
            ScrollView(.horizontal) {
                LazyHStack(spacing:20) {
                    ForEach(Array(games.dropFirst(start).prefix(6))) { event in MySportsTile(event:event,hideScores:hideScores).frame(width:420) }
                }.padding(5)
            }
        }
    }
}

struct MySportsSeasonRow: View {
    @EnvironmentObject private var account: Account
    let team: CalendarTeam
    let games: [SportsEvent]
    let hideScores: Bool
    var revision=0
    @State private var requested=0
    @State private var refresh=0
    @State private var forcePending=false
    @State private var page: CalendarSportsDates.SeasonPage?
    @State private var pageScope=""
    @State private var loading=false
    @State private var warning=""
    private var scope: String { CalendarFeedStore.key(account) }
    private var saved: CalendarSportsDates.SeasonPage? { pageScope == scope ? page : nil }
    private var start: Int { saved?.start ?? 0 }
    private var total: Int { saved?.total ?? games.count }
    private var visible: [SportsEvent] { saved?.events ?? Array(games.prefix(6)) }
    var body: some View {
        VStack(alignment:.leading,spacing:12) {
            HStack {
                Text(team.name).font(.system(size:27,weight:.bold))
                Text("\(total) games").font(.system(size:20)).foregroundStyle(.secondary)
                Spacer()
                SportsPill(title:loading ? "Loading…" : "Refresh schedule") {
                    requested=0;forcePending=true;refresh += 1
                }.disabled(loading)
                if start>0 { SportsPill(title:"‹ Previous") { requested=start-6 }.disabled(loading) }
                if start+6<total { SportsPill(title:"Next ›") { requested=start+6 }.disabled(loading) }
            }
            if !warning.isEmpty { Text(warning).font(.system(size:19)).foregroundStyle(.secondary) }
            if visible.isEmpty && !loading { Text("No games in the available schedule.").font(.system(size:20)).foregroundStyle(.secondary) }
            ScrollView(.horizontal) {
                LazyHStack(spacing:20) {
                    ForEach(visible) { event in MySportsTile(event:event,hideScores:hideScores).frame(width:420) }
                }.padding(5)
            }
        }.task(id:team.id+scope+"|\(requested)|\(refresh)|\(revision)") {
            let owner=scope
            let force=forcePending;forcePending=false
            loading=true;warning=""
            do {
                let result=try await CalendarSportsDates.shared.seasonPage(team,account:account,start:requested,force:force)
                try Task.checkCancellation()
                guard owner == scope else { return }
                page=result;pageScope=owner
            } catch {
                if !Task.isCancelled && owner == scope { warning="Full schedule could not load. Refresh to retry." }
            }
            if !Task.isCancelled && owner == scope { loading=false }
        }.onChange(of:scope) { _, _ in
            page=nil;pageScope="";requested=0;forcePending=false;loading=false;warning=""
        }
    }
}

private func sportsTeamColor(_ value: String) -> Color {
    let hex=value.replacingOccurrences(of:"#",with:"")
    guard hex.count == 6,let rgb=UInt32(hex,radix:16) else { return Color(white:0.2) }
    return Color(red:Double((rgb>>16)&255)/255,green:Double((rgb>>8)&255)/255,blue:Double(rgb&255)/255)
}

struct MySportsTile: View {
    let event: SportsEvent
    let hideScores: Bool
    var large=false
    @FocusState private var focused: Bool
    var body: some View {
        NavigationLink { SportsEventDetail(event:event,hideScores:hideScores) } label: {
            VStack(alignment:.leading,spacing:0) {
                Text(event.leagueName + (event.state == "in" ? " · LIVE" : event.state == "post" ? " · FINAL" : ""))
                    .font(.system(size:large ? 23 : 18,weight:.bold)).padding(14)
                if large {
                    HStack(spacing:0) { ForEach(Array(event.orderedSides.enumerated()),id:\.offset) { _,side in team(side,large:true) } }
                } else {
                    ForEach(Array(event.orderedSides.enumerated()),id:\.offset) { _,side in team(side,large:false) }
                }
                Text(event.start?.formatted(date:.abbreviated,time:.shortened) ?? event.card.subtitle).font(.system(size:19,weight:.semibold)).padding(12).lineLimit(1)
            }.foregroundStyle(.white).frame(maxWidth:.infinity,minHeight:large ? 310 : 210,alignment:.topLeading)
                .background(Color(white:0.14)).clipShape(RoundedRectangle(cornerRadius:22))
                .overlay(RoundedRectangle(cornerRadius:22).stroke(focused ? Color.white : Color(white:0.3),lineWidth:focused ? 3 : 1))
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused)
    }
    private func team(_ side: SportsSide,large: Bool) -> some View {
        HStack(spacing:12) {
            AsyncImage(url:URL(string:side.logo)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"sportscourt") }.frame(width:large ? 75 : 38,height:large ? 75 : 38)
            Text(side.name).font(.system(size:large ? 28 : 22,weight:.bold)).lineLimit(2)
            Spacer(minLength:0)
            if !hideScores && event.state != "pre" { Text(side.score).font(.system(size:26,weight:.bold)) }
        }.padding(14).frame(maxWidth:.infinity,minHeight:large ? 200 : 60)
            .background(LinearGradient(colors:[sportsTeamColor(side.color),Color(white:0.16)],startPoint:.leading,endPoint:.trailing))
    }
}

private struct MySportsStandings: View {
    @EnvironmentObject var account: Account
    let event: SportsEvent
    let revision: Int
    @State private var groups: [StandingGroup] = []
    @State private var message=""
    var body: some View {
        VStack(alignment:.leading,spacing:12) {
            Text(event.leagueName + " table").font(.system(size:27,weight:.bold))
            if !message.isEmpty { Text(message).font(.system(size:19)).foregroundStyle(.secondary) }
            ForEach(groups.prefix(2)) { group in
                Text(group.name).font(.system(size:18)).foregroundStyle(.secondary)
                ForEach(group.teams) { team in
                    HStack { Text(team.name).bold();Spacer();Text(team.record).font(.system(size:18)) }.padding(10)
                        .background(Color(white:0.17)).overlay(RoundedRectangle(cornerRadius:12).stroke([event.home?.id,event.away?.id].contains(team.id) ? Color.yellow : Color.clear,lineWidth:2))
                }
            }
        }.task(id:event.id + account.generation.uuidString + String(account.profile) + ":" + String(revision)) {
            let generation=account.generation,profile=account.profile
            groups=[];message="Loading standings…"
            do {
                let suffix=["football/nfl","basketball/nba","hockey/nhl","baseball/mlb"].contains(event.leagueID) ? "?level=3" : ""
                let data=try await account.object("https://site.api.espn.com/apis/v2/sports/"+event.leagueID+"/standings"+suffix)
                try Task.checkCancellation();guard generation == account.generation,profile == account.profile else { return }
                let ids=Set([event.home?.id,event.away?.id].compactMap { $0 })
                groups=StandingGroup.parse(data,league:event.leagueName).compactMap { group in
                    var indexes=Set<Int>()
                    for (index,team) in group.teams.enumerated() where ids.contains(team.id) { indexes.insert(index);if index>0 { indexes.insert(index-1) } }
                    return indexes.isEmpty ? nil : StandingGroup(id:group.id,name:group.name,teams:indexes.sorted().map { group.teams[$0] })
                }
                message=groups.isEmpty ? "No matchup standings available." : ""
            } catch { if !Task.isCancelled { message="Standings could not load." } }
        }
    }
}
