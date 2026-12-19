import Foundation
import SwiftUI

struct TVProgramme: Identifiable {
    let title: String
    let start, stop: Date
    var id: Date { start }
}

private final class ProgrammeParser: NSObject, XMLParserDelegate {
    private var channel = "", title = "", readingTitle = false
    private var start: Date?, stop: Date?
    var channels: [String: [TVProgramme]] = [:]
    private let clock = Date()
    private let formatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyyMMddHHmmss Z"
        return formatter
    }()

    private func date(_ raw: String?) -> Date? {
        guard let raw else { return nil }
        return formatter.date(from: raw.count == 14 ? raw + " +0000" : raw)
    }
    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String]) {
        if elementName == "programme" {
            channel = attributeDict["channel"] ?? ""
            start = date(attributeDict["start"])
            stop = date(attributeDict["stop"])
            title = ""
        } else if elementName == "title" { readingTitle = !channel.isEmpty && title.isEmpty }
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if readingTitle { title += string }
    }
    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        if readingTitle { title += String(decoding: CDATABlock, as: UTF8.self) }
    }
    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        if elementName == "title" { readingTitle = false }
        guard elementName == "programme" else { return }
        defer { channel = "" }
        if let start, let stop, stop > clock, start < clock.addingTimeInterval(48 * 3600), !channel.isEmpty {
            channels[channel, default: []].append(TVProgramme(title: title, start: start, stop: stop))
        }
    }
}

extension Account {
    func programmes(_ channel: Channel) async throws -> [TVProgramme] {
        if !channel.stream.isEmpty {
            let path = cloud + "/catalog?kind=live&action=get_short_epg&limit=24&playlistId=" + escape(channel.playlist) + "&stream_id=" + escape(channel.stream)
            return try await object(path).rows("epg_listings").compactMap { row in
                guard let start = Double(row.text("start_timestamp")), let stop = Double(row.text("stop_timestamp")),
                      stop > Date().timeIntervalSince1970 else { return nil }
                let encoded = row.text("title")
                let title = Data(base64Encoded: encoded).flatMap { String(data: $0, encoding: .utf8) } ?? encoded
                return TVProgramme(title: title, start: Date(timeIntervalSince1970: start), stop: Date(timeIntervalSince1970: stop))
            }.sorted { $0.start < $1.start }
        }
        guard let url = guideURLs[channel.playlist] else { return [] }
        if cachedGuide?.url != url || (cachedGuide?.expires ?? .distantPast) < Date() {
            let session = generation
            let (file, response) = try await URLSession.shared.download(from: url)
            defer { try? FileManager.default.removeItem(at: file) }
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw Failure("Could not download the guide.") }
            try Task.checkCancellation()
            let data = try await Task.detached {
                let reader = ProgrammeParser()
                guard let parser = XMLParser(contentsOf: file) else { throw Failure("Could not open the guide.") }
                parser.delegate = reader
                guard parser.parse() else { throw Failure("Could not read the guide.") }
                return reader.channels
            }.value
            try Task.checkCancellation()
            guard generation == session else { throw CancellationError() }
            cachedGuide = (url, Date().addingTimeInterval(900), data)
        }
        return (cachedGuide?.channels[channel.guide] ?? cachedGuide?.channels[channel.name] ?? [])
            .filter { $0.stop > Date() }.sorted { $0.start < $1.start }
    }
}

// A two-hour viewport; gaps are explicit cells so focus never falls through a row.
struct GuideCell: Identifiable {
    let programme: TVProgramme?
    let start, stop: Date
    var id: Date { start }
}

enum GuideTimeline {
    static let span: TimeInterval = 7200
    static func origin(_ date: Date) -> Date {
        Date(timeIntervalSince1970:floor(date.timeIntervalSince1970/1800)*1800)
    }
    static func cells(_ programmes: [TVProgramme], start: Date) -> [GuideCell] {
        let end = start.addingTimeInterval(span)
        var cursor = start, cells: [GuideCell] = []
        for show in programmes.sorted(by: { $0.start < $1.start }) where show.stop > start && show.start < end {
            let left = max(cursor,show.start), right = min(end,show.stop)
            guard right > left else { continue }
            if left > cursor { cells.append(GuideCell(programme:nil,start:cursor,stop:left)) }
            cells.append(GuideCell(programme:show,start:left,stop:right)); cursor = right
        }
        if cursor < end { cells.append(GuideCell(programme:nil,start:cursor,stop:end)) }
        return cells
    }
}

@MainActor final class GuideSchedule: ObservableObject {
    @Published private(set) var rows: [String:[TVProgramme]] = [:]
    @Published private(set) var errors: [String:String] = [:]
    private(set) var scope = ""
    private var order: [String] = [], pending: [Channel] = []
    private var expires: [String:Date] = [:]
    private var worker: Task<Void,Never>?
    private var request = UUID()
    func stop() { request = UUID(); worker?.cancel(); worker = nil; pending = [] }
    func enqueue(_ channel: Channel, account: Account) {
        let owner = account.generation.uuidString + ":" + String(account.profile)
        if scope != owner { stop(); rows = [:]; errors = [:]; expires = [:]; order = []; scope = owner }
        if (expires[channel.id] ?? .distantPast) > Date() || pending.contains(where: { $0.id == channel.id }) { return }
        pending.append(channel)
        guard worker == nil else { return }
        let token = request
        worker = Task { [weak self] in
            guard let self else { return }
            while !self.pending.isEmpty && !Task.isCancelled && self.request == token {
                let item = self.pending.removeFirst()
                do {
                    let shows = try await account.programmes(item)
                    try Task.checkCancellation()
                    guard self.request == token && self.scope == account.generation.uuidString + ":" + String(account.profile) else { return }
                    self.rows[item.id] = shows; self.errors[item.id] = nil
                    self.expires[item.id] = Date().addingTimeInterval(120)
                } catch {
                    guard !Task.isCancelled && self.request == token else { return }
                    self.errors[item.id] = error.localizedDescription
                    self.expires[item.id] = Date().addingTimeInterval(30)
                }
                self.order.removeAll { $0 == item.id }; self.order.append(item.id)
                while self.order.count > 64 {
                    let old = self.order.removeFirst()
                    self.rows[old] = nil; self.errors[old] = nil; self.expires[old] = nil
                }
            }
            if self.request == token { self.worker = nil }
        }
    }
}

enum GuideGroups {
    static func counts(_ channels: [Channel]) -> [String:Int] {
        channels.reduce(into:[:]) { $0[$1.group,default:0] += 1 }
    }
}

private enum GuideSelection: Equatable {
    case all, favorites, recent, category(String)
}

struct TVGuide: View {
    @EnvironmentObject var account: Account
    let channels: [Channel]
    @StateObject private var schedule = GuideSchedule()
    @State private var start = GuideTimeline.origin(Date())
    @State private var groups: [String:Int] = [:]
    @State private var group = GuideSelection.all
    @State private var query = ""
    @State private var preferenceWarning = ""
    @State private var selectedID: String?
    @State private var selectedShow: TVProgramme?
    @State private var revision = 0
    @StateObject private var preview=GuidePreview()
    private var scope: String { account.generation.uuidString + ":" + String(account.profile) }
    private var favoriteChannels: [Channel] { GuidePreferences.channels(channels,keys:account.guideFavorites) }
    private var recentChannels: [Channel] { GuidePreferences.channels(channels,keys:account.guideRecents) }
    private var visibleChannels: [Channel] {
        let selected: [Channel]
        switch group {
        case .all: selected=channels
        case .favorites: selected=favoriteChannels
        case .recent: selected=recentChannels
        case .category(let key): selected=channels.filter { $0.group == key }
        }
        let search=query.trimmingCharacters(in:.whitespacesAndNewlines)
        return search.isEmpty ? selected : selected.filter { $0.name.localizedStandardContains(search) || $0.number == search }
    }
    private var chosen: Channel? { visibleChannels.first { $0.id == selectedID } ?? visibleChannels.first }
    private var show: TVProgramme? {
        guard let chosen, schedule.scope == scope else { return nil }
        let rows = schedule.rows[chosen.id] ?? []
        if let selectedShow, rows.contains(where:{ $0.id == selectedShow.id }) { return selectedShow }
        return rows.first { $0.start <= Date() && $0.stop > Date() } ?? rows.first
    }
    var body: some View {
        VStack(alignment:.leading,spacing:14) {
            GuideProgrammeHeader(channel:chosen,show:show,preview:preview)
            HStack {
                Text(start.formatted(date:.abbreviated,time:.omitted)).font(.system(size:24,weight:.bold))
                Spacer()
                if let chosen {
                    if preview.phase == .playing {
                        SportsPill(title:"Fullscreen") { preview.fullscreen(account:account) }
                    }
                    SportsPill(title:account.guideFavorites.contains(chosen.calendarKey) ? "Remove favorite" : "Add favorite") {
                        account.run { try await account.setGuideFavorite(chosen,enabled:!account.guideFavorites.contains(chosen.calendarKey)) }
                    }.disabled(account.guideSaving || !account.guideLoaded)
                }
                SportsPill(title:"Earlier") { start = start.addingTimeInterval(-1800) }
                SportsPill(title:"Now") { start = GuideTimeline.origin(Date()) }
                SportsPill(title:"Later") { start = start.addingTimeInterval(1800) }
            }
            if channels.isEmpty { Text("Add an IPTV playlist to see channels and programmes.") }
            if !preferenceWarning.isEmpty { Text(preferenceWarning).font(.system(size:18)).foregroundStyle(.secondary) }
            GeometryReader { geometry in
                let groupWidth = min(364,geometry.size.width*0.22)
                let remaining = max(1,geometry.size.width-groupWidth-16)
                let channelWidth = min(568,remaining*0.45)
                let width = max(1,remaining-channelWidth-12)
                HStack(alignment:.top,spacing:16) {
                    ScrollView {
                        LazyVStack(spacing:10) {
                            TextField("Search channels",text:$query).textFieldStyle(.plain).font(.system(size:24))
                                .padding(18).background(RoundedRectangle(cornerRadius:18).fill(Color(white:0.12)))
                            groupButton(.favorites,title:"Favorites",count:favoriteChannels.count)
                            groupButton(.recent,title:"Recently watched",count:recentChannels.count)
                            groupButton(.all,title:"All channels",count:channels.count)
                            ForEach(groups.keys.sorted(),id:\.self) { key in
                                groupButton(.category(key),title:key.isEmpty ? "Ungrouped" : key,count:groups[key] ?? 0)
                            }
                        }.padding(.vertical,8)
                    }.frame(width:groupWidth)
                    VStack(spacing:8) {
                        HStack(spacing:12) {
                            Text("Channels").frame(width:channelWidth,alignment:.leading)
                            HStack(spacing:0) {
                                ForEach(0..<4) { tick in
                                    Text(start.addingTimeInterval(Double(tick)*1800).formatted(date:.omitted,time:.shortened))
                                        .frame(width:width/4,alignment:.leading)
                                }
                            }
                        }.font(.system(size:18,weight:.semibold)).foregroundStyle(.secondary).frame(height:36)
                        ScrollView {
                            LazyVStack(spacing:8) {
                                ForEach(visibleChannels) { channel in
                                    GuideChannelRow(channel:channel,shows:schedule.scope == scope ? schedule.rows[channel.id] ?? [] : [],
                                        message:schedule.scope == scope ? schedule.errors[channel.id] : nil,start:start,width:width,channelWidth:channelWidth,
                                        onSelect:{ item,programme in selectedID=item.id; selectedShow=programme },
                                        onWatch:{ preview.activate($0,account:account) },
                                        onFullscreen:{ preview.start($0,account:account,fullscreen:true) })
                                        .task(id:scope+":"+String(revision)) { schedule.enqueue(channel,account:account) }
                                }
                            }.padding(.vertical,8)
                        }.overlay(alignment:.topLeading) {
                            TimelineView(.periodic(from:.now,by:30)) { context in
                                let elapsed = context.date.timeIntervalSince(start)
                                if elapsed >= 0 && elapsed < GuideTimeline.span && !visibleChannels.isEmpty {
                                    Rectangle().fill(.white.opacity(0.7)).frame(width:2)
                                        .offset(x:channelWidth+12+CGFloat(elapsed/GuideTimeline.span)*width)
                                }
                            }.allowsHitTesting(false)
                        }
                    }
                }
            }
        }.foregroundStyle(.white).onDisappear { schedule.stop();preview.stop() }
            .onAppear { groups=GuideGroups.counts(channels) }
            .task(id:scope) {
                preview.stop()
                preferenceWarning=""
                do { try await account.loadGuidePreferences() }
                catch { if !Task.isCancelled { preferenceWarning="Could not load Guide favorites. Reopen Guide to retry." } }
            }
            .onChange(of:query) { _, _ in
                schedule.stop(); selectedID=nil; selectedShow=nil; revision += 1
            }
            .onChange(of:channels) { _, value in
                schedule.stop(); groups=GuideGroups.counts(value); revision += 1
                if let channel=preview.channel,!value.contains(where:{$0.calendarKey == channel.calendarKey}) { preview.stop() }
                if case .category(let key)=group, groups[key] == nil { group = .all }
            }
    }
    private func groupButton(_ key: GuideSelection, title: String, count: Int) -> some View {
        SportsActionRow(title:title,trailing:String(count)) {
            schedule.stop(); group=key; selectedID=nil; selectedShow=nil; revision += 1
        }.overlay(RoundedRectangle(cornerRadius:18).stroke(group == key ? Color.white : Color.clear,lineWidth:2))
    }
}

private struct GuideProgrammeHeader: View {
    let channel: Channel?
    let show: TVProgramme?
    @ObservedObject var preview:GuidePreview
    var body: some View {
        HStack(spacing:28) {
            AsyncImage(url:URL(string:channel?.logo ?? "")) { image in image.resizable().scaledToFit() }
                placeholder: { Image(systemName:"tv").font(.system(size:52)) }.frame(width:150,height:190)
            VStack(alignment:.leading,spacing:12) {
                Text(channel?.name ?? "Guide").font(.system(size:22)).foregroundStyle(.secondary).lineLimit(1)
                Text(show?.title ?? "No programme information").font(.system(size:32,weight:.bold)).lineLimit(2)
                if let show {
                    Text(show.start.formatted(date:.omitted,time:.shortened)+" - "+show.stop.formatted(date:.omitted,time:.shortened)).font(.system(size:20))
                    TimelineView(.periodic(from:.now,by:30)) { context in
                        ProgressView(value:min(1,max(0,context.date.timeIntervalSince(show.start)/max(1,show.stop.timeIntervalSince(show.start)))))
                    }.tint(.white)
                }
                Text(preview.phase == .playing ? "Press OK again for fullscreen" : "Press OK on a channel to preview").font(.system(size:18)).foregroundStyle(.secondary)
            }.frame(maxWidth:.infinity,alignment:.leading)
            GuidePreviewPanel(preview:preview)
        }.padding(22).frame(height:240)
            .background(RoundedRectangle(cornerRadius:24).fill(Color(white:0.07)))
    }
}

private struct GuideChannelRow: View {
    @EnvironmentObject var account: Account
    let channel: Channel
    let shows: [TVProgramme]
    let message: String?
    let start: Date
    let width: CGFloat
    let channelWidth: CGFloat
    let onSelect: (Channel,TVProgramme?) -> Void
    let onWatch: (Channel) -> Void
    let onFullscreen: (Channel) -> Void
    @FocusState private var channelFocused: Bool
    var body: some View {
        HStack(spacing:12) {
            Button { onWatch(channel) } label: {
                HStack(spacing:10) {
                    AsyncImage(url:URL(string:channel.logo)) { image in image.resizable().scaledToFit() }
                        placeholder: { Image(systemName:"tv") }.frame(width:48,height:48)
                    if !channel.number.isEmpty { Text(channel.number).font(.system(size:18)).foregroundStyle(.secondary) }
                    Text(channel.name).font(.system(size:20,weight:.semibold)).lineLimit(2)
                }.frame(width:max(1,channelWidth-16),height:68,alignment:.leading).padding(.horizontal,8)
            }.buttonStyle(.plain).focused($channelFocused)
                .onChange(of:channelFocused) { _, value in if value { onSelect(channel,nil) } }
            ZStack(alignment:.leading) {
                ForEach(GuideTimeline.cells(shows,start:start)) { cell in
                    GuideProgrammeCell(channel:channel,cell:cell,message:message,onSelect:onSelect,onWatch:onWatch,onFullscreen:onFullscreen)
                        .frame(width:max(1,cell.stop.timeIntervalSince(cell.start)/GuideTimeline.span*width-4),height:68)
                        .offset(x:cell.start.timeIntervalSince(start)/GuideTimeline.span*width)
                }
            }.frame(width:width,height:68,alignment:.leading).clipped()
        }.focusSection()
    }
}

private struct GuideProgrammeCell: View {
    @EnvironmentObject var account: Account
    let channel: Channel
    let cell: GuideCell
    let message: String?
    let onSelect: (Channel,TVProgramme?) -> Void
    let onWatch: (Channel) -> Void
    let onFullscreen: (Channel) -> Void
    @FocusState private var focused: Bool
    var body: some View {
        Group {
            if let show = cell.programme,show.start>Date() {
                NavigationLink {
                    VStack(spacing:24) {
                        Text(show.title).font(.title)
                        Text(show.start.formatted() + " – " + show.stop.formatted(date:.omitted,time:.shortened))
                        Button("Watch channel") { onFullscreen(channel) }
                        Button("Add to Calendar") { account.run { try await account.saveAiring(show,channel:channel) } }
                    }
                } label: { content(show.title,show:show) }
            } else {
                Button { onWatch(channel) } label: {
                    content(cell.programme?.title ?? message ?? "No programme data",show:cell.programme)
                }
            }
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused)
            .onChange(of:focused) { _, value in if value { onSelect(channel,cell.programme) } }
            .contextMenu {
                Button("Watch channel") { onWatch(channel) }
                Button("Watch fullscreen") { onFullscreen(channel) }
                if let show=cell.programme { Button("Add to Calendar") { account.run { try await account.saveAiring(show,channel:channel) } } }
            }
    }
    private func content(_ title: String, show: TVProgramme?) -> some View {
        VStack(alignment:.leading,spacing:5) {
            Text(title).font(.system(size:19,weight:.semibold)).lineLimit(1)
            if let show { Text(show.start.formatted(date:.omitted,time:.shortened)+" – "+show.stop.formatted(date:.omitted,time:.shortened)).font(.system(size:14)).lineLimit(1) }
        }.padding(.horizontal,12).frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.leading)
            .foregroundStyle(focused ? Color.black : Color.white)
            .background(RoundedRectangle(cornerRadius:8).fill(focused ? Color.white : Color(white:0.12)))
            .overlay(RoundedRectangle(cornerRadius:8).stroke(focused ? Color.white : Color(white:0.25),lineWidth:2))
    }
}
