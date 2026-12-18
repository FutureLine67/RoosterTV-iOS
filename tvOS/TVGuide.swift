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

struct TVGuide: View {
    @EnvironmentObject var account: Account
    let channels: [Channel]
    @FocusState private var focused: String?
    @State private var selected: String?
    @State private var shows: [TVProgramme] = []
    @State private var message = ""
    var body: some View {
        let channel = channels.first { $0.id == selected } ?? channels.first
        HStack(alignment: .top) {
            List(channels) { item in
                Button(item.name) { account.run { try await account.play(item) } }
                    .focused($focused, equals: item.id)
            }.frame(maxWidth: 520)
            VStack(alignment: .leading) {
                Text(channel?.name ?? "Guide").font(.title)
                if channels.isEmpty { Text("Add an IPTV playlist to see channels and programmes.") }
                else if !message.isEmpty { Text(message) }
                if let channel {
                    List(shows) { show in
                        NavigationLink {
                            VStack(spacing: 24) {
                                Text(show.title).font(.title)
                                Text(show.start.formatted() + " – " + show.stop.formatted(date: .omitted, time: .shortened))
                                Button("Watch channel") { account.run { try await account.play(channel) } }
                                Button("Add to Calendar") { account.run { try await account.saveAiring(show, channel: channel) } }
                            }
                        } label: { Text(show.start.formatted(date: .omitted, time: .shortened) + "   " + show.title) }
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.onChange(of: focused) { _, id in if let id { selected = id } }
        .task(id: channel?.id) {
            shows = []; message = ""
            guard let channel else { return }
            message = "Loading guide…"
            do {
                try await Task.sleep(for: .milliseconds(180))
                let rows = try await account.programmes(channel)
                try Task.checkCancellation()
                shows = rows
                message = rows.isEmpty ? "No programme data for this channel." : ""
            } catch { if !Task.isCancelled { message = error.localizedDescription } }
        }
    }
}
