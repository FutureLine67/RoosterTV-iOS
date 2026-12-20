import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

struct TVProgramme: Identifiable {
    let title: String
    let start, stop: Date
    var description = ""
    var category = ""
    var episode = ""
    var poster = ""
    var id: Date { start }

    static func image(_ value: String) -> String {
        guard value.count <= 2048, let url=URL(string:value),
              ["http","https"].contains(url.scheme?.lowercased() ?? ""),
              url.host != nil, url.user == nil, url.password == nil else { return "" }
        return value
    }
    static func episodeLabel(_ raw: String, system: String) -> String {
        guard system == "xmltv_ns" else { return String(raw.trimmingCharacters(in:.whitespacesAndNewlines).prefix(80)) }
        let parts=raw.components(separatedBy:".")
        func number(_ index: Int) -> Int? {
            guard parts.indices.contains(index),
                  let value=Int(parts[index].components(separatedBy:"/")[0].trimmingCharacters(in:.whitespacesAndNewlines)),
                  value>=0, value<100000 else { return nil }
            return value+1
        }
        return (number(0).map { "S\($0)" } ?? "") + (number(1).map { "E\($0)" } ?? "")
    }
    static func xtream(_ row: [String:Any], now: Date = .now) -> Self? {
        func text(_ key: String) -> String { row[key] as? String ?? "" }
        func decoded(_ key: String, limit: Int) -> String {
            let raw=String(text(key).prefix(limit*4))
            let value=Data(base64Encoded:raw).flatMap { String(data:$0,encoding:.utf8) } ?? raw
            return String(value.trimmingCharacters(in:.whitespacesAndNewlines).prefix(limit))
        }
        func timestamp(_ key: String) -> Double? {
            if let value=row[key] as? NSNumber { return value.doubleValue }
            return Double(text(key))
        }
        guard let start=timestamp("start_timestamp"), let stop=timestamp("stop_timestamp"),
              start.isFinite, stop.isFinite, stop>start, stop>now.timeIntervalSince1970 else { return nil }
        let poster=["cover","icon","poster","image"].map { image(text($0)) }.first { !$0.isEmpty } ?? ""
        return Self(title:decoded("title",limit:512),start:Date(timeIntervalSince1970:start),stop:Date(timeIntervalSince1970:stop),
                    description:decoded("description",limit:4096),category:String(text("category").prefix(128)),
                    episode:episodeLabel(text("episode_num"),system:"onscreen"),poster:poster)
    }
}

final class ProgrammeParser: NSObject, XMLParserDelegate {
    private var channel = "", field: String?, episodeSystem = "", poster = ""
    private var values: [String:String] = [:]
    private var start: Date?, stop: Date?
    private let clock: Date
    private let limits = ["title":512,"desc":4096,"category":128,"episode-num":80]
    var channels: [String:[TVProgramme]] = [:]
    init(now: Date = .now) { clock=now;super.init() }
    private let formatter: DateFormatter = {
        let value=DateFormatter();value.locale=Locale(identifier:"en_US_POSIX")
        value.timeZone=TimeZone(secondsFromGMT:0);value.dateFormat="yyyyMMddHHmmss Z"
        return value
    }()
    private func date(_ raw: String?) -> Date? {
        guard let raw else { return nil }
        return formatter.date(from:raw.count == 14 ? raw+" +0000" : raw)
    }
    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String:String]) {
        if name == "programme" {
            channel=attributes["channel"] ?? "";start=date(attributes["start"]);stop=date(attributes["stop"])
            values=[:];field=nil;episodeSystem="";poster=""
        } else if !channel.isEmpty, limits[name] != nil, values[name] == nil {
            field=name;values[name]=""
            if name == "episode-num" { episodeSystem=attributes["system"] ?? "onscreen" }
        } else if !channel.isEmpty, name == "icon", poster.isEmpty {
            poster=TVProgramme.image(attributes["src"] ?? "")
        }
    }
    private func append(_ text: String) {
        guard let field, let limit=limits[field] else { return }
        let current=values[field] ?? ""
        if current.count<limit { values[field]=current+text.prefix(limit-current.count) }
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) { append(string) }
    func parser(_ parser: XMLParser, foundCDATA data: Data) { append(String(decoding:data,as:UTF8.self)) }
    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        if name == field { field=nil }
        guard name == "programme" else { return }
        defer { channel="";field=nil }
        guard let start, let stop, stop>start, stop>clock, start<clock.addingTimeInterval(48*3600), !channel.isEmpty else { return }
        func value(_ key: String) -> String { (values[key] ?? "").trimmingCharacters(in:.whitespacesAndNewlines) }
        channels[channel,default:[]].append(TVProgramme(title:value("title"),start:start,stop:stop,
            description:value("desc"),category:value("category"),episode:TVProgramme.episodeLabel(value("episode-num"),system:episodeSystem),poster:poster))
    }
}
