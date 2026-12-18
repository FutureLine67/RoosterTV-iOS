import SwiftUI

extension Account {
    func sportsCards(_ feed: Row, league: String, followed: Set<String>? = nil, matchSources: Bool = true) -> [Card] {
        let indexed = (matchSources ? channels : []).compactMap { channel -> (Channel,String)? in
            guard let name = SportsNetworkMatcher.channelName(channel.name) else { return nil }
            return (channel,name)
        }
        return feed.rows("events").compactMap { event in
            guard let match = event.rows("competitions").first else { return nil }
            let competitors = match.rows("competitors")
            if let followed, !competitors.contains(where: { followed.contains(($0["team"] as? Row)?.text("id") ?? "") }) { return nil }
            let networks = match.rows("broadcasts").flatMap { $0["names"] as? [String] ?? [] }
            let matcher = SportsNetworkMatcher(networks)
            let matches = indexed.filter { matcher.matches($0.1) }.map { $0.0 }
            let status = (event["status"] as? Row)?["type"] as? Row ?? [:]
            let state = status.text("state")
            let phase = state == "in" ? "Live" : state == "post" ? "Final" : "Upcoming"
            let start = ISO8601DateFormatter().date(from: event.text("date"))
            let when = start?.formatted(date: .abbreviated, time: .shortened) ?? ""
            let homeFirst = SportsLeague.byID[league]?.homeFirst ?? false
            let home = competitors.first { $0.text("homeAway") == "home" } ?? competitors.last
            let away = competitors.first { $0.text("homeAway") == "away" } ?? competitors.first
            let ordered = competitors.count == 2 ? (homeFirst ? [home,away] : [away,home]).compactMap { $0 } : competitors
            let score = ordered.map { ($0["score"] as? Row)?.text("displayValue") ?? $0.text("score") }
            let shownScore = state != "pre" && score.count == 2 && score.allSatisfy { !$0.isEmpty } ? score.joined(separator: " – ") : ""
            let names = ordered.map { SportsSide($0).name }
            let title = competitors.count == 2 && names.allSatisfy { $0 != "Team" } ? names.joined(separator:homeFirst ? " v " : " at ") : event.text("name")
            return Card(id:league + ":" + event.text("id"), title:title,
                        subtitle:([phase, when] + networks).filter { !$0.isEmpty }.joined(separator: " · "),
                        logo:matches.first?.logo ?? "", channels:matches, score:shownScore)
        }
    }

    func sportsChannels(_ networks: [String]) -> [Channel] {
        let matcher = SportsNetworkMatcher(networks)
        return channels.filter { channel in
            guard let name = SportsNetworkMatcher.channelName(channel.name) else { return false }
            return matcher.matches(name)
        }
    }
}

struct SportsEvents: View {
    @EnvironmentObject private var account: Account
    @Environment(\.scenePhase) private var scenePhase
    @Binding var hideScores: Bool
    @StateObject private var schedule = SportsSchedule()
    @State private var leagues: [SportsLeague] = []
    @State private var settings = SportsEventSettings(region:SportsEventSettings.deviceRegion())
    @State private var followed: Set<String> = []
    @State private var readyScope = ""
    @State private var day = 0
    @State private var sport = "all"
    @State private var league = "all"
    @State private var page = 0
    @Binding var revision: Int
    @State private var appliedRevision = 0
    @State private var editing = false
    @State private var failure = ""
    @State private var visible = false
    @State private var focusedEvent: String?
    private var scope: String { account.generation.uuidString + ":" + String(account.profile) }
    private var preferencesKey: String { "sportsEventSettings-" + String(account.profile) }
    private var active: [SportsLeague] { settings.active(leagues,followed:followed) }
    private var sports: [String] { active.map(\.sport).reduce(into:[]) { if !$0.contains($1) { $0.append($1) } } }
    private var date: Date { Calendar.current.date(byAdding:.day,value:day,to:Date()) ?? Date() }
    private var filtered: [SportsEvent] {
        guard readyScope == scope else { return [] }
        return SportsEvent.filtered(schedule.events,sport:sport,league:league)
    }
    private var requestKey: String { scope + ":" + readyScope + ":" + String(day) + ":" + String(revision) + ":" + String(editing) + ":" + String(visible) + ":" + String(scenePhase == .active) + ":" + active.map(\.id).joined(separator:",") }

    var body: some View {
        VStack(alignment:.leading,spacing:18) {
            dayBar.frame(height:90)
            ScrollView(.horizontal) {
                HStack(spacing:16) {
                    filterButton("All", value:"all", selection:$sport)
                    ForEach(sports,id:\.self) { filterButton($0,value:$0,selection:$sport) }
                }.padding(.vertical,8)
            }.frame(height:90)
            if sport != "all" {
                ScrollView(.horizontal) {
                    HStack(spacing:16) {
                        filterButton("All leagues",value:"all",selection:$league)
                        ForEach(active.filter { $0.sport == sport }) { filterButton($0.name,value:$0.id,selection:$league) }
                    }.padding(.vertical,8)
                }.frame(height:90)
            }
            SportsActionRow(title:"Showing \(active.count) leagues",trailing:"Edit League List ›") { editing = true }
            if account.playlists.isEmpty { Text("Add a playlist in Settings to watch games. Scores and times still show.").font(.system(size:21)).foregroundStyle(.secondary) }
            if !failure.isEmpty { Text(failure) }
            if !schedule.progress.isEmpty { Text(schedule.progress).font(.caption) }
            if schedule.loading && schedule.events.isEmpty { ProgressView() }
            if !schedule.loading && filtered.isEmpty { Text("No events scheduled for this selection.") }
            SportsEventRows(events:SportsEvent.page(filtered,index:page), all:filtered, hideScores:hideScores,onFocusChange:{ focusedEvent = $0 })
            HStack {
                if page > 0 { SportsPill(title:"Previous games") { page -= 1 } }
                if !filtered.isEmpty { Text("\(min(page*30+1,filtered.count))–\(min((page+1)*30,filtered.count)) of \(filtered.count) games").font(.system(size:20)) }
                if (page+1)*30 < filtered.count { SportsPill(title:"Next games") { page += 1 } }
            }
        }
        .sheet(isPresented:$editing) { SportsLeagueEditor(leagues:leagues,settings:$settings,followed:followed) }
        .onChange(of:editing) { _, value in if !value { sport = "all"; league = "all"; page = 0 } }
        .onChange(of:settings) { _, value in value.save(key:preferencesKey); page = 0 }
        .onChange(of:sport) { _, _ in league = "all"; page = 0 }
        .onChange(of:league) { _, _ in page = 0 }
        .onChange(of:day) { _, _ in page = 0 }
        .onChange(of:revision) { _, _ in page = 0 }
        .onChange(of:schedule.events.count) { _, count in page = min(page,max(0,(count-1)/30)) }
        .onChange(of:schedule.updateIndex) { _, _ in
            if let focusedEvent, let index = filtered.firstIndex(where:{ $0.id == focusedEvent }) { page = index/30 }
        }
        .onAppear { visible = true }
        .onDisappear { visible = false }
        .task(id:scope) {
            let current = scope
            schedule.clear(); readyScope = ""; followed = []; failure = ""; page = 0
            settings = SportsEventSettings.load(key:preferencesKey)
            do {
                leagues = try SportsLeague.bundled()
                let teams = try await account.followedTeams()
                try Task.checkCancellation()
                guard scope == current else { return }
                followed = Set(teams.map { $0.text("l") }); readyScope = current
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription; readyScope = current }
            }
        }
        .task(id:requestKey) {
            guard readyScope == scope, !editing, visible, scenePhase == .active else { return }
            let force = revision != appliedRevision
            appliedRevision = revision
            await schedule.load(account:account,leagues:active,date:date,force:force)
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds:10_000_000_000) } catch { return }
                guard visible, scenePhase == .active, !editing, readyScope == scope else { return }
                await schedule.refresh(account:account,leagues:active,date:date)
            }
        }
    }

    private var dayBar: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal) {
                HStack(spacing:16) {
                    ForEach(-7...7,id:\.self) { offset in
                        let value = Calendar.current.date(byAdding:.day,value:offset,to:Date()) ?? Date()
                        let label = offset == 0 ? "Today" : offset == 1 ? "Tomorrow" : offset == -1 ? "Yesterday" : value.formatted(.dateTime.weekday(.abbreviated).day())
                        SportsPill(title:label,selected:day == offset) { day = offset }.id(offset)
                    }
                }.padding(.vertical,8)
            }.onAppear { proxy.scrollTo(day,anchor:.center) }
        }
    }
    private func filterButton(_ title: String, value: String, selection: Binding<String>) -> some View {
        SportsPill(title:title,selected:selection.wrappedValue == value) { selection.wrappedValue = value }
    }
}

private struct SportsLeagueEditor: View {
    @Environment(\.dismiss) private var dismiss
    let leagues: [SportsLeague]
    @Binding var settings: SportsEventSettings
    let followed: Set<String>
    @State private var search = ""
    @State private var sport = "all"
    @State private var page = 0
    private var matches: [SportsLeague] {
        leagues.filter { (sport == "all" || $0.sport == sport) && (search.isEmpty || ($0.name + " " + $0.sport).localizedCaseInsensitiveContains(search)) }
    }
    private var sports: [String] { Array(Set(leagues.map(\.sport))).sorted() }
    var body: some View {
        VStack(alignment:.leading) {
            HStack { Text("Edit League List").font(.system(size:34,weight:.bold)); Spacer(); SportsPill(title:"Done") { dismiss() } }
            Text("Leagues you follow always show.").font(.system(size:22))
            ScrollView(.horizontal) {
                HStack {
                    ForEach(SportsEventSettings.regions,id:\.0) { region in
                        SportsPill(title:region.1,selected:settings.region == region.0) { settings.region = region.0 }
                    }
                }
            }.frame(height:80)
            TextField("Search leagues",text:$search).font(.system(size:22)).frame(height:62)
            ScrollView(.horizontal) {
                HStack {
                    SportsPill(title:"All sports",selected:sport == "all") { sport = "all" }
                    ForEach(sports,id:\.self) { item in SportsPill(title:item,selected:sport == item) { sport = item } }
                }
            }.frame(height:80)
            HStack { SportsPill(title:"Turn all on") { setAll(true) }; SportsPill(title:"Turn all off") { setAll(false) } }
            ScrollView {
                LazyVStack {
                    ForEach(Array(matches.dropFirst(page*30).prefix(30))) { item in
                        let locked = followed.contains(item.id)
                        SportsActionRow(title:item.name,trailing:locked ? "Following" : settings.shown(item) ? "On" : "Off") {
                            settings.set(item,on:!settings.shown(item))
                        }.disabled(locked)
                    }
                }
            }
            HStack {
                if page > 0 { SportsPill(title:"Previous leagues") { page -= 1 } }
                if (page+1)*30 < matches.count { SportsPill(title:"Next leagues") { page += 1 } }
            }
        }.padding(40).background(Color(white:0.065).ignoresSafeArea())
        .onChange(of:search) { _, _ in page = 0 }
        .onChange(of:sport) { _, _ in page = 0 }
        .onExitCommand { dismiss() }
    }
    private func setAll(_ on: Bool) {
        var next = settings
        for item in matches where !followed.contains(item.id) { next.set(item,on:on) }
        settings = next
    }
}

private struct SportsEventRows: View {
    let events, all: [SportsEvent]
    let hideScores: Bool
    var onFocusChange: (String?) -> Void = { _ in }
    @FocusState private var focused: String?
    private func phase(_ event: SportsEvent) -> Int { event.state == "in" ? 0 : event.state == "post" ? 2 : 1 }
    var body: some View {
        ScrollView {
            LazyVStack(alignment:.leading,spacing:20) {
                ForEach(0..<3) { index in
                    let rows = events.filter { phase($0) == index }
                    if !rows.isEmpty {
                        HStack { Text(["Live now","Coming up","Finished"][index]).font(.system(size:22,weight:.bold)); Spacer(); Text("\(all.filter { phase($0) == index }.count) games").font(.system(size:20)) }
                        LazyVGrid(columns:[GridItem(.flexible()),GridItem(.flexible())],spacing:18) {
                            ForEach(rows) { event in
                                NavigationLink { SportsEventDetail(event:event,hideScores:hideScores) } label: {
                                    SportsMatchRow(event:event,hideScores:hideScores).foregroundStyle(.white).padding(16).frame(height:100)
                                        .background(RoundedRectangle(cornerRadius:24).fill(Color(white:0.15)))
                                        .overlay(RoundedRectangle(cornerRadius:24).stroke(focused == event.id ? .white : .gray,lineWidth:2))
                                }.buttonStyle(.plain).focusEffectDisabled().focused($focused,equals:event.id)
                            }
                        }
                    }
                }
            }.padding(8)
        }.onChange(of:focused) { _, value in onFocusChange(value) }
    }
}

private struct SportsMatchRow: View {
    let event: SportsEvent
    let hideScores: Bool
    var body: some View {
        HStack(spacing:14) {
            VStack { Text(event.state == "in" ? "LIVE" : event.state == "post" ? "Final" : event.start?.formatted(date:.omitted,time:.shortened) ?? "TBD").bold(); Text(event.leagueName).font(.system(size:14)) }.frame(width:105)
            if event.orderedSides.count == 2 {
                side(event.orderedSides[0]); Text(SportsLeague.homeFirst(sport:event.sport) ? "v" : "@").foregroundStyle(.secondary); side(event.orderedSides[1])
            } else { Text(event.card.title).bold().lineLimit(2); Spacer() }
            if !event.network.isEmpty { Text(event.network).font(.system(size:14)).lineLimit(1).frame(maxWidth:90) }
            Image(systemName:"chevron.right").font(.system(size:16))
        }.font(.system(size:21))
    }
    private func side(_ team: SportsSide) -> some View {
        HStack(spacing:8) {
            AsyncImage(url:URL(string:team.logo)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"person.2") }.frame(width:42,height:42)
            VStack(alignment:.leading) { Text(team.name).bold().lineLimit(1); Text(team.record).font(.system(size:14)).foregroundStyle(.secondary) }
            if !hideScores && event.state != "pre" { Text(team.score).bold() }
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
}

private struct SportsEventDetail: View {
    @EnvironmentObject private var account: Account
    let event: SportsEvent
    let hideScores: Bool
    @State private var channels: [Channel] = []
    @State private var matchedScope = ""
    private var scope: String { account.generation.uuidString + ":" + event.id + ":" + String(account.channels.map(\.id).hashValue) }
    private var matches: [Channel] { matchedScope == scope ? channels : [] }
    var body: some View {
        VStack(alignment:.leading,spacing:24) {
            Text(event.card.title).font(.system(size:34,weight:.bold))
            Text(event.card.subtitle).font(.system(size:22))
            if !hideScores && !event.card.score.isEmpty { Text(event.card.score).font(.system(size:30,weight:.bold)) }
            if matches.isEmpty { Text("No matching channel in your sources.") }
            ScrollView {
                LazyVStack {
                    ForEach(matches) { channel in
                        SportsActionRow(title:channel.name,trailing:"Play ›") { account.run { try await account.play(channel) } }
                    }
                }
            }
        }.padding(40).background(Color(white:0.065).ignoresSafeArea()).task(id:scope) {
            channels = account.sportsChannels(event.networks)
            matchedScope = scope
        }
    }
}
