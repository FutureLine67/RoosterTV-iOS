import Foundation
import CryptoKit

enum PlaylistMedia {
    static func catalog(_ text: String, playlist: String, type: String, search: String) -> [Show] {
        let episodePattern = try! NSRegularExpression(pattern: #"(?i)^(.+?)[ ._-]+S(\d{1,3})E(\d{1,4})(?:\b|[ ._-])"#)
        var header = ""
        var entries: [Show] = []
        var seriesIndices: [String: Int] = [:]
        for raw in text.split(whereSeparator: { $0.isNewline }) {
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("#EXTINF:") { header = line; continue }
            guard !line.hasPrefix("#") else { continue }
            defer { header = "" }
            guard !header.isEmpty, let url = URL(string:line), url.scheme == "https", url.host != nil,
                  let comma = header.firstIndex(of:",") else { continue }
            let name = String(header[header.index(after:comma)...]).trimmingCharacters(in:.whitespaces)
            guard !name.isEmpty else { continue }
            let identifier = SHA256.hash(data:Data(line.utf8)).map { String(format:"%02x",$0) }.joined()
            let path = url.path.lowercased()
            let title = name as NSString
            if let match = episodePattern.firstMatch(in:name,range:NSRange(location:0,length:title.length)) {
                let series = title.substring(with:match.range(at:1))
                guard type == "series", search.isEmpty || series.localizedCaseInsensitiveContains(search) else { continue }
                let row: Row = ["direct":url, "id":identifier, "title":name,
                    "season":title.substring(with:match.range(at:2)), "episode":title.substring(with:match.range(at:3))]
                if let index = seriesIndices[series] { entries[index].items.append(row) }
                else {
                    seriesIndices[series] = entries.count
                    entries.append(Show(id:playlist+":series:"+series,type:type,name:series,poster:"",playlist:playlist,items:[row]))
                }
            } else if type == "movie", !path.contains("/live/"), !path.contains("/series/"),
                      path.contains("/movie/") || ["mp4","m4v","mov","mkv"].contains(url.pathExtension.lowercased()),
                      search.isEmpty || name.localizedCaseInsensitiveContains(search) {
                entries.append(Show(id:playlist+":movie:"+identifier,type:type,name:name,
                                    poster:"",playlist:playlist,items:[["direct":url]]))
            }
        }
        return entries
    }
}
