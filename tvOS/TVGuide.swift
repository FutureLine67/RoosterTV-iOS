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

struct TVGuide: View {
    @EnvironmentObject var account: Account
    let channels: [Channel]
    @StateObject private var schedule = GuideSchedule()
    @State private var start = GuideTimeline.origin(Date())
    private var scope: String { account.generation.uuidString + ":" + String(account.profile) }
    var body: some View {
        VStack(alignment:.leading,spacing:14) {
            HStack {
                Text(start.formatted(date:.abbreviated,time:.omitted)).font(.system(size:24,weight:.bold))
                Spacer()
                SportsPill(title:"Earlier") { start = start.addingTimeInterval(-1800) }
                SportsPill(title:"Now") { start = GuideTimeline.origin(Date()) }
                SportsPill(title:"Later") { start = start.addingTimeInterval(1800) }
            }
            if channels.isEmpty { Text("Add an IPTV playlist to see channels and programmes.") }
            GeometryReader { geometry in
                let width = max(1,geometry.size.width-272)
                VStack(spacing:8) {
                    HStack(spacing:12) {
                        Text("Channels").frame(width:260,alignment:.leading)
                        HStack(spacing:0) {
                            ForEach(0..<4) { tick in
                                Text(start.addingTimeInterval(Double(tick)*1800).formatted(date:.omitted,time:.shortened))
                                    .frame(width:width/4,alignment:.leading)
                            }
                        }
                    }.font(.system(size:18,weight:.semibold)).foregroundStyle(.secondary).frame(height:36)
                    ScrollView {
                        LazyVStack(spacing:8) {
                            ForEach(channels) { channel in
                                GuideChannelRow(channel:channel,shows:schedule.scope == scope ? schedule.rows[channel.id] ?? [] : [],
                                    message:schedule.scope == scope ? schedule.errors[channel.id] : nil,start:start,width:width)
                                    .task(id:scope) { schedule.enqueue(channel,account:account) }
                            }
                        }.padding(.vertical,8)
                    }
                }
            }
        }.foregroundStyle(.white).onDisappear { schedule.stop() }
    }
}

private struct GuideChannelRow: View {
    @EnvironmentObject var account: Account
    let channel: Channel
    let shows: [TVProgramme]
    let message: String?
    let start: Date
    let width: CGFloat
    var body: some View {
        HStack(spacing:12) {
            Button { account.run { try await account.play(channel) } } label: {
                HStack(spacing:10) {
                    AsyncImage(url:URL(string:channel.logo)) { image in image.resizable().scaledToFit() }
                        placeholder: { Image(systemName:"tv") }.frame(width:48,height:48)
                    Text(channel.name).font(.system(size:20,weight:.semibold)).lineLimit(2)
                }.frame(width:244,height:76,alignment:.leading).padding(.horizontal,8)
            }.buttonStyle(.plain)
            ZStack(alignment:.leading) {
                ForEach(GuideTimeline.cells(shows,start:start)) { cell in
                    GuideProgrammeCell(channel:channel,cell:cell,message:message)
                        .frame(width:max(1,cell.stop.timeIntervalSince(cell.start)/GuideTimeline.span*width-4),height:76)
                        .offset(x:cell.start.timeIntervalSince(start)/GuideTimeline.span*width)
                }
            }.frame(width:width,height:76,alignment:.leading).clipped()
        }.focusSection()
    }
}

private struct GuideProgrammeCell: View {
    @EnvironmentObject var account: Account
    let channel: Channel
    let cell: GuideCell
    let message: String?
    @FocusState private var focused: Bool
    var body: some View {
        Group {
            if let show = cell.programme {
                NavigationLink {
                    VStack(spacing:24) {
                        Text(show.title).font(.title)
                        Text(show.start.formatted() + " – " + show.stop.formatted(date:.omitted,time:.shortened))
                        Button("Watch channel") { account.run { try await account.play(channel) } }
                        Button("Add to Calendar") { account.run { try await account.saveAiring(show,channel:channel) } }
                    }
                } label: { content(show.title,show:show) }
            } else {
                Button { account.run { try await account.play(channel) } } label: {
                    content(message ?? "No programme data",show:nil)
                }
            }
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused)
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
