import Foundation

struct CalendarPreferences {
    var follows: [Row] = []
    var hidden: [Row] = []
    var hideSpoilers = true
    var hideWatched = false
    var hiddenIDs: Set<String> { Set(hidden.map { $0.text("id") }) }
    init() {}
    init(data: Row, profile: Int) throws {
        follows=try Self.rows(data,name:"calendar_follows",profile:profile)
        hidden=try Self.rows(data,name:"calendar_hidden_shows",profile:profile)
        hideSpoilers=Self.flag(data,name:"calendar_hide_spoilers",profile:profile,fallback:true)
        hideWatched=Self.flag(data,name:"calendar_hide_watched",profile:profile,fallback:false)
    }
    static func flag(_ data:Row,name:String,profile:Int,fallback:Bool) -> Bool {
        guard let raw=data[GuidePreferences.slot(name,profile:profile)] else { return fallback }
        let value=(raw as? Row)?["v"] ?? raw
        if let flag=value as? Bool { return flag }
        return ["true","1"].contains(String(describing:value).lowercased())
    }
    static func rows(_ data: Row,name: String,profile: Int) throws -> [Row] {
        guard let wrapped=data[GuidePreferences.slot(name,profile:profile)] else { return [] }
        let value=(wrapped as? Row)?["v"] ?? wrapped
        let rows: [Row]
        if let value=value as? [Row] { rows=value }
        else if let text=value as? String,text.isEmpty { return [] }
        else if let text=value as? String,let parsed=try JSONSerialization.jsonObject(with:Data(text.utf8)) as? [Row] { rows=parsed }
        else { throw Failure("Could not read Calendar preferences.") }
        return rows.filter { !$0.text("id").isEmpty }
    }
    func following(_ id: String) -> Bool { follows.contains { $0.text("id") == id } }
    enum Edit { case bell(CalendarSeed), hide(id:String,name:String), unhide(String), hideSpoilers(Bool), hideWatched(Bool) }
    func changed(_ edit: Edit,now: Date = .now) throws -> (value:Self,fields:[String]) {
        var result=self
        switch edit {
        case .hideSpoilers(let value): result.hideSpoilers=value;return (result,["calendar_hide_spoilers"])
        case .hideWatched(let value): result.hideWatched=value;return (result,["calendar_hide_watched"])
        case .bell(let seed):
            guard !seed.id.isEmpty,["series","movie"].contains(seed.type) else { throw Failure("This item cannot be followed here.") }
            let wasFollowing=following(seed.id)
            result.follows.removeAll { $0.text("id") == seed.id }
            if !wasFollowing {
                result.follows.append(["id":seed.id,"type":seed.type,"name":seed.name,"poster":seed.poster,"background":seed.background,
                    "imdb":seed.id.hasPrefix("tt") ? seed.id : "","at":Int64(now.timeIntervalSince1970*1000)])
                result.hidden.removeAll { $0.text("id") == seed.id }
            }
            return (result,wasFollowing ? ["calendar_follows"] : ["calendar_follows","calendar_hidden_shows"])
        case .hide(let id,let name):
            guard !id.isEmpty else { throw Failure("This item cannot be hidden.") }
            result.hidden.removeAll { $0.text("id") == id };result.hidden.append(["id":id,"name":name])
            return (result,["calendar_hidden_shows"])
        case .unhide(let id):
            result.hidden.removeAll { $0.text("id") == id };return (result,["calendar_hidden_shows"])
        }
    }
    func encoded(_ data: Row,profile: Int,fields: [String]) throws -> Row {
        var result=data
        for field in fields {
            if field == "calendar_hide_spoilers" || field == "calendar_hide_watched" {
                result[GuidePreferences.slot(field,profile:profile)]=["t":"b","v":field == "calendar_hide_spoilers" ? hideSpoilers : hideWatched]
                continue
            }
            let rows=field == "calendar_follows" ? follows : hidden
            let text=String(decoding:try JSONSerialization.data(withJSONObject:rows),as:UTF8.self)
            result[GuidePreferences.slot(field,profile:profile)]=["t":"str","v":text]
        }
        return result
    }
}

extension Account {
    var calendarOwner: String { generation.uuidString+":"+String(profile) }
    private var guestCalendarKey: String { "roosterGuestCalendarPreferences-"+String(profile) }
    func guestCalendarData() -> Row {
        if let data=UserDefaults.standard.dictionary(forKey:guestCalendarKey) { return data }
        // Existing guest airings belong to the original guest profile.
        if profile == 1,let rows=UserDefaults.standard.array(forKey:"roosterGuestCalendarAirings") as? [Row] {
            return ["calendar_follows":rows]
        }
        return [:]
    }
    func saveGuestCalendarData(_ data: Row) { UserDefaults.standard.set(data,forKey:guestCalendarKey) }
    func calendarPreferences() async throws -> CalendarPreferences {
        let owner=calendarOwner,id=profile
        if guest { return try CalendarPreferences(data:guestCalendarData(),profile:id) }
        let document=try await setupForCalendar()
        try Task.checkCancellation()
        guard owner == calendarOwner else { throw CancellationError() }
        return try CalendarPreferences(data:document["data"] as? Row ?? [:],profile:id)
    }
    func editCalendar(_ edit: CalendarPreferences.Edit) async throws -> CalendarPreferences {
        let owner=calendarOwner,id=profile
        if guest {
            let data=guestCalendarData(),preferences=try CalendarPreferences(data:data,profile:id)
            let next=try preferences.changed(edit)
            saveGuestCalendarData(try next.value.encoded(data,profile:id,fields:next.fields))
            return next.value
        }
        let document=try await setupForCalendar()
        try Task.checkCancellation()
        guard owner == calendarOwner else { throw CancellationError() }
        let data=document["data"] as? Row ?? [:]
        let next=try CalendarPreferences(data:data,profile:id).changed(edit)
        let encoded=try next.value.encoded(data,profile:id,fields:next.fields)
        _ = try await request(cloud+"/setup",["data":encoded,"baseRevision":document["revision"] ?? 0,"device":"tvOS"],method:"PUT")
        try Task.checkCancellation()
        guard owner == calendarOwner else { throw CancellationError() }
        return next.value
    }
}
