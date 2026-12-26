import SwiftUI

extension Channel {
    var calendarKey: String { playlist + "|" + guide + "|" + name }
}

extension Account {
    func removeCalendarEntry(_ row: Row) async throws {
        let id = row.text("id")
        guard !id.isEmpty else { throw Failure("This entry cannot be removed.") }
        if guest {
            let data=guestCalendarData()
            var preferences=try CalendarPreferences(data:data,profile:profile)
            preferences.follows.removeAll { $0.text("id") == id }
            saveGuestCalendarData(try preferences.encoded(data,profile:profile,fields:["calendar_follows"]))
            return
        }
        let session = generation, idProfile = profile
        let document = try await setupForCalendar()
        guard session == generation, idProfile == profile else { throw CancellationError() }
        let slot = row.text("type") == "airing" ? "calendar_follows" : "calendar_plans"
        var data = document["data"] as? Row ?? [:]
        let existing = try entries(data, slot)
        let remaining = existing.filter { $0.text("id") != id }
        guard remaining.count != existing.count else { return }
        let encoded = try JSONSerialization.data(withJSONObject: remaining)
        data[calendarSlot(slot)] = ["t":"str", "v":String(decoding:encoded, as:UTF8.self)]
        _ = try await request(cloud + "/setup", ["data":data,"baseRevision":document["revision"] ?? 0,"device":"tvOS"], method:"PUT")
        try Task.checkCancellation()
        guard session == generation,idProfile == profile else { throw CancellationError() }
    }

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

    func setupForCalendar() async throws -> Row {
        let result = try await request(cloud + "/setup", emptyOnNotFound: true)
        guard let document = result as? Row, document.isEmpty || document["data"] is Row else {
            throw Failure("Could not read your calendar.")
        }
        return document
    }

    func calendarRows() async throws -> [Row] {
        if guest { return try CalendarPreferences(data:guestCalendarData(),profile:profile).follows.filter { $0.text("type") == "airing" } }
        let session = generation, idProfile = profile
        let document = try await setupForCalendar()
        guard session == generation, idProfile == profile else { throw CancellationError() }
        let data = document["data"] as? Row ?? [:]
        let airings = try entries(data, "calendar_follows").filter { $0.text("type") == "airing" }
        return try airings + entries(data, "calendar_plans")
    }

    func calendarInputs() async throws -> (saved: [Row], follows: [Row], hidden: Set<String>) {
        if guest {
            let preferences=try CalendarPreferences(data:guestCalendarData(),profile:profile)
            return (preferences.follows.filter { $0.text("type") == "airing" },preferences.follows,preferences.hiddenIDs)
        }
        let session=generation,id=profile
        let document=try await setupForCalendar()
        try Task.checkCancellation()
        guard generation == session,profile == id else { throw CancellationError() }
        let data=document["data"] as? Row ?? [:]
        let follows=try entries(data,"calendar_follows")
        let saved=try follows.filter { $0.text("type") == "airing" } + entries(data,"calendar_plans")
        return (saved,follows,try CalendarPreferences(data:data,profile:id).hiddenIDs)
    }

    func saveAiring(_ show: TVProgramme, channel: Channel) async throws {
        let start = Int64(show.start.timeIntervalSince1970 * 1000)
        let id = "air|" + channel.calendarKey + "|" + String(start)
        let row: Row = ["id": id, "name": show.title, "type": "airing", "ch": channel.calendarKey,
                        "chName": channel.name, "start": start, "stop": Int64(show.stop.timeIntervalSince1970 * 1000),
                        "at": Int64(Date().timeIntervalSince1970 * 1000)]
        if guest {
            let data=guestCalendarData()
            var preferences=try CalendarPreferences(data:data,profile:profile)
            if !preferences.follows.contains(where: { $0.text("id") == id }) { preferences.follows.append(row) }
            saveGuestCalendarData(try preferences.encoded(data,profile:profile,fields:["calendar_follows"]))
            return
        }
        let session = generation, idProfile = profile
        let document = try await setupForCalendar()
        guard session == generation, idProfile == profile else { throw CancellationError() }
        var data = document["data"] as? Row ?? [:]
        var follows = try entries(data, "calendar_follows")
        guard !follows.contains(where: { $0.text("id") == id }) else { return }
        follows.append(row)
        let encoded = try JSONSerialization.data(withJSONObject: follows)
        data[calendarSlot("calendar_follows")] = ["t": "str", "v": String(decoding: encoded, as: UTF8.self)]
        _ = try await request(cloud + "/setup", ["data": data, "baseRevision": document["revision"] ?? 0,
                                                 "device": "tvOS"], method: "PUT")
        try Task.checkCancellation()
        guard session == generation,idProfile == profile else { throw CancellationError() }
    }
}

enum ProgrammeDates {
    static func time(_ row: Row) -> Date? {
        guard let value = Double(row.text("start")) ?? Double(row.text("air")), value > 0 else { return nil }
        return Date(timeIntervalSince1970:value / 1000)
    }

    static func monthDays(_ date: Date, calendar: Calendar = .current) -> [Date] {
        guard let month = calendar.dateInterval(of:.month, for:date)?.start else { return [] }
        let offset = (calendar.component(.weekday, from:month) - calendar.firstWeekday + 7) % 7
        guard let first = calendar.date(byAdding:.day, value:-offset, to:month) else { return [] }
        return (0..<42).compactMap { calendar.date(byAdding:.day, value:$0, to:first) }
    }
}

struct ProgrammeCalendar: View {
    @EnvironmentObject var account: Account
    @State private var rows: [Row] = []
    @State private var reload = 0
    @State private var loading = true
    @State private var failure = ""
    @State private var agenda = false
    @State private var month = Date()
    @State private var selected = Date()
    private let calendar = Calendar.current
    private func time(_ row: Row) -> Date? {
        ProgrammeDates.time(row)
    }
    @ViewBuilder private func entries(_ visible: [Row]) -> some View {
        List {
            if visible.isEmpty { Text("No scheduled programmes. Add an airing from the live guide.") }
            ForEach(visible.indices, id: \.self) { index in
                let row = visible[index]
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
                        if !row.text("id").isEmpty {
                            Button("Remove from Calendar") {
                                account.run { try await account.removeCalendarEntry(row); reload += 1 }
                            }
                        }
                    }
                } label: {
                    VStack(alignment: .leading) {
                        Text(title)
                        Text([time(row)?.formatted() ?? "", network].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption)
                    }
                }
            }
        }
    }

    private var monthGrid: some View {
        VStack {
            HStack {
                Button("Previous month") { moveMonth(-1) }
                Text(month.formatted(.dateTime.month(.wide).year()))
                Button("Next month") { moveMonth(1) }
            }
            LazyVGrid(columns:Array(repeating:GridItem(.flexible(), spacing:12), count:7), spacing:12) {
                ForEach(0..<7, id:\.self) { index in
                    Text(calendar.shortWeekdaySymbols[(calendar.firstWeekday - 1 + index) % 7]).font(.caption)
                }
                ForEach(ProgrammeDates.monthDays(month), id:\.self) { day in
                    let count = rows.filter { row in time(row).map { calendar.isDate($0, inSameDayAs:day) } ?? false }.count
                    Button { selected = day } label: {
                        VStack {
                            Text(String(calendar.component(.day, from:day))).bold()
                            Text(count == 0 ? " " : String(count)).font(.caption)
                        }.frame(maxWidth:.infinity, minHeight:62)
                            .foregroundStyle(calendar.isDate(day, equalTo:month, toGranularity:.month) ? .primary : .secondary)
                            .overlay(RoundedRectangle(cornerRadius:8).stroke(calendar.isDate(day, inSameDayAs:selected) ? Color.orange : Color.clear, lineWidth:3))
                    }.accessibilityLabel(day.formatted(date:.complete,time:.omitted) + ", " + String(count) + " programmes")
                }
            }
        }.frame(maxWidth:1000)
    }

    private func moveMonth(_ offset: Int) {
        let start = calendar.dateInterval(of:.month, for:month)?.start ?? month
        if let next = calendar.date(byAdding:.month,value:offset,to:start) { month = next; selected = next }
    }

    var body: some View {
        VStack(alignment:.leading, spacing:22) {
            HStack {
                Toggle("Agenda", isOn:$agenda)
                Button("Today") { month = Date(); selected = Date() }
                Button("Refresh") { reload += 1 }
            }
            if loading { ProgressView() }
            else if !failure.isEmpty { Text(failure) }
            else if agenda { entries(rows) }
            else {
                HStack(alignment:.top, spacing:32) {
                    monthGrid
                    VStack(alignment:.leading) {
                        Text(selected.formatted(date:.complete,time:.omitted)).font(.headline)
                        entries(rows.filter { row in time(row).map { calendar.isDate($0, inSameDayAs:selected) } ?? false })
                    }
                }
            }
        }.navigationTitle("Calendar").task(id:"\(reload)-\(account.profile)-\(account.generation)") {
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
