import Foundation

struct LocalStation: Identifiable, Equatable {
    let call, number, network, city, distance: String
    var sub = false
    var id: String { [call,number,network].joined(separator:"|") }
    var title: String { [network,call].filter { !$0.isEmpty }.joined(separator:"  ") }
    var detail: String { [city,distance].filter { !$0.isEmpty }.joined(separator:" · ") }
    init(_ row: Row) {
        call=row.text("callsign"); number=row.text("channel"); network=row.text("network")
        city=row.text("location"); distance=row.text("distance")
    }
}
struct LocalStationMatch: Identifiable {
    let station: LocalStation
    let channels: [Channel]
    var id: String { station.id }
    var logo: String { channels.first?.logo ?? "" }
}
struct LocalStationFeed {
    let channel: Channel
    let words: String
}

enum StationMatcher {
    private static let separators = try! NSRegularExpression(pattern:"[^A-Z0-9]+")
    static func normalize(_ text: String) -> String {
        let upper=text.uppercased()
        let words=separators.stringByReplacingMatches(in:upper,range:NSRange(upper.startIndex...,in:upper),withTemplate:" ")
        return " " + words.trimmingCharacters(in:.whitespaces).replacingOccurrences(of:"SAINT ",with:"ST ") + " "
    }
    static func index(_ channels: [Channel]) -> [LocalStationFeed] {
        channels.map { LocalStationFeed(channel:$0,words:normalize([$0.name,$0.guide,$0.group].joined(separator:" "))) }
    }
    static func rank(_ station: LocalStation, feeds: [LocalStationFeed]) -> [Channel] {
        let call=station.call.uppercased().replacingOccurrences(of:"[- ]?(TV|DT|LP|LD|CD)$",with:"",options:.regularExpression).trimmingCharacters(in:.whitespaces)
        var network=normalize(station.network).trimmingCharacters(in:.whitespaces)
        if network.hasPrefix("THE ") { network=String(network.dropFirst(4)) }
        let city=normalize(String(station.city.split(separator:",",maxSplits:1).first ?? "")).trimmingCharacters(in:.whitespaces)
        let pieces=station.number.split(separator:".",omittingEmptySubsequences:false)
        let major=pieces.first.map(String.init) ?? "", minor=pieces.count>1 ? String(pieces[1]) : ""
        let callPattern=call.count>=3 ? try? NSRegularExpression(pattern:" "+NSRegularExpression.escapedPattern(for:call)+"(?: ?(?:DT|TV|HD|LD|LP|CD))?(?: ?([0-9]{1,2}))? ") : nil
        let generic=["","INDEPENDENT","LOCAL STATION","RELIGIOUS","UNKNOWN"].contains(network)
        let networkPattern=generic ? nil : try? NSRegularExpression(pattern:" "+NSRegularExpression.escapedPattern(for:network)+"(?:[0-9]{1,2})? ")
        var ranked: [(Int,Int,Channel)] = []
        for (index,feed) in feeds.enumerated() {
            let text=feed.words, hasCity=city.count>=3 && feed.words.contains(" "+city+" ")
            if !hasCity && (callPattern == nil || !text.contains(" "+call)) { continue }
            let range=NSRange(text.startIndex...,in:text)
            let match=callPattern?.firstMatch(in:text,range:range)
            let hasNetwork=networkPattern?.firstMatch(in:text,range:range) != nil
            let hasNumber = !major.isEmpty && (text.contains(" "+major+" ") || text.contains(" "+network+major+" "))
            let exactSub = !minor.isEmpty && (text.contains(" "+major+" "+minor+" ") || text.contains(" "+call+"DT"+minor+" ") || text.contains(" "+call+" DT"+minor+" "))
            let suffixRange=match?.range(at:1)
            let suffix: String
            if let suffixRange, let value=Range(suffixRange,in:text) { suffix=String(text[value]) } else { suffix="" }
            if station.sub && !exactSub && !hasNetwork { continue }
            if !station.sub && !hasNetwork && !suffix.isEmpty && suffix != "1" && suffix != major { continue }
            let base: Int
            if match != nil && exactSub { base=150 }
            else if match != nil && (hasNetwork || !station.sub) { base=110 }
            else if hasCity && hasNetwork { base=70 }
            else { continue }
            ranked.append((base+(hasNetwork ? 10:0)+(hasNumber ? 6:0)+(hasCity ? 4:0),index,feed.channel))
        }
        return ranked.sorted { $0.0 == $1.0 ? $0.1 < $1.1 : $0.0 > $1.0 }.map { $0.2 }
    }
    static func stations(_ rows: [Row], channels: [Channel]) -> [LocalStationMatch] {
        let feeds=index(channels)
        var seen=Set<String>(), result: [(Int,LocalStationMatch)] = []
        for row in rows {
            let station=LocalStation(row)
            guard !station.call.trimmingCharacters(in:.whitespaces).isEmpty, seen.insert(station.id).inserted else { continue }
            result.append((result.count,LocalStationMatch(station:station,channels:rank(station,feeds:feeds))))
        }
        return result.sorted {
            let left = !$0.1.channels.isEmpty, right = !$1.1.channels.isEmpty
            return left == right ? $0.0 < $1.0 : left
        }.map { $0.1 }
    }
}
