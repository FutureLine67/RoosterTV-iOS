import Foundation
import Combine

struct CalendarSeed: Identifiable {
    let id, type, name, poster, background, reason: String
    static func targets(follows: [Row], library: [Show], progress: [Row] = [], now: Date = .now) -> [CalendarSeed] {
        var output: [CalendarSeed] = [], seen=Set<String>()
        func add(_ seed: CalendarSeed) {
            guard !seed.id.isEmpty, seen.insert(seed.id).inserted, output.count<150 else { return }
            output.append(seed)
        }
        for row in follows where ["series","movie"].contains(row.text("type")) {
            let id=row.text("imdb").isEmpty ? row.text("id") : row.text("imdb")
            add(CalendarSeed(id:id,type:row.text("type"),name:row.text("name"),poster:row.text("poster"),background:row.text("background"),reason:"Following"))
        }
        for row in progress {
            guard ["series","tv"].contains(row.text("content_type")),
                  let updated=CalendarReleaseDates.timestamp(row["last_watched"]) ?? CalendarReleaseDates.timestamp(row["updated_at"]),
                  updated>=now.addingTimeInterval(-90*86400) else { continue }
            add(CalendarSeed(id:row.text("content_id"),type:"series",name:row.text("name"),poster:row.text("poster"),background:row.text("background"),reason:"Watching"))
        }
        for show in library {
            guard ["series","tv","movie"].contains(show.type) else { continue }
            add(CalendarSeed(id:show.id,type:show.type == "tv" ? "series" : show.type,name:show.name,poster:show.poster,background:show.background,reason:"Library"))
        }
        return output
    }
}

struct CalendarRelease: Identifiable {
    let id, contentID, type, name, title, poster, background, network, summary, channelKey: String
    let date: Date?
    var season: Int? = nil
    var episode: Int? = nil
    var runtime = 0
    var tags: [String] = []
    var streaming = false
    var savedRow: Row? = nil
    var game: SportsEvent? = nil
    var seriesArtwork = ""
    var watched = false
    var spoiler = false
    var safeBackground: String { spoiler ? seriesArtwork.isEmpty ? poster : seriesArtwork : background }
    var safeSummary: String { spoiler ? "" : summary }
    var category: String { type == "game" ? "sports" : ["movie","airing"].contains(type) ? "movies" : "shows" }
    var episodeLine: String {
        if let season, let episode { return "S\(season) · E\(episode)"+(title.isEmpty || spoiler ? "" : " · "+title) }
        return title
    }
    static func saved(_ row: Row) -> CalendarRelease? {
        guard !row.text("id").isEmpty else { return nil }
        let name=row.text("name").isEmpty ? row.text("title") : row.text("name")
        let type=row.text("type") == "airing" ? "airing" : "plan"
        return CalendarRelease(id:row.text("id"),contentID:row.text("content"),type:type,name:name,title:row.text("chName"),
            poster:row.text("poster"),background:row.text("background"),network:row.text("chName").isEmpty ? row.text("net") : row.text("chName"),
            summary:"",channelKey:row.text("ch"),date:ProgrammeDates.time(row),savedRow:row)
    }
    static func filtered(_ rows: [CalendarRelease], tab: String, kind: String, hideWatched:Bool = false, now: Date = .now, calendar: Calendar = .current) -> [CalendarRelease] {
        let today=calendar.startOfDay(for:now)
        let cutoff=calendar.date(byAdding:.day,value:-14,to:today) ?? today
        let end=calendar.date(byAdding:.day,value:130,to:today) ?? today
        return rows.filter { row in
            guard kind == "all" || (kind == "on-tv" ? !row.channelKey.isEmpty : row.category == kind) else { return false }
            guard let date=row.date else { return tab == "upcoming" }
            if tab == "recent" { return date>=cutoff && date<=now && !(hideWatched && row.watched) }
            if tab == "airing" { return calendar.isDate(date,inSameDayAs:now) }
            return date>=today && date<=end
        }.sorted {
            let left=$0.date ?? .distantFuture, right=$1.date ?? .distantFuture
            return left == right ? $0.id<$1.id : tab == "recent" ? left>right : left<right
        }
    }
}

enum CalendarReleaseDates {
    static func dayKey(_ date: Date, calendar: Calendar = .current) -> String {
        let parts=calendar.dateComponents([.year,.month,.day],from:date)
        return String(format:"%04d-%02d-%02d",parts.year ?? 0,parts.month ?? 0,parts.day ?? 0)
    }
    static func timestamp(_ value: Any?) -> Date? {
        guard let value else { return nil }
        let text=String(describing:value)
        if let number=Double(text), number>0 { return Date(timeIntervalSince1970:number>100_000_000_000 ? number/1000 : number) }
        let formatter=ISO8601DateFormatter()
        formatter.formatOptions=[.withInternetDateTime,.withFractionalSeconds]
        if let date=formatter.date(from:text) { return date }
        formatter.formatOptions=[.withInternetDateTime]
        if let date=formatter.date(from:text) { return date }
        guard text.count == 10 else { return nil }
        let local=DateFormatter(); local.locale=Locale(identifier:"en_US_POSIX"); local.dateFormat="yyyy-MM-dd"
        return local.date(from:text)
    }
    static func week(_ date: Date, calendar: Calendar = .current) -> Date {
        let offset=(calendar.component(.weekday,from:date)-calendar.firstWeekday+7)%7
        return calendar.date(byAdding:.day,value:-offset,to:calendar.startOfDay(for:date)) ?? date
    }
    static func seasons(_ rows: [Row], now: Date = .now, calendar: Calendar = .current) -> [Row] {
        let from=dayKey(calendar.date(byAdding:.day,value:-40,to:now) ?? now,calendar:calendar)
        let to=dayKey(calendar.date(byAdding:.day,value:130,to:now) ?? now,calendar:calendar)
        return Array(rows.filter { row in
            let start=row.text("premiereDate"), end=row.text("endDate")
            return (Int(row.text("id")) ?? 0)>0 && (end.isEmpty || end>=from) && (start.isEmpty || start<=to) && (!start.isEmpty || end.isEmpty)
        }.suffix(2))
    }
}

struct CalendarEpisodeDate {
    let season, episode: Int
    let title, thumbnail, network, summary: String
    let date: Date
    let runtime: Int
    let tags: [String]
    let streaming: Bool
    static func parse(_ row: Row, show: Row, count: Int?) -> CalendarEpisodeDate? {
        let released=row.text("airstamp").isEmpty ? row.text("airdate") : row.text("airstamp")
        guard let season=Int(row.text("season")),season>0,let episode=Int(row.text("number")),episode>0,
              let date=CalendarReleaseDates.timestamp(released) else { return nil }
        var tags: [String] = []
        if episode == 1 { tags.append(season == 1 ? "Series premiere" : "Season premiere") }
        if count == episode { tags.append("Season finale") }
        let network=(show["network"] as? Row)?.text("name") ?? (show["webChannel"] as? Row)?.text("name") ?? ""
        let summary=row.text("summary").replacingOccurrences(of:"<[^>]*>",with:"",options:.regularExpression).replacingOccurrences(of:"&amp;",with:"&")
        return CalendarEpisodeDate(season:season,episode:episode,title:row.text("name"),thumbnail:(row["image"] as? Row)?.text("medium") ?? "",
            network:network,summary:String(summary.prefix(1500)),date:date,runtime:Int(row.text("runtime")) ?? 0,tags:tags,streaming:show["webChannel"] is Row)
    }
    func release(_ seed: CalendarSeed, show: CalendarShowDates) -> CalendarRelease {
        CalendarRelease(id:"ep|\(seed.id)|\(season)|\(episode)",contentID:seed.id,type:"episode",name:show.name.isEmpty ? seed.name : show.name,title:title,
            poster:seed.poster.isEmpty ? show.poster : seed.poster,background:seed.background.isEmpty ? thumbnail : seed.background,network:network,summary:summary,
            channelKey:"",date:date,season:season,episode:episode,runtime:runtime,tags:tags,streaming:streaming,
            seriesArtwork:seed.background.isEmpty ? show.poster : seed.background)
    }
}

struct CalendarShowDates {
    let name, poster: String
    let episodes: [CalendarEpisodeDate]
    let fetchedAt: Date
}

@MainActor final class CalendarDatesSource {
    static let shared=CalendarDatesSource()
    typealias Reader = (String) async throws -> Any?
    private let reader: Reader?
    private var nextRequest=Date.distantPast
    private var cache: [String:CalendarShowDates] = [:]
    private var order: [String] = []
    init(reader: Reader? = nil) { self.reader=reader }
    private func get(_ path: String) async throws -> Any? {
        try Task.checkCancellation()
        if let reader { return try await reader(path) }
        let now=Date(), slot=max(now,nextRequest)
        nextRequest=slot.addingTimeInterval(0.52)
        let wait=slot.timeIntervalSince(now)
        if wait>0 { try await Task.sleep(nanoseconds:UInt64(wait*1_000_000_000)) }
        try Task.checkCancellation()
        guard path.hasPrefix("/"),let url=URL(string:"https://api.tvmaze.com"+path) else { throw Failure("Invalid episode metadata address.") }
        var request=URLRequest(url:url,timeoutInterval:20); request.httpShouldHandleCookies=false
        let (data,response)=try await URLSession.shared.data(for:request)
        let code=(response as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { return nil }
        guard code == 200, data.count<=512*1024 else { throw Failure("Episode dates could not load.") }
        return try JSONSerialization.jsonObject(with:data)
    }
    func schedule(_ seed: CalendarSeed, now: Date = .now, force: Bool = false) async throws -> CalendarShowDates? {
        guard seed.type == "series",seed.id.range(of:"^tt[0-9]+$",options:.regularExpression) != nil else { return nil }
        if !force,let saved=cache[seed.id],now.timeIntervalSince(saved.fetchedAt)<3*3600 { return saved }
        guard let show=try await get("/lookup/shows?imdb="+seed.id) as? Row,
              (show["externals"] as? Row)?.text("imdb") == seed.id,let id=Int(show.text("id")) else { return nil }
        let seasons=CalendarReleaseDates.seasons(try await get("/shows/\(id)/seasons") as? [Row] ?? [],now:now)
        var episodes: [CalendarEpisodeDate] = []
        for season in seasons {
            guard let id=Int(season.text("id")) else { continue }
            let rows=try await get("/seasons/\(id)/episodes") as? [Row] ?? []
            episodes += rows.compactMap { CalendarEpisodeDate.parse($0,show:show,count:Int(season.text("episodeOrder"))) }
        }
        try Task.checkCancellation()
        episodes.sort { $0.date<$1.date }
        var unique=Set<String>()
        episodes=episodes.filter { $0.date>=now.addingTimeInterval(-62*86400) && unique.insert("\($0.season):\($0.episode)").inserted }
        let split=episodes.firstIndex { $0.date>now } ?? episodes.count
        let upcoming=min(episodes.count-split,max(30,60-split)),past=min(split,60-upcoming)
        let kept=Array(episodes[(split-past)..<(split+upcoming)])
        let result=CalendarShowDates(name:show.text("name"),poster:(show["image"] as? Row)?.text("medium") ?? "",episodes:kept,fetchedAt:now)
        cache[seed.id]=result; order.removeAll { $0 == seed.id }; order.append(seed.id)
        while order.count>150 { cache.removeValue(forKey:order.removeFirst()) }
        return result
    }
    func airing(_ date: Date, country: String = "US") async throws -> [CalendarRelease] {
        let day=CalendarReleaseDates.dayKey(date)
        guard country.range(of:"^[A-Z]{2}$",options:.regularExpression) != nil else { return [] }
        var output: [CalendarRelease] = [],seen=Set<String>()
        for path in ["/schedule?country=\(country)&date=\(day)","/schedule/web?country=\(country)&date=\(day)","/schedule/web?country=&date=\(day)"] {
            for row in try await get(path) as? [Row] ?? [] {
                let embedded=row["_embedded"] as? Row
                let show=(row["show"] as? Row) ?? (embedded?["show"] as? Row) ?? [:]
                guard let showID=Int(show.text("id")),showID>0 else { continue }
                let id=(show["externals"] as? Row)?.text("imdb") ?? ""
                let content=id.isEmpty ? "tvmaze:"+String(showID) : id
                guard let episode=CalendarEpisodeDate.parse(row,show:show,count:nil) else { continue }
                let seed=CalendarSeed(id:content,type:"series",name:show.text("name"),poster:"",background:"",reason:"")
                let metadata=CalendarShowDates(name:show.text("name"),poster:(show["image"] as? Row)?.text("medium") ?? "",episodes:[],fetchedAt:date)
                let release=episode.release(seed,show:metadata)
                if seen.insert(release.id).inserted { output.append(release) }
            }
        }
        return output
    }
}
