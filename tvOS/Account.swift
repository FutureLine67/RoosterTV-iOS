#if FULL && STORE
#error("Select exactly one Apple TV edition.")
#endif

import SwiftUI
import AVKit

typealias Row = [String: Any]
extension Dictionary where Key == String, Value == Any {
    func text(_ field: String) -> String { self[field] as? String ?? (self[field] as? NSNumber)?.stringValue ?? "" }
    func rows(_ field: String) -> [Row] { self[field] as? [Row] ?? [] }
}
let backend = "https://api.roostertv.app"
let site = "https://roostertv.app"

// Keep API credentials and website sessions scoped to their own routes.
enum RoosterRoute {
    case supabase, account, feedback, other

    init(_ url: URL) {
        guard url.scheme == "https", url.host?.lowercased() == "api.roostertv.app",
              url.port == nil, url.user == nil, url.password == nil else {
            self = .other
            return
        }
        let path = url.standardized.path
        if path.hasPrefix("/api/account/") { self = .account }
        else if path == "/api/feedback" { self = .feedback }
        else if ["/auth/v1/", "/rest/v1/", "/functions/v1/", "/storage/v1/"].contains(where: { path.hasPrefix($0) }) {
            self = .supabase
        } else { self = .other }
    }
}

let cloud = backend + "/functions/v1/livetv-cloud/v1"
#if FULL
let cinema = "https://v3-cinemeta.strem.io"
#endif
let subs = "https://opensubtitles-v3.strem.io"
#endif
func escape(_ value: String) -> String {
    value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
}
struct Failure: LocalizedError {
    let errorDescription: String?
    init(_ message: String) { errorDescription = message }
}
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
private let privateSession = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)

struct Channel: Identifiable, Equatable {
    let id, name, logo, guide, playlist, stream: String
    let direct: URL?
    var group = ""
    var number = ""
    var terms: Set<String> {
        Set((name+" "+guide).uppercased().components(separatedBy:CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty })
    }
}
struct Card: Identifiable {
    let id, title, subtitle, logo: String
    var channels: [Channel] = []
    var score = ""
}
struct Show: Identifiable, Codable {
    let id, type, name, poster: String
    var background = ""
    var description = ""
    var playlist = ""
    var items: [Row] = []
    private enum CodingKeys: String, CodingKey {
        case id, type, name, poster, background, description, playlist
    }
}
struct Playing: Identifiable {
    let id = UUID()
    let url: URL
    var episode = ""
}
@MainActor final class Account: ObservableObject {
    var libraryServers: [LibraryServer] = []
    @Published var guest = false
    @Published var playlists: [Row] = []
    @Published var addons: [Row] = []
    @Published var needsSource = false
    var addonProfile = 1
    @Published var profiles: [Row] = []
    @Published var profile = 0
    @Published var channels: [Channel] = []
    @Published var guideFavorites: [String] = []
    @Published var guideRecents: [String] = []
    @Published var guideSaving = false
    @Published var guideLoaded = false
    var guidePreferenceOwner = ""
    var guideURLs: [String: URL] = [:]
    var cachedGuide: (url: URL, expires: Date, channels: [String: [TVProgramme]])?
    @Published var local: [Card] = []
    @Published var localMatches: [LocalStationMatch] = []
    @Published var localArea = ""
    @Published var localLoading = false
    private var localRequest = UUID()
    @Published var sports: [Card] = []
    @Published var catalog: [Show] = []
    @Published var library: [Show] = []
    @Published var libraryReady = false
    var libraryRevision = UUID()
    @Published var zip = ""
    @Published var playing: Playing?
    @Published var error = ""
    @Published var busy = false
    @Published var feedbackStatus = ""
    private var token = ""
    private(set) var generation = UUID()
    private var catalogRequest = UUID()
    @Published var icons: [Row] = []
    @Published var importing = false
    @Published var updateNotice = ""
    func checkUpdates(automatic: Bool = false) async throws {
        let listing = try await object(site+"/downloads/tvos/info")
        guard let version = listing["version"] as? String else { throw Failure("Could not check for updates.") }
        let installed = Bundle.main.object(forInfoDictionaryKey:"RoosterRelease") as? String ?? ""
        let newer = version.compare(installed,options:.numeric) == .orderedDescending
        if newer { updateNotice = "RoosterTV " + version + " is available at " + site + "/#downloads. Sign the Apple TV package before installation." }
        else if !automatic { updateNotice = "You are using the latest version." }
    }
    func request(_ path: String, _ body: Row? = nil, method: String? = nil, emptyOnNotFound: Bool = false) async throws -> Any {
        guard let url = URL(string:path), url.scheme == "https", url.user == nil, url.password == nil else { throw Failure("Invalid address.") }
        var request = URLRequest(url:url, timeoutInterval:35)
        request.httpShouldHandleCookies = false
        if let body {
            request.httpMethod = "POST"
            request.httpBody = try JSONSerialization.data(withJSONObject:body)
            request.setValue("application/json",forHTTPHeaderField:"Content-Type")
        }
        if let method { request.httpMethod = method }
        let route = RoosterRoute(url)
        if route == .supabase {
            request.setValue(Bundle.main.object(forInfoDictionaryKey:"RoosterKey") as? String,forHTTPHeaderField:"apikey")
        }
        if route != .other && !token.isEmpty {
            if route == .account {
                let cookie = try JSONSerialization.data(withJSONObject:["access_token":token]).base64EncodedString()
                    .replacingOccurrences(of:"+",with:"-").replacingOccurrences(of:"/",with:"_").replacingOccurrences(of:"=",with:"")
                request.setValue("rooster_site_session="+cookie,forHTTPHeaderField:"Cookie")
            } else { request.setValue("Bearer "+token,forHTTPHeaderField:"Authorization") }
        }
        let (data, response) = try await (route == .other ? URLSession.shared : privateSession).data(for:request)
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 && emptyOnNotFound { return Row() }
        guard (200..<300).contains(code) else {
            if code == 503 { throw Failure("Service under maintenance. Please try again later.") }
            if code == 401 { throw Failure("Your session expired or the sign-in details are incorrect.") }
            if code == 409 { throw Failure("The source already exists or the setup changed. Refresh your sources and try again.") }
            if code == 429 { throw Failure("Please wait and try again later.") }
            throw Failure("Request failed (\(code)). Check your settings and try again.")
        }
        if data.isEmpty { return Row() }
        return try JSONSerialization.jsonObject(with:data)
    }
    func object(_ path: String, _ body: Row? = nil) async throws -> Row {
        try await request(path,body) as? Row ?? [:]
    }
    func run(_ job: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        Task {
            defer { busy = false }
            do { try await job() } catch { self.error = error.localizedDescription }
        }
    }
    func signIn(_ email: String, _ password: String) async throws {
        let session = try await object(backend+"/auth/v1/token?grant_type=password",["email":email,"password":password])
        token = session.text("access_token")
        guard !token.isEmpty else { throw Failure("Sign-in failed.") }
        profiles = try await object(backend+"/api/account/profiles").rows("profiles")
        try? await loadIcons()
        if profiles.isEmpty { throw Failure("No profiles found. Create a profile in your RoosterTV account.") }
    }
    func signOut() {
        guideFavorites = []; guideRecents = []; guideSaving = false; guideLoaded = false; guidePreferenceOwner = ""
        generation = UUID()
        libraryServers = []
        localRequest = UUID(); localMatches = []; localArea = ""; localLoading = false
        library = []; libraryReady = false; libraryRevision = UUID()
        token = ""; profiles = []; importing = false; icons = []; profile = 0; channels = []; local = []; sports = []; zip = ""; catalog = []
        playing = nil; feedbackStatus = ""
        guest = false; needsSource = false; playlists = []; addons = []; addonProfile = 1
    }
    func select(_ row: Row, pin: String) async throws {
        guard let id = Int(row.text("profileIndex")), id > 0 else { throw Failure("Invalid profile.") }
        if row["pinEnabled"] as? Bool == true {
            let value = try await request(backend+"/rest/v1/rpc/verify_profile_pin",["p_profile_id":id,"p_pin":pin])
            let result = (value as? Row) ?? (value as? [Row])?.first
            guard result?["unlocked"] as? Bool == true else { throw Failure("Incorrect profile PIN.") }
        }
        addonProfile = row["usesPrimaryAddons"] as? Bool == true ? 1 : id
        try await readSources(profileId:id)
        enter(id)
    }

    func enter(_ id: Int) {
        generation = UUID()
        guideFavorites = []; guideRecents = []; guideSaving = false; guideLoaded = false; guidePreferenceOwner = ""
        localRequest = UUID(); localMatches = []; localArea = ""; localLoading = false
        importing = false; channels = []; local = []; zip = ""
        guideURLs = [:]; cachedGuide = nil
        library = []; libraryReady = false; libraryRevision = UUID()
        needsSource = !hasSources
        profile = id
        let current = generation
        guard hasSources else { return }
        Task {
            do { try await loadChannels(current) }
            catch { if current == generation { self.error = "Could not load TV channels. Check your account playlists and retry." } }
        }
    }
    func loadChannels(_ current: UUID? = nil) async throws {
        let session = current ?? generation
        guard !importing, generation == session else { return }
        importing = true
        defer { if generation == session { importing = false } }
        if current == nil { try await readSources() }
        guard generation == session else { return }
        let sources = playlists
        var result: [Channel] = []
        var guides: [String: URL] = [:]
        for source in sources where source["enabled"] as? Bool != false && source["importLive"] as? Bool != false {
            guard generation == session else { return }
            let id = source.text("id")
            let query = cloud+"/catalog?playlistId="+escape(id)+"&kind="
            if source.text("type") == "m3u" {
                let text: String
                if guest {
                    guard let cached = try? await guestPlaylist(source.text("url")) else { continue }
                    text = cached
                } else {
                    let list = try? await request(query+"m3u")
                    text = (list as? Row)?.text("text") ?? (list as? String ?? "")
                }
                var info = ""
                let header = text.prefix { !$0.isNewline }
                for attribute in ["url-tvg", "x-tvg-url"] {
                    if let start = header.range(of: attribute + "=\"", options: .caseInsensitive),
                       let url = URL(string: String(header[start.upperBound...].prefix { $0 != "\"" && $0 != "," })),
                       ["http", "https"].contains(url.scheme?.lowercased() ?? "") {
                        guides[id] = url
                        break
                    }
                }
                var cursor = text.startIndex
                var processed = 0
                while cursor < text.endIndex {
                    let end = text[cursor...].firstIndex(where: { $0.isNewline }) ?? text.endIndex
                    let line = String(text[cursor..<end])
                    cursor = end == text.endIndex ? end : text.index(after:end)
                    processed += 1
                    if processed % 400 == 0 {
                        await Task.yield()
                        guard generation == session else { return }
                    }
                    if line.hasPrefix("#EXTINF") { info = line; continue }
                    guard !info.isEmpty, line.hasPrefix("https://"), let url = URL(string:line) else { continue }
                    func attr(_ key: String) -> String {
                        guard let field = info.range(of:key+"=\"") else { return "" }
                        return String(info[field.upperBound...].prefix { $0 != "\"" })
                    }
                    result.append(Channel(id:id+"-"+String(result.count),name:String(info.split(separator:",").last ?? ""),logo:attr("tvg-logo"),guide:attr("tvg-id"),playlist:id,stream:"",direct:url,group:attr("group-title"),number:attr("tvg-chno")))
                    info = ""
                }
            } else {
                let categories = (try? await request(query+"live&action=get_live_categories")) as? [Row] ?? []
                guard generation == session else { return }
                let groupNames = Dictionary(categories.map { ($0.text("category_id"),$0.text("category_name")) },uniquingKeysWith:{ first,_ in first })
                let rows = (try? await request(query+"live&action=get_live_streams")) as? [Row] ?? []
                for (offset,row) in rows.enumerated() where !row.text("stream_id").isEmpty {
                    if offset % 200 == 0 {
                        await Task.yield()
                        guard generation == session else { return }
                    }
                    let sid = row.text("stream_id")
                    result.append(Channel(id:id+"-"+sid,name:row.text("name"),logo:row.text("stream_icon"),guide:row.text("epg_channel_id"),playlist:id,stream:sid,direct:nil,group:groupNames[row.text("category_id")] ?? "",number:row.text("num")))
                }
            }
        }
        guard generation == session else { return }
        channels = result
        guideURLs = guides
        cachedGuide = nil
        importing = false
        needsSource = !hasSources
        if guest { return }
        try? await loadLocal(nil)
        guard generation == session else { return }
        try? await loadSports()
    }
    func channelPlayback(_ channel: Channel) async throws -> Playing {
        if let url = channel.direct { return Playing(url:url) }
        let owner = guideOwner
        let query = cloud+"/stream-ticket?kind=live&ext=m3u8&playlistId="+escape(channel.playlist)+"&id="+escape(channel.stream)
        let ticket = try await object(query).text("ticket")
        guard !ticket.isEmpty, let url = URL(string:backend+"/api/livetv/hls?ticket="+escape(ticket)) else { throw Failure("No playable stream was found.") }
        guard guideOwner == owner else { throw CancellationError() }
        return Playing(url:url)
    }
    func play(_ channel: Channel) async throws {
        let owner=guideOwner
        let item=try await channelPlayback(channel)
        guard guideOwner == owner else { throw CancellationError() }
        rememberGuideChannel(channel)
        playing=item
    }
    func loadLocal(_ newZip: String?) async throws {
        let id = profile, session = generation, token = UUID()
        if let value = newZip, value.range(of:"^[0-9]{5}$",options:.regularExpression) == nil { throw Failure("Enter a five-digit ZIP.") }
        localRequest = token; localLoading = true
        defer { if localRequest == token { localLoading = false } }
        let response = try await object(backend+"/api/account/local-channels?profile=\(id)&starred=1"+(newZip.map{"&zip="+$0} ?? ""))
        try Task.checkCancellation()
        guard profile == id && generation == session && localRequest == token else { return }
        if response["saved"] as? Bool == false || response["error"] != nil { throw Failure("The ZIP could not be saved. Check it and try again.") }
        zip = response.text("zip")
        localArea = response.text("area")
        localMatches = StationMatcher.stations(response.rows("stations"),channels:channels)
        local = localMatches.map { Card(id:$0.id,title:$0.station.title,subtitle:$0.station.detail,logo:$0.logo,channels:$0.channels) }
    }
    func loadSports() async throws {
        let session = generation
        let feed = try await object(backend + "/api/account/sports")
        guard generation == session else { return }
        guard let leagues = feed["leagues"] as? [Row] else { throw Failure("Could not read the sports schedule.") }
        let indexed = channels.map { ($0, $0.terms) }
        sports = leagues.flatMap { league in
            league.rows("events").map { row in
                let broadcast = row.text("broadcast")
                let names = Set(broadcast.uppercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { $0.count >= 2 && $0 != "TV" })
                let matches = indexed.filter { !$0.1.isDisjoint(with: names) }.map { $0.0 }
                let subtitle = [league.text("name"), row.text("status"), broadcast].filter { !$0.isEmpty }.joined(separator: " · ")
                return Card(id: league.text("id") + ":" + row.text("id"), title: row.text("title"), subtitle: subtitle,
                            logo: matches.first?.logo ?? "", channels: matches)
            }
        }
    }
    func loadCatalog(_ type:String,_ search:String) async throws {
        #if FULL
        let suffix = search.isEmpty ? "" : "/search="+escape(search)
        let data = try await object(cinema+"/catalog/"+type+"/top"+suffix+".json")
        catalog = data.rows("metas").map { Show(id:$0.text("id"),type:type,name:$0.text("name"),poster:$0.text("poster")) }
        #else
        let session = generation
        let requestID = UUID()
        catalogRequest = requestID
        let sources = playlists
        catalog = []
        var matches: [Show] = []
        let series = type == "series"
        for list in sources where vodEnabled(list) {
            guard generation == session, requestID == catalogRequest else { return }
            let playlist = list.text("id")
            let base = cloud+"/catalog?playlistId="+escape(playlist)
            if list.text("type") == "m3u" {
                let text: String?
                if guest { text = try? await guestPlaylist(list.text("url")) }
                else { text = try? await object(base+"&kind=m3u").text("text") }
                try Task.checkCancellation()
                guard let text else { continue }
                matches += PlaylistMedia.catalog(text, playlist:playlist, type:type, search:search)
                continue
            }
            let action = series ? "&kind=series&action=get_series" : "&kind=vod&action=get_vod_streams"
            let rows = (try? await request(base+action)) as? [Row] ?? []
            try Task.checkCancellation()
            for row in rows {
                let name = row.text("name")
                let id = row.text(series ? "series_id" : "stream_id")
                guard !name.isEmpty, !id.isEmpty, search.isEmpty || name.localizedCaseInsensitiveContains(search) else { continue }
                var items = [row]
                if series {
                    guard session == generation, requestID == catalogRequest, vodPlaylistExists(playlist) else { return }
                    let info = try? await object(base+"&kind=series&action=get_series_info&series_id="+escape(id))
                    let groups = info?["episodes"] as? Row ?? [:]
                    items = groups.keys.sorted { (Int($0) ?? 0) < (Int($1) ?? 0) }.flatMap { season in
                        groups.rows(season).filter { !$0.text("id").isEmpty }.map { episode in
                            var item = episode
                            item["season"] = season
                            item["episode"] = episode.text("episode_num")
                            return item
                        }
                    }
                }
                if !items.isEmpty {
                    matches.append(Show(id:playlist+":"+type+":"+id,type:type,name:name,
                        poster:row.text(series ? "cover" : "stream_icon"),playlist:playlist,items:items))
                }
            }
        }
        for server in libraryServers {
            guard session == generation, requestID == catalogRequest else { return }
            matches += (try? await server.catalog(type,search)) ?? []
            try Task.checkCancellation()
        }
        if session == generation && requestID == catalogRequest { catalog = matches.filter { vodPlaylistExists($0.playlist) } }
        #endif
    }
    func vodEnabled(_ list: Row) -> Bool {
        list["enabled"] as? Bool != false && list["importVod"] as? Bool != false && ["xtream","m3u"].contains(list.text("type"))
    }
    func vodPlaylistExists(_ id: String) -> Bool {
        libraryServers.contains { "server:"+$0.id == id } || playlists.contains { $0.text("id") == id && vodEnabled($0) }
    }
    func libraryOptions(_ show: Show, video: String) async throws -> [Playing] {
        let series = show.type == "series"
        guard vodPlaylistExists(show.playlist),
              let row = show.items.first(where: { series ? $0.text("id") == video : show.id == video }) else { return [] }
        if let url = row["direct"] as? URL { return [Playing(url:url,episode:video)] }
        let id = row.text(series ? "id" : "stream_id")
        let ext = row.text("container_extension")
        let session = generation
        let path = cloud+"/stream-ticket?playlistId="+escape(show.playlist)+"&kind="+(series ? "series" : "movie")
        let ticket = try await object(path+"&id="+escape(id)+"&ext="+escape(ext.isEmpty ? "mp4" : ext)).text("ticket")
        guard session == generation, vodPlaylistExists(show.playlist), !ticket.isEmpty,
              let url = URL(string: cloud+"/stream?ticket="+escape(ticket)) else { return [] }
        return [Playing(url:url,episode:video)]
    }
    func catalogEntries(_ type:String,_ search:String) async throws -> [Show] {
        #if FULL
        let suffix = search.isEmpty ? "" : "/search="+escape(search)
        let data = try await object(cinema+"/catalog/"+type+"/top"+suffix+".json")
        return data.rows("metas").map { Show(id:$0.text("id"),type:type,name:$0.text("name"),poster:$0.text("poster"),background:$0.text("background"),description:$0.text("description")) }
        #else
        return try await storeCatalog(type, search)
        #endif
    }
    #if FULL
    func install(_ value: String) async throws {
        let path = value.replacingOccurrences(of:"stremio://",with:"https://")
        guard mediaManifest(path) != nil else { throw Failure("Enter an HTTPS streaming add-on manifest.") }
        let data = try await object(path)
        guard !data.text("id").isEmpty else { throw Failure("Invalid manifest.") }
        try await changeAddon(path, name: data.text("name"), method: "POST")
    }
    #endif
    func options(_ type:String, _ video:String, name:String) async throws -> [Playing] {
        #if STORE
        return try await storeOptions(type, video)
        #else
        var sources: [Playing] = []
        #if FULL
        for addon in addons where addon["enabled"] as? Bool != false {
            guard let manifest = mediaManifest(addon.text("url")) else { continue }
            let result = (try? await object(manifest+"/stream/"+type+"/"+video+".json")) ?? [:]
            for row in result.rows("streams") where row.text("url").hasPrefix("https://") {
                if let url = URL(string:row.text("url")) { sources.append(Playing(url:url,episode:video)) }
            }
        }
        #endif
        if type == "series" {
            let episode = video.components(separatedBy:":")
            guard episode.count == 3 else { return sources }
            let lists = playlists
            for list in lists where list["enabled"] as? Bool != false && list["importVod"] as? Bool != false && list.text("type") == "xtream" {
                let id = escape(list.text("id"))
                let path = cloud+"/catalog?playlistId="+id+"&kind=series&action="
                let shows = (try? await request(path+"get_series")) as? [Row] ?? []
                for show in shows.filter({ $0.text("name").localizedCaseInsensitiveContains(name) }).prefix(5) {
                    let info = try? await object(path+"get_series_info&series_id="+escape(show.text("series_id")))
                    let groups = info?["episodes"] as? Row
                    let season = groups?.rows(episode[1]) ?? []
                    guard let row = season.first(where:{ $0.text("episode_num") == episode[2] }) else { continue }
                    let ext = row.text("container_extension").isEmpty ? "mp4" : row.text("container_extension")
                    let query = cloud+"/stream-ticket?playlistId="+id+"&kind=series&id="+escape(row.text("id"))+"&ext="+escape(ext)
                    if let ticket = try? await object(query).text("ticket"), !ticket.isEmpty, let url = URL(string:cloud+"/stream?ticket="+escape(ticket)) {
                        sources.append(Playing(url:url,episode:video))
                    }
                }
            }
        }
        if type == "movie" {
            let lists = playlists
            for list in lists where list["enabled"] as? Bool != false && list["importVod"] as? Bool != false && list.text("type") == "xtream" {
                let id = escape(list.text("id"))
                let rows = (try? await request(cloud+"/catalog?playlistId="+id+"&kind=vod&action=get_vod_streams")) as? [Row] ?? []
                for row in rows where row.text("name").localizedCaseInsensitiveContains(name) {
                    let path = cloud+"/stream-ticket?playlistId="+id+"&kind=vod&id="+escape(row.text("stream_id"))+"&ext="+escape(row.text("container_extension"))
                    if let ticket = try? await object(path).text("ticket"), !ticket.isEmpty, let url = URL(string:cloud+"/stream?ticket="+escape(ticket)) {
                        sources.append(Playing(url:url,episode:video))
                    }
                    if sources.count >= 6 { break }
                }
            }
        }
        return sources
        #endif
    }
}
