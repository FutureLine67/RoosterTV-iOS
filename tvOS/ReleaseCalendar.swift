import SwiftUI

struct ReleaseCalendar: View {
    @EnvironmentObject private var account: Account
    @StateObject private var feed=CalendarFeedStore()
    @StateObject private var sports=CalendarSportsStore()
    var dates: CalendarDatesSource? = nil
    var sportsDates: CalendarSportsDates? = nil
    var history: CalendarSeen? = nil
    @State private var hideScores=false
    @State private var preferences=CalendarPreferences()
    @State private var showPreferences=false
    @State private var optionsTarget: CalendarSeed?
    @State private var rememberedSeed: CalendarSeed?
    @State private var optionsReturn: String?
    @State private var forceID=""
    @State private var tab="upcoming"
    @State private var kind="all"
    @State private var mode="Agenda"
    @State private var reload=0
    @State private var page=0
    @State private var month=Date()
    @State private var day=Date()
    @State private var week=CalendarReleaseDates.week(.now)
    @State private var heroID: String?
    @State private var detail: CalendarRelease?
    @State private var followingDetail: CalendarSeed?
    @State private var returnID: String?
    @FocusState private var focus: String?
    private let calendar=Calendar.current
    private var scope: String { CalendarFeedStore.key(account) }
    private var loadID: String { "\(scope)-\(reload)" }
    private var dailyID: String { "\(loadID)-\(tab)" }
    private var rows: [CalendarRelease] {
        let protected=(tab == "airing" ? feed.today : feed.entries+sports.entries).map { CalendarSeen.protect($0,seen:feed.seen,hideSpoilers:preferences.hideSpoilers) }
        return CalendarRelease.filtered(protected,tab:tab,kind:kind,hideWatched:preferences.hideWatched).filter { !preferences.hiddenIDs.contains($0.contentID) }
    }
    private var pages: Int { max(1,(rows.count+29)/30) }
    private var visible: [CalendarRelease] { Array(rows.dropFirst(min(page,pages-1)*30).prefix(30)) }
    private var hero: CalendarRelease? { rows.first { $0.id == heroID } ?? rows.first }
    private var following: [CalendarSeed] { (feed.following+sports.following).filter { !preferences.hiddenIDs.contains($0.id) }.filter { kind == "all" || (kind == "shows" && $0.type == "series") || (kind == "movies" && $0.type == "movie") || (kind == "sports" && $0.type == "game") } }
    private var followingPages: Int { max(1,(following.count+29)/30) }
    private var grouped: [CalendarDay] {
        var result: [CalendarDay] = []
        for row in visible {
            let date=row.date.map { calendar.startOfDay(for:$0) }
            let key=date.map { CalendarReleaseDates.dayKey($0) } ?? "planned"
            if result.last?.id == key { result[result.count-1].entries.append(row) }
            else { result.append(CalendarDay(id:key,date:date,entries:[row])) }
        }
        return result
    }
    var body: some View {
        loadedPanel
            .sheet(item:$detail,onDismiss:{focus=returnID}) { entry in
                releaseSheet(entry)
            }
            .sheet(item:$followingDetail,onDismiss:{hideScores=UserDefaults.standard.bool(forKey:"sportsHideScores-"+String(account.profile));focus=returnID}) { seed in followingSheet(seed) }
            .sheet(isPresented:$showPreferences,onDismiss:{focus=optionsReturn}) {
                CalendarPreferencePanel(preferences:$preferences,target:optionsTarget,changed:{reload += 1}).environmentObject(account)
            }
    }
    private var loadedPanel: some View {
        calendarPanel.ignoresSafeArea(.container,edges:.vertical)
            .task(id:loadID) { await feed.load(account:account,source:dates,force:forceID == loadID,history:history) }
            .task(id:dailyID) { if tab == "airing" { await feed.loadToday(account:account,source:dates) } }
            .task(id:loadID) { hideScores=UserDefaults.standard.bool(forKey:"sportsHideScores-"+String(account.profile));await sports.load(account:account,source:sportsDates,force:forceID == loadID) }
            .task(id:scope) {
                let owner=account.calendarOwner
                if let value=try? await account.calendarPreferences(),!Task.isCancelled,owner == account.calendarOwner { preferences=value }
            }
            .onChange(of:scope) { _,_ in preferences=CalendarPreferences();showPreferences=false;optionsTarget=nil;rememberedSeed=nil }
            .onChange(of:focus) { _,value in updateHero(value) }
    }
    private func updateHero(_ value: String?) {
        if let value,let row=rows.first(where:{$0.id == value}) { heroID=value;rememberedSeed=calendarSeed(row) }
        if let value,value.hasPrefix("follow|") { rememberedSeed=following.first(where:{"follow|"+$0.id == value}).flatMap { $0.type == "game" ? nil : $0 } }
    }
    @ViewBuilder private func followingSheet(_ seed: CalendarSeed) -> some View {
        if seed.type == "game" { NavigationStack { SportsHub() }.environmentObject(account) }
        else { NavigationStack { Details(show:Show(id:seed.id,type:seed.type,name:seed.name,poster:seed.poster,background:seed.background,description:"")) }.environmentObject(account) }
    }
    @ViewBuilder private func releaseSheet(_ entry: CalendarRelease) -> some View {
        if let game=entry.game { NavigationStack { SportsEventDetail(event:game,hideScores:hideScores) }.environmentObject(account) }
        else { CalendarReleaseDetail(entry:entry) { reload += 1 }.environmentObject(account) }
    }
    private var calendarPanel: some View {
        ZStack(alignment:.topLeading) {
            background
            VStack(alignment:.leading,spacing:16) {
                header.frame(height:360,alignment:.topLeading)
                toolbar
                kindbar
                warningBanner
                content.frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
                footer
            }.padding(.horizontal,36).padding(.top,44).padding(.bottom,12)
        }.frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
    }
    @ViewBuilder private var warningBanner: some View {
        let message=tab == "airing" ? feed.dailyWarning : feed.warning
        if !message.isEmpty {
            Text(message).font(.system(size:22)).foregroundStyle(.orange)
        }
        if tab != "airing",!sports.warning.isEmpty { Text(sports.warning).font(.system(size:22)).foregroundStyle(.orange) }
    }
    private var background: some View {
        GeometryReader { geometry in
            ZStack(alignment:.topTrailing) {
                Color(red:52/255,green:52/255,blue:56/255)
                if let hero,!hero.safeBackground.isEmpty {
                    AsyncImage(url:URL(string:hero.safeBackground)) { image in image.resizable().scaledToFill() } placeholder: { Color.clear }
                        .frame(width:geometry.size.width*0.85,height:geometry.size.height).clipped()
                }
                LinearGradient(colors:[Color(white:0.2),Color(white:0.2).opacity(0.75),.clear],startPoint:.leading,endPoint:.trailing)
                LinearGradient(colors:[.clear,Color(white:0.2).opacity(0.96)],startPoint:.top,endPoint:.bottom)
            }
        }.allowsHitTesting(false)
    }
    private var header: some View {
        VStack(alignment:.leading,spacing:12) {
            HStack(spacing:12) {
                if let hero {
                    Text(hero.tags.first ?? "NEW").font(.system(size:20,weight:.bold)).padding(.horizontal,12).padding(.vertical,3).background(.red,in:Capsule())
                    if let date=hero.date,calendar.isDateInToday(date) { Text("TODAY").font(.system(size:20,weight:.bold)).padding(.horizontal,12).padding(.vertical,3).background(.gray,in:Capsule()) }
                }
            }.frame(height:32)
            Text(hero?.name.uppercased() ?? "CALENDAR").font(.system(size:52,weight:.heavy)).lineLimit(1)
            Text(hero.map { $0.episodeLine+($0.spoiler ? " · title hidden: you're not there yet" : "") } ?? "Your shows, movies and teams").font(.system(size:30,weight:.bold)).lineLimit(1)
            if let hero {
                Text(metadata(hero)).font(.system(size:26)).foregroundStyle(CalendarLook.muted).lineLimit(1)
                Text(hero.safeSummary).font(.system(size:26)).foregroundStyle(CalendarLook.muted).lineLimit(2)
            }
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
    private func metadata(_ row: CalendarRelease) -> String {
        let date=row.date.map { calendar.isDateInToday($0) ? "Today" : $0.formatted(.dateTime.month(.abbreviated).day()) } ?? "Date pending"
        return [date,row.channelKey.isEmpty ? row.streaming ? "streaming" : "" : "On TV",row.network,row.runtime>0 ? "\(row.runtime) min" : ""].filter{!$0.isEmpty}.joined(separator:" · ")
    }
    private var toolbar: some View {
        HStack(spacing:20) {
            ForEach([("upcoming","Upcoming"),("recent","Recently aired"),("airing","Airing today"),("following","Following")],id:\.0) { item in
                control(item.1,id:"tab:"+item.0,selected:tab == item.0) { tab=item.0;page=0 }
            }
            Spacer(minLength:12)
            ForEach(["Agenda","Week","Month"],id:\.self) { value in
                control(value,id:"mode:"+value,selected:mode == value) { mode=value;page=0 }
            }
            control("↻",id:"refresh") { reload += 1;forceID=loadID }
        }.frame(height:60).focusSection()
    }
    private var kindbar: some View {
        HStack(spacing:12) {
            ForEach([("all","All"),("shows","Shows"),("movies","Movies"),("sports","Sports"),("on-tv","On my TV")],id:\.0) { item in
                control(item.1,id:"kind:"+item.0,selected:kind == item.0) { kind=item.0;page=0 }
            }
            if tab == "airing" ? feed.dailyLoading : feed.loading { Text(feed.status.isEmpty ? "Updating..." : feed.status).font(.system(size:20)).foregroundStyle(CalendarLook.muted) }
            Spacer()
            control("Options",id:"calendarOptions") { openPreferences(preferenceSeed) }
        }.frame(height:48).focusSection()
    }
    private var preferenceSeed: CalendarSeed? {
        if let focus,focus.hasPrefix("follow|"),let seed=following.first(where:{"follow|"+$0.id == focus}) { return seed.type == "game" ? nil : seed }
        return rememberedSeed
    }
    private func calendarSeed(_ entry: CalendarRelease) -> CalendarSeed? {
        guard entry.channelKey.isEmpty,!entry.contentID.isEmpty,["series","movie"].contains(entry.type) else { return nil }
        return CalendarSeed(id:entry.contentID,type:entry.type,name:entry.name,poster:entry.poster,background:entry.safeBackground,reason:"Following")
    }
    private func openPreferences(_ seed: CalendarSeed?) { optionsTarget=seed;optionsReturn=focus;showPreferences=true }
    private func control(_ title: String,id: String,selected: Bool = false,action: @escaping () -> Void) -> some View {
        Button(action:action) { Text(title).font(.system(size:24,weight:.bold)).padding(.horizontal,18).frame(height:48) }
            .buttonStyle(CalendarControlStyle(selected:selected)).focused($focus,equals:id)
    }
    @ViewBuilder private var content: some View {
        if tab == "following" { followingView }
        else if mode == "Month" { monthView }
        else if mode == "Week" { weekView }
        else { agenda }
    }
    private var agenda: some View {
        ScrollViewReader { scroll in
            ScrollView {
                LazyVStack(alignment:.leading,spacing:32) {
                    if rows.isEmpty { empty }
                    ForEach(grouped) { group in
                        HStack(alignment:.top,spacing:24) {
                            dateBadge(group.date).frame(width:88).padding(.top,24)
                            ScrollView(.horizontal) {
                                LazyHStack(alignment:.top,spacing:24) { ForEach(group.entries) { entry in card(entry) } }.padding(4)
                            }
                        }.id(group.id)
                    }
                }.padding(4)
            }.onAppear { if let returnID,let row=rows.first(where:{$0.id == returnID}),let date=row.date { scroll.scrollTo(CalendarReleaseDates.dayKey(date),anchor:.top) } }
        }
    }
    private func dateBadge(_ date: Date?) -> some View {
        VStack(spacing:4) {
            if let date {
                Text(calendar.isDateInToday(date) ? "TODAY" : date.formatted(.dateTime.weekday(.abbreviated)).uppercased()).font(.system(size:22,weight:.bold))
                Text(String(calendar.component(.day,from:date))).font(.system(size:52,weight:.heavy))
                Text(date.formatted(.dateTime.month(.abbreviated)).uppercased()).font(.system(size:22)).foregroundStyle(CalendarLook.muted)
            } else { Text("PLANNED").font(.system(size:18,weight:.bold)) }
        }
    }
    private func card(_ entry: CalendarRelease,compact: Bool = false) -> some View {
        Button { returnID=entry.id;detail=entry } label: {
            VStack(alignment:.leading,spacing:10) {
                ZStack(alignment:.bottomLeading) {
                    if let game=entry.game { gamePicture(game,compact:compact) }
                    else {
                    RoundedRectangle(cornerRadius:24).fill(Color(white:0.04))
                    AsyncImage(url:URL(string:entry.safeBackground.isEmpty ? entry.poster : entry.safeBackground)) { image in image.resizable().scaledToFill() } placeholder: { Color.clear }
                    LinearGradient(colors:[.clear,.black],startPoint:.center,endPoint:.bottom)
                    VStack(alignment:.leading) {
                        HStack { Text(entry.channelKey.isEmpty ? entry.streaming ? "Streaming" : "TV" : "On TV");Spacer();Text(entry.tags.first ?? "New").padding(.horizontal,8).background(.red,in:Capsule()) }.font(.system(size:compact ? 15 : 20,weight:.bold))
                        Spacer()
                        Text(entry.name).font(.system(size:compact ? 18 : 26,weight:.bold)).lineLimit(1)
                    }.padding(12)
                    }
                }.frame(width:compact ? 200 : 414,height:compact ? 116 : 234).clipShape(RoundedRectangle(cornerRadius:24))
                    .overlay(RoundedRectangle(cornerRadius:24).stroke(focus == entry.id ? .white : .clear,lineWidth:3))
                Text(entry.episodeLine).font(.system(size:compact ? 16 : 24,weight:.semibold)).lineLimit(1).frame(width:compact ? 200 : 414,alignment:.leading)
            }
        }.buttonStyle(CalendarCardStyle(drawsRing:false)).focused($focus,equals:entry.id)
            .onLongPressGesture(minimumDuration:0.55) { if let seed=calendarSeed(entry) { openPreferences(seed) } }
    }
    private func gamePicture(_ game: SportsEvent,compact: Bool) -> some View {
        VStack(spacing:0) {
            Text(game.leagueName).font(.system(size:compact ? 14 : 20,weight:.bold)).frame(maxWidth:.infinity,alignment:.leading).padding(.horizontal,12).frame(height:compact ? 24 : 42).background(Color(white:0.12))
            ForEach(Array(game.orderedSides.enumerated()),id:\.offset) { _,team in
                HStack(spacing:12) {
                    AsyncImage(url:URL(string:team.logo)) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }.frame(width:compact ? 28 : 52,height:compact ? 28 : 52)
                    Text(team.name).font(.system(size:compact ? 17 : 26,weight:.bold)).lineLimit(1)
                    Spacer(minLength:2)
                    if !hideScores,game.state != "pre" { Text(team.score).font(.system(size:compact ? 17 : 26,weight:.bold)) }
                }.padding(.horizontal,12).frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.leading).background(teamColor(team.color))
            }
        }
    }
    private func teamColor(_ text: String) -> Color {
        let raw=text.replacingOccurrences(of:"#",with:"")
        guard raw.count == 6,let value=UInt(raw,radix:16) else { return Color(white:0.15) }
        return Color(red:Double((value>>16)&255)/255,green:Double((value>>8)&255)/255,blue:Double(value&255)/255)
    }
    private var followingView: some View {
        ScrollView {
            LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:24),count:4),spacing:24) {
                ForEach(Array(following.dropFirst(min(page,followingPages-1)*30).prefix(30))) { seed in
                    Button { returnID="follow|"+seed.id;followingDetail=seed } label: {
                        VStack(alignment:.leading,spacing:12) {
                            AsyncImage(url:URL(string:seed.poster)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"tv") }.frame(height:180)
                            Text(seed.name).font(.system(size:26,weight:.bold)).lineLimit(1)
                            Text(seed.reason).font(.system(size:22)).foregroundStyle(CalendarLook.muted)
                        }.padding(16).frame(maxWidth:.infinity,alignment:.leading).background(Color(white:0.12),in:RoundedRectangle(cornerRadius:20))
                    }.buttonStyle(CalendarCardStyle()).focused($focus,equals:"follow|"+seed.id)
                        .onLongPressGesture(minimumDuration:0.55) { if seed.type != "game" { openPreferences(seed) } }
                }
            }.padding(4)
            if following.isEmpty { Text("Shows you follow or watch appear here.").foregroundStyle(CalendarLook.muted) }
        }
    }
    private var weekView: some View {
        VStack(alignment:.leading,spacing:16) {
            HStack(spacing:20) {
                Text(week.formatted(.dateTime.month(.abbreviated).day())).font(.system(size:24,weight:.bold))
                control("Previous week",id:"previousWeek") { week=calendar.date(byAdding:.day,value:-7,to:week) ?? week }
                control("This week",id:"thisWeek") { week=CalendarReleaseDates.week(.now) }
                control("Next week",id:"nextWeek") { week=calendar.date(byAdding:.day,value:7,to:week) ?? week }
            }
            HStack(alignment:.top,spacing:12) {
                ForEach(0..<7,id:\.self) { index in
                    let date=calendar.date(byAdding:.day,value:index,to:week) ?? week
                    VStack(alignment:.leading,spacing:12) {
                        Text(date.formatted(.dateTime.weekday(.abbreviated).day())).font(.system(size:22,weight:.bold))
                        ScrollView { LazyVStack(spacing:18) { ForEach(rows.filter { $0.date.map { calendar.isDate($0,inSameDayAs:date) } ?? false }) { entry in card(entry,compact:true) } }.padding(3) }
                    }.frame(maxWidth:.infinity,alignment:.topLeading).focusSection()
                }
            }
        }
    }
    private var monthView: some View {
        HStack(alignment:.top,spacing:28) {
            VStack(spacing:12) {
                HStack {
                    control("‹",id:"previousMonth") { moveMonth(-1) }
                    Text(month.formatted(.dateTime.month(.wide).year())).font(.system(size:26,weight:.bold))
                    control("Today",id:"today") { month = .now;day = .now }
                    control("›",id:"nextMonth") { moveMonth(1) }
                }
                LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:8),count:7),spacing:8) {
                    ForEach(0..<7,id:\.self) { index in Text(calendar.shortWeekdaySymbols[(calendar.firstWeekday-1+index)%7]).font(.system(size:20,weight:.bold)) }
                    ForEach(ProgrammeDates.monthDays(month),id:\.self) { date in
                        let count=rows.filter { $0.date.map { calendar.isDate($0,inSameDayAs:date) } ?? false }.count
                        Button { day=date } label: {
                            VStack { Text(String(calendar.component(.day,from:date)));Text(count>0 ? String(count) : " ").font(.system(size:16)) }.frame(maxWidth:.infinity,minHeight:54)
                        }.buttonStyle(CalendarControlStyle(selected:calendar.isDate(date,inSameDayAs:day)))
                    }
                }
            }.frame(maxWidth:.infinity)
            ScrollView { LazyVStack(alignment:.leading,spacing:16) {
                Text(day.formatted(date:.complete,time:.omitted)).font(.system(size:24,weight:.bold))
                ForEach(rows.filter { $0.date.map { calendar.isDate($0,inSameDayAs:day) } ?? false }) { entry in
                    Button { returnID=entry.id;detail=entry } label: { VStack(alignment:.leading) { Text(entry.name).font(.system(size:24,weight:.bold));Text(entry.episodeLine).font(.system(size:20)) }.frame(maxWidth:.infinity,alignment:.leading).padding(14) }.buttonStyle(CalendarCardStyle())
                }
            }.padding(4) }.frame(maxWidth:.infinity)
        }
    }
    private func moveMonth(_ offset: Int) {
        let start=calendar.dateInterval(of:.month,for:month)?.start ?? month
        if let next=calendar.date(byAdding:.month,value:offset,to:start) { month=next;day=next }
    }
    private var empty: some View { Text(feed.loading || feed.dailyLoading ? "Loading Calendar..." : "No calendar entries for this filter.").font(.system(size:26)).foregroundStyle(CalendarLook.muted).padding(16) }
    private var footer: some View {
        VStack(alignment:.leading,spacing:8) {
            if (tab == "following" || mode == "Agenda") && (tab == "following" ? followingPages : pages)>1 {
                HStack(spacing:24) {
                    control("Previous",id:"previousPage") { page=max(0,page-1) }.disabled(page == 0)
                    Text("\(page+1) / \(tab == "following" ? followingPages : pages)").font(.system(size:22))
                    control("More entries",id:"nextPage") { page += 1 }.disabled(page >= (tab == "following" ? followingPages : pages)-1)
                }
            }
            Link("Episode dates: TVmaze · CC BY-SA",destination:URL(string:"https://www.tvmaze.com/api")!).font(.system(size:14)).foregroundStyle(CalendarLook.muted)
        }
    }
}

private struct CalendarDay: Identifiable { let id: String;let date: Date?;var entries: [CalendarRelease] }
private enum CalendarLook { static let muted=Color(red:0.74,green:0.74,blue:0.77) }
private struct CalendarControlStyle: ButtonStyle {
    var selected=false
    @Environment(\.isFocused) private var focused
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.foregroundStyle(selected ? Color.black : .white)
            .background(selected ? Color.white : Color(white:0.08),in:Capsule())
            .overlay(Capsule().stroke(focused ? Color.white : .clear,lineWidth:2))
    }
}
private struct CalendarCardStyle: ButtonStyle {
    var drawsRing=true
    @Environment(\.isFocused) private var focused
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.foregroundStyle(.white).overlay(RoundedRectangle(cornerRadius:24).stroke(focused && drawsRing ? .white : .clear,lineWidth:3))
    }
}

private struct CalendarReleaseDetail: View {
    @EnvironmentObject private var account: Account
    @Environment(\.dismiss) private var dismiss
    let entry: CalendarRelease
    let removed: () -> Void
    @State private var sources: [CalendarPlaybackChoice] = []
    @State private var message=""
    var body: some View {
        VStack(alignment:.leading,spacing:24) {
            Button("Back") { dismiss() }
            Text(entry.name).font(.system(size:44,weight:.bold))
            Text(entry.episodeLine).font(.system(size:30))
            if let date=entry.date { Text(date.formatted()).font(.system(size:26)) }
            Text(entry.network).font(.system(size:26))
            Text(entry.safeSummary).font(.system(size:26)).lineLimit(5)
            if let channel=account.channels.first(where:{$0.calendarKey == entry.channelKey}) {
                Button("Watch channel") { account.run { try await account.play(channel) } }
            } else if entry.type == "episode" {
                Button("Find playable sources") { account.run { sources=try await account.calendarSources(entry);message=sources.isEmpty ? "No matching episode in your enabled sources." : "Choose a source" } }
            }
            Text(message).font(.system(size:22)).foregroundStyle(CalendarLook.muted)
            ForEach(sources) { source in Button(source.label) { account.playing=source.item } }
            if let row=entry.savedRow {
                Button("Remove from Calendar") { account.run { try await account.removeCalendarEntry(row);removed();dismiss() } }
            }
        }.padding(60).frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading).background(Color(white:0.08))
    }
}

struct CalendarPlaybackChoice: Identifiable {
    let id=UUID()
    let label: String
    let item: Playing
}

extension Account {
    func calendarSources(_ entry: CalendarRelease) async throws -> [CalendarPlaybackChoice] {
        guard entry.type == "episode",let season=entry.season,let episode=entry.episode,season>0,episode>0,!entry.name.isEmpty else { return [] }
        let scope = generation, id = profile
        let show = Show(id: entry.contentID, type: "series", name: entry.name,
                        poster: "", background: "", description: "")
        let match = await progressShow(show)
        guard generation == scope, profile == id else { return [] }
        let found: [Playing]
        #if STORE
        if let match {
            found = try await storeResumeOptions(CatalogProgress(show: match, season: season, episode: episode, position: 0))
        } else {
            var sources: [Playing] = []
            for candidate in try await storeCatalog("series", entry.name).prefix(5) {
                let episodes = try await storeEpisodes(candidate.id)
                guard generation == scope, profile == id else { return [] }
                if let row = episodes.first(where: { Int($0.text("season")) == season && Int($0.text("episode")) == episode }) {
                    sources += try await storeOptions("series", row.text("id"))
                }
            }
            found = sources
        }
        #else
        found = try await options("series", "\(entry.contentID):\(season):\(episode)", name: entry.name)
        #endif
        guard generation == scope, profile == id else { return [] }
        return found.enumerated().map { index, source in
            let progress = match.map { CatalogProgress(show: $0, season: season, episode: episode, position: 0) }
            let item = progress.map { source.tracking($0, profile: id, session: scope) } ?? source
            let label = source.provider.flatMap { $0.isEmpty ? nil : $0 } ?? "Play source \(index + 1)"
            return CalendarPlaybackChoice(label: label, item: item)
        }
    }
}
