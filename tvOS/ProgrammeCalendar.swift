import SwiftUI

private let guestAirings = "roosterGuestCalendarAirings"

extension Channel {
    var calendarKey: String { playlist + "|" + guide + "|" + name }
}

extension Account {
    private func calendarSlot(_ name: String) -> String {
        profile > 1 ? name + "_p" + String(profile) : name
    }

    private func entries(_ setup: Row, _ name: String) throws -> [Row] {
        guard let slot = setup[calendarSlot(name)] else { return [] }
        let value = (slot as? Row)?["v"] ?? slot
        if let rows = value as? [Row] { return rows }
        if let raw = value as? String {
            if raw.isEmpty { return [] }
            if let rows = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [Row] { return rows }
        }
        throw Failure("Could not read calendar entries.")
    }

    private func setupForCalendar() async throws -> Row {
        let result = try await request(cloud + "/setup", emptyOnNotFound: true)
        guard let document = result as? Row, document.isEmpty || document["data"] is Row else {
            throw Failure("Could not read your calendar.")
        }
        return document
    }

    func calendarRows() async throws -> [Row] {
        if guest { return UserDefaults.standard.array(forKey: guestAirings) as? [Row] ?? [] }
        let session = generation
        let document = try await setupForCalendar()
        guard session == generation else { throw CancellationError() }
        let data = document["data"] as? Row ?? [:]
        let airings = try entries(data, "calendar_follows").filter { $0.text("type") == "airing" }
        return try airings + entries(data, "calendar_plans")
    }

    func saveAiring(_ show: TVProgramme, channel: Channel) async throws {
        let start = Int64(show.start.timeIntervalSince1970 * 1000)
        let id = "air|" + channel.calendarKey + "|" + String(start)
        let row: Row = ["id": id, "name": show.title, "type": "airing", "ch": channel.calendarKey,
                        "chName": channel.name, "start": start, "stop": Int64(show.stop.timeIntervalSince1970 * 1000),
                        "at": Int64(Date().timeIntervalSince1970 * 1000)]
        if guest {
            var rows = UserDefaults.standard.array(forKey: guestAirings) as? [Row] ?? []
            if !rows.contains(where: { $0.text("id") == id }) { rows.append(row) }
            UserDefaults.standard.set(rows, forKey: guestAirings)
            return
        }
        let session = generation
        let document = try await setupForCalendar()
        guard session == generation else { throw CancellationError() }
        var data = document["data"] as? Row ?? [:]
        var follows = try entries(data, "calendar_follows")
        guard !follows.contains(where: { $0.text("id") == id }) else { return }
        follows.append(row)
        let encoded = try JSONSerialization.data(withJSONObject: follows)
        data[calendarSlot("calendar_follows")] = ["t": "str", "v": String(decoding: encoded, as: UTF8.self)]
        _ = try await request(cloud + "/setup", ["data": data, "baseRevision": document["revision"] ?? 0,
                                                 "device": "tvOS"], method: "PUT")
    }
}

struct ProgrammeCalendar: View {
    @EnvironmentObject var account: Account
    @State private var rows: [Row] = []
    @State private var reload = 0
    @State private var loading = true
    @State private var failure = ""
    private func time(_ row: Row) -> Date? {
        guard let value = Double(row.text("start")) ?? Double(row.text("air")), value > 0 else { return nil }
        return Date(timeIntervalSince1970: value / 1000)
    }
    var body: some View {
        List {
            Button("Refresh calendar") { reload += 1 }
            if loading { ProgressView() }
            else if !failure.isEmpty { Text(failure) }
            else if rows.isEmpty { Text("No scheduled programmes. Add an airing from the live guide.") }
            ForEach(rows.indices, id: \.self) { index in
                let row = rows[index]
                let title = row.text("name").isEmpty ? row.text("title") : row.text("name")
                let network = row.text("chName").isEmpty ? row.text("net") : row.text("chName")
                NavigationLink {
                    VStack(spacing: 22) {
                        Text(title).font(.title)
                        if let date = time(row) { Text(date.formatted()) }
                        Text(network)
                        if let channel = account.channels.first(where: { $0.calendarKey == row.text("ch") || (!network.isEmpty && $0.name == network) }) {
                            Button("Watch channel") { account.run { try await account.play(channel) } }
                        }
                    }
                } label: {
                    VStack(alignment: .leading) {
                        Text(title)
                        Text([time(row)?.formatted() ?? "", network].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption)
                    }
                }
            }
        }.navigationTitle("Calendar").task(id: reload) {
            failure = ""; loading = true
            do {
                let result = try await account.calendarRows()
                try Task.checkCancellation()
                rows = result.sorted { (time($0) ?? .distantFuture) < (time($1) ?? .distantFuture) }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
            if !Task.isCancelled { loading = false }
        }
    }
}
