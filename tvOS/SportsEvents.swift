import SwiftUI

extension Account {
    func sportsCards(_ feed: Row, league: String, followed: Set<String>? = nil, matchSources: Bool = true) -> [Card] {
        let excluded = Set(["REPLAY", "REPLAYS", "CLASSIC", "VAULT", "ENCORE", "HIGHLIGHTS"])
        let indexed = (matchSources ? channels : []).filter { channel in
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

    func sportsChannels(_ networks: [String]) -> [Channel] {
        let names = networks.map { Set($0.uppercased().components(separatedBy:CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }) }.filter { !$0.isEmpty }
        let excluded = Set(["REPLAY","REPLAYS","CLASSIC","VAULT","ENCORE","HIGHLIGHTS"])
        return channels.filter { channel in
            let words = Set(channel.name.uppercased().components(separatedBy:CharacterSet.alphanumerics.inverted))
            return words.isDisjoint(with:excluded) && names.contains { $0.isSubset(of:channel.terms) }
        }
    }
}

struct SportsEvents: View {
    @EnvironmentObject private var account: Account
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
    @State private var revision = 0
    @State private var appliedRevision = 0
    @State private var editing = false
    @State private var failure = ""
    private var scope: String { account.generation.uuidString + ":" + String(account.profile) }
    private var preferencesKey: String { "sportsEventSettings-" + String(account.profile) }
    private var active: [SportsLeague] { settings.active(leagues,followed:followed) }
    private var sports: [String] { active.map(\.sport).reduce(into:[]) { if !$0.contains($1) { $0.append($1) } } }
    private var date: Date { Calendar.current.date(byAdding:.day,value:day,to:Date()) ?? Date() }
    private var filtered: [SportsEvent] {
        guard readyScope == scope else { return [] }
        return SportsEvent.filtered(schedule.events,sport:sport,league:league)
    }
    private var requestKey: String { scope + ":" + readyScope + ":" + String(day) + ":" + String(revision) + ":" + String(editing) + ":" + active.map(\.id).joined(separator:",") }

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
            HStack {
                Text("Showing \(active.count) leagues")
                Spacer()
                Button("Edit League List ›") { editing = true }
                Toggle("Hide Scores",isOn:$hideScores)
                Button("Refresh") { revision += 1 }
            }
            if account.playlists.isEmpty { Text("Add a playlist in Settings to watch games. Scores and times still show.").font(.caption).foregroundStyle(.secondary) }
            if !failure.isEmpty { Text(failure) }
            if !schedule.progress.isEmpty { Text(schedule.progress).font(.caption) }
            if schedule.loading && schedule.events.isEmpty { ProgressView() }
            if !schedule.loading && filtered.isEmpty { Text("No events scheduled for this selection.") }
            SportsEventRows(events:SportsEvent.page(filtered,index:page), all:filtered, hideScores:hideScores)
            HStack {
                if page > 0 { Button("Previous games") { page -= 1 } }
                if !filtered.isEmpty { Text("\(min(page*30+1,filtered.count))–\(min((page+1)*30,filtered.count)) of \(filtered.count) games").font(.caption) }
                if (page+1)*30 < filtered.count { Button("Next games") { page += 1 } }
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
            guard readyScope == scope, !editing else { return }
            let force = revision != appliedRevision
            appliedRevision = revision
            await schedule.load(account:account,leagues:active,date:date,force:force)
        }
    }

    private var dayBar: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal) {
                HStack(spacing:16) {
                    ForEach(-7...7,id:\.self) { offset in
                        let value = Calendar.current.date(byAdding:.day,value:offset,to:Date()) ?? Date()
                        let label = offset == 0 ? "Today" : offset == 1 ? "Tomorrow" : offset == -1 ? "Yesterday" : value.formatted(.dateTime.weekday(.abbreviated).day())
                        Button(label) { day = offset }.tint(day == offset ? .white : .gray).id(offset)
                    }
                }.padding(.vertical,8)
            }.onAppear { proxy.scrollTo(day,anchor:.center) }
        }
    }
    private func filterButton(_ title: String, value: String, selection: Binding<String>) -> some View {
        Button(title) { selection.wrappedValue = value }.tint(selection.wrappedValue == value ? .white : .gray)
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
            HStack { Text("Edit League List").font(.title); Spacer(); Button("Done") { dismiss() } }
            Text("Leagues you follow always show.").font(.caption)
            List {
                Picker("Region",selection:$settings.region) {
                    ForEach(SportsEventSettings.regions,id:\.0) { Text($0.1).tag($0.0) }
                }
                TextField("Search leagues",text:$search)
                Picker("Sport",selection:$sport) {
                    Text("All sports").tag("all")
                    ForEach(sports,id:\.self) { Text($0).tag($0) }
                }
                HStack { Button("Turn all on") { setAll(true) }; Button("Turn all off") { setAll(false) } }
                ForEach(Array(matches.dropFirst(page*30).prefix(30))) { item in
                    let locked = followed.contains(item.id)
                    Button {
                        settings.set(item,on:!settings.shown(item))
                    } label: {
                        HStack { Text(item.name); Spacer(); Text(locked ? "Following" : settings.shown(item) ? "On" : "Off") }
                    }.disabled(locked)
                }
                if page > 0 { Button("Previous leagues") { page -= 1 } }
                if (page+1)*30 < matches.count { Button("Next leagues") { page += 1 } }
            }
        }.padding(40)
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
    @FocusState private var focused: String?
    private func phase(_ event: SportsEvent) -> Int { event.state == "in" ? 0 : event.state == "post" ? 2 : 1 }
    var body: some View {
        ScrollView {
            LazyVStack(alignment:.leading,spacing:20) {
                ForEach(0..<3) { index in
                    let rows = events.filter { phase($0) == index }
                    if !rows.isEmpty {
                        HStack { Text(["Live now","Coming up","Finished"][index]).font(.headline); Spacer(); Text("\(all.filter { phase($0) == index }.count) games").font(.caption) }
                        LazyVGrid(columns:[GridItem(.flexible()),GridItem(.flexible())],spacing:18) {
                            ForEach(rows) { event in
                                NavigationLink { SportsEventDetail(event:event,hideScores:hideScores) } label: {
                                    SportsMatchRow(event:event,hideScores:hideScores).padding(16).frame(height:108)
                                        .background(RoundedRectangle(cornerRadius:24).fill(Color(white:0.15)))
                                        .overlay(RoundedRectangle(cornerRadius:24).stroke(focused == event.id ? .white : .gray,lineWidth:2))
                                }.buttonStyle(.plain).focused($focused,equals:event.id)
                            }
                        }
                    }
                }
            }.padding(8)
        }
    }
}

private struct SportsMatchRow: View {
    let event: SportsEvent
    let hideScores: Bool
    var body: some View {
        HStack(spacing:14) {
            VStack { Text(event.state == "in" ? "LIVE" : event.state == "post" ? "Final" : event.start?.formatted(date:.omitted,time:.shortened) ?? "TBD").bold(); Text(event.leagueName).font(.caption2) }.frame(width:105)
            if let away = event.away, let home = event.home {
                side(away); Text("@").foregroundStyle(.secondary); side(home)
            } else { Text(event.card.title).bold().lineLimit(2); Spacer() }
            if !event.network.isEmpty { Text(event.network).font(.caption2).lineLimit(1).frame(maxWidth:90) }
            Image(systemName:"chevron.right").font(.caption)
        }.font(.system(size:21))
    }
    private func side(_ team: SportsSide) -> some View {
        HStack(spacing:8) {
            AsyncImage(url:URL(string:team.logo)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"person.2") }.frame(width:42,height:42)
            VStack(alignment:.leading) { Text(team.name).bold().lineLimit(1); Text(team.record).font(.caption2).foregroundStyle(.secondary) }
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
            Text(event.card.title).font(.title)
            Text(event.card.subtitle)
            if !hideScores && !event.card.score.isEmpty { Text(event.card.score).font(.title2).bold() }
            if matches.isEmpty { Text("No matching channel in your sources.") }
            List(matches) { channel in
                Button(channel.name) { account.run { try await account.play(channel) } }
            }
        }.padding(40).task(id:scope) {
            channels = account.sportsChannels(event.networks)
            matchedScope = scope
        }
    }
}
