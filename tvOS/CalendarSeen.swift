import Foundation

struct CalendarSeen {
    struct Position: Hashable, Comparable {
        let season,episode: Int
        static func < (a:Self,b:Self) -> Bool { a.season == b.season ? a.episode<b.episode : a.season<b.season }
        func ahead(of previous:Self) -> Bool {
            self>previous && !(season == previous.season && episode == previous.episode+1) &&
                !(season == previous.season+1 && episode == 1)
        }
    }
    struct Seen { var furthest: Position?; var marks=Set<Position>() }
    private var values: [String:Seen] = [:]
    init(progress:[Row] = [],watched:[Row] = []) {
        for row in progress { note(row,done:Self.completed(row)) }
        for row in watched { note(row,done:true) }
    }
    private mutating func note(_ row:Row,done:Bool) {
        let id=row.text("content_id").isEmpty ? row.text("contentId") : row.text("content_id")
        let kind=row.text("content_type").isEmpty ? row.text("contentType") : row.text("content_type")
        guard !id.isEmpty else { return }
        let position:Position?
        if let s=Int(row.text("season")),s>=0,let e=Int(row.text("episode")),e>=0 { position=Position(season:s,episode:e) }
        else { position=nil }
        let type=kind == "movie" ? "movie" : position == nil ? "" : "series"
        guard !type.isEmpty,position != nil || (type == "movie" && done) else { return }
        let key=type+"|"+id
        var seen=values[key] ?? Seen()
        if type == "series",let position,seen.furthest == nil || position>seen.furthest! { seen.furthest=position }
        if done { seen.marks.insert(type == "movie" ? Position(season:0,episode:0) : position!) }
        values[key]=seen
    }
    static func completed(_ row:Row) -> Bool {
        let source=row.text("source")
        guard !["simkl_playback","mdblist_playback"].contains(source),row["isProviderPlaybackPosition"] as? Bool != true else { return false }
        let override=Double(row.text("completionThresholdOverride")) ?? 0
        let threshold=override>0 && override<=1 ? override : source.hasPrefix("mdblist") && source != "mdblist_local" ? 0.8 : 0.9
        if let percent=Double(row.text("progress_percent")) ?? Double(row.text("progressPercent")) { return percent/100>=threshold }
        let position=Double(row.text("position_ms")) ?? Double(row.text("positionMs")) ?? Double(row.text("position")) ?? 0
        let duration=Double(row.text("duration_ms")) ?? Double(row.text("durationMs")) ?? Double(row.text("duration")) ?? 0
        return duration>0 && position/duration>=threshold
    }
    func status(_ entry:CalendarRelease) -> (watched:Bool,spoiler:Bool) {
        let type=entry.type == "movie" ? "movie" : entry.season != nil && entry.episode != nil ? "series" : ""
        guard !type.isEmpty,let seen=values[type+"|"+entry.contentID] else { return (false,false) }
        let pos=Position(season:entry.season ?? 0,episode:entry.episode ?? 0)
        let watched=seen.marks.contains(pos) || (seen.furthest.map { pos<$0 } ?? false)
        return (watched,!watched && (seen.furthest.map { pos.ahead(of:$0) } ?? false))
    }
    static func protect(_ entry:CalendarRelease,seen:Self?,hideSpoilers:Bool) -> CalendarRelease {
        let status=seen?.status(entry)
        var result=entry
        result.watched=status?.watched ?? false
        result.spoiler=hideSpoilers && (status?.spoiler ?? (entry.season != nil && entry.episode != nil))
        return result
    }
}
