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
let subs = "https://opensubtitles-v3.strem.io"
#endif
func escape(_ value: String) -> String {
    value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
}
struct Failure: LocalizedError {
    let errorDescription: String?
    let statusCode: Int?
    init(_ message: String, statusCode: Int? = nil) { errorDescription = message; self.statusCode = statusCode }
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
    let background, description: String
}
struct CatalogProgress: Identifiable {
    let show: Show
    let season: Int?
    let episode: Int?
    let position: Double
    var id: String { show.id }
    var video: String {
        if let season, let episode { return "\(id):\(season):\(episode)" }
        return id
    }
}

struct Playing: Identifiable {
    let id = UUID()
    let url: URL
    var episode = ""
    var provider: String?
    var progress: CatalogProgress?
    var progressProfile: Int?
    var progressSession: UUID?
    var liveHistory: LivePlaybackHistory?
    var connect: ConnectPlaybackContext? = nil
    var lanSessionId: String? = nil

    func tracking(_ progress: CatalogProgress, profile: Int, session: UUID) -> Playing {
        var item = self
        item.episode = progress.video
        item.progress = progress
        item.progressProfile = profile
        item.progressSession = session
        return item
    }
}
@MainActor final class Account: ObservableObject {
    weak var lanConnect: ConnectLANPreviewReceiver?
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
    var guideHistoryWork: Task<Void,Error>?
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
    @Published var catalogProgressRevision = UUID()
    @Published var error = ""
    @Published var busy = false
    @Published var feedbackStatus = ""
    private var token = ""
    private var displayIdentity = ""
    var displayStorageOwner: String { guest ? "guest" : displayIdentity.isEmpty ? generation.uuidString : displayIdentity }
    var connectSignedIn: Bool { !token.isEmpty && !guest }
    func connectToken() -> String { token }

    func issueLocalDeviceCredential(x: String, y: String) async throws -> String? {
        guard connectSignedIn, let url = URL(string: backend + "/api/account/device-credential") else { return nil }
        let owner = generation
        var request = URLRequest(url: url, timeoutInterval: 4)
        request.httpMethod = "POST"
        request.httpShouldHandleCookies = false
        request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "publicKey": ["kty": "EC", "crv": "P-256", "x": x, "y": y]
        ])
        let (bytes, response) = try await privateSession.data(for: request)
        guard generation == owner, connectSignedIn, bytes.count <= 4096,
              (response as? HTTPURLResponse)?.statusCode == 200,
              let result = try JSONSerialization.jsonObject(with: bytes) as? [String: Any] else { return nil }
        return result["credential"] as? String
    }
    // Same-account handoff selects the verified phone profile on this TV only.
    // It never writes the account-wide default and never loads channels.
    @discardableResult
    func connectActivateLocalProfile(_ id: Int) -> Bool {
        guard !guest, id > 0, let row = profiles.first(where: { ConnectRules.integer($0["profileIndex"]) == id }) else { return false }
        profile = id
        addonProfile = row["usesPrimaryAddons"] as? Bool == true ? 1 : id
        return true
    }
    private(set) var generation = UUID()
    @Published var authRevision = UUID()
    @Published var icons: [Row] = []
    @Published var importing = false
    @Published var updateNotice = ""
    func checkUpdates(automatic: Bool = false) async throws {
        #if STORE
        if !automatic { updateNotice = "Check the App Store on your Apple TV for updates." }
        #else
        let listing = try await object(site+"/downloads/tvos/info")
        guard let version = listing["version"] as? String else { throw Failure("Could not check for updates.") }
        let installed = Bundle.main.object(forInfoDictionaryKey:"RoosterRelease") as? String ?? ""
        let newer = version.compare(installed,options:.numeric) == .orderedDescending
        if newer { updateNotice = "RoosterTV " + version + " is available at " + site + "/#downloads. Sign the Apple TV package before installation." }
        else if !automatic { updateNotice = "You are using the latest version." }
        #endif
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
            if code == 409 { throw Failure("The source already exists or the setup changed. Refresh your sources and try again.",statusCode:409) }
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
        authRevision = UUID()
        guard !token.isEmpty else { throw Failure("Sign-in failed.") }
        let identity=(session["user"] as? Row)?.text("id") ?? ""
        displayIdentity=UUID(uuidString:identity)?.uuidString ?? ""
        profiles = try await object(backend+"/api/account/profiles").rows("profiles")
        try? await loadIcons()
        if profiles.isEmpty { throw Failure("No profiles found. Create a profile in your RoosterTV account.") }
    }
    func signOut() {
        authRevision = UUID()
        guideFavorites = []; guideRecents = []; guideSaving = false; guideLoaded = false; guidePreferenceOwner = ""
        generation = UUID()
        localRequest = UUID(); localMatches = []; localArea = ""; localLoading = false
        library = []; libraryReady = false; libraryRevision = UUID()
        token = ""; displayIdentity = ""; profiles = []; importing = false; icons = []; profile = 0; channels = []; local = []; sports = []; zip = ""; catalog = []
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
        try await readSources()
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
        let owner = guideOwner
        let history = LivePlaybackHistory(key:channel.calendarKey,profile:profile,session:generation,
            addToRecent:GuideHistory.includesInRecent(name:channel.name,group:channel.group))
        if let url = channel.direct { return Playing(url:url,liveHistory:history) }
        let query = cloud+"/stream-ticket?kind=live&ext=m3u8&playlistId="+escape(channel.playlist)+"&id="+escape(channel.stream)
        let ticket = try await object(query).text("ticket")
        guard !ticket.isEmpty, let url = URL(string:backend+"/api/livetv/hls?ticket="+escape(ticket)) else { throw Failure("No playable stream was found.") }
        guard guideOwner == owner else { throw CancellationError() }
        return Playing(url:url,liveHistory:history)
    }
    func play(_ channel: Channel) async throws {
        let owner=guideOwner
        let item=try await channelPlayback(channel)
        guard guideOwner == owner else { throw CancellationError() }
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
    static func catalogTitle(_ value: String) -> String {
        value.lowercased()
            .replacingOccurrences(of: #"^([a-z]{2,4}\s*[-|:]\s*)+"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\s+(multi|fr|en|eng|fra|es|de|it|pl|4k|1080p)$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\s*\(?(19|20)\d{2}\)?$"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    func progressShow(_ show: Show) async -> Show? {
        if show.id.range(of: #"^tt[0-9]+$"#, options: .regularExpression) != nil { return show }
        #if STORE
        guard let parts = StoreCatalog.parts(show.id), storePlaylist(parts[0]) else { return nil }
        return show
        #else
        guard show.id.hasPrefix("provider:") else { return nil }
        let title = Self.catalogTitle(show.name)
        guard !title.isEmpty,
              let found = try? await object(cinema + "/catalog/" + show.type + "/top/search=" + escape(title) + ".json") else { return nil }
        let year = show.name.range(of: #"(?<![0-9])(19|20)[0-9]{2}(?![0-9])"#, options: .regularExpression)
            .map { String(show.name[$0]) }
        let matches = found.rows("metas").filter { row in
            Self.catalogTitle(row.text("name")) == title &&
                row.text("id").range(of: #"^tt[0-9]+$"#, options: .regularExpression) != nil &&
                (year == nil || row.text("releaseInfo").hasPrefix(year ?? ""))
        }
        guard matches.count == 1, let row = matches.first else { return nil }
        return Show(id: row.text("id"), type: show.type, name: row.text("name"),
                    poster: row.text("poster"), background: row.text("background"), description: row.text("description"))
        #endif
    }

    func saveCatalogProgress(_ item: Playing, position: Double, duration: Double) async {
        guard let progress = item.progress, item.progressSession == generation,
              item.progressProfile == profile, !guest, profile > 0,
              position.isFinite, duration.isFinite, duration > 0, position >= 5 else { return }
        let session = generation
        let key: String
        if let season = progress.season, let episode = progress.episode {
            key = "\(progress.id)_s\(season)e\(episode)"
        } else {
            key = progress.id
        }
        var row: Row = [
            "content_id": progress.id, "content_type": progress.show.type, "video_id": progress.video,
            "position": Int64(min(position, duration) * 1000), "duration": Int64(duration * 1000),
            "last_watched": Int64(Date().timeIntervalSince1970 * 1000), "progress_key": key
        ]
        if let season = progress.season, let episode = progress.episode {
            row["season"] = season
            row["episode"] = episode
        }
        if (try? await request(backend + "/rest/v1/rpc/sync_push_watch_progress",
                               ["p_profile_id": profile, "p_entries": [row]])) != nil, generation == session {
            catalogProgressRevision = UUID()
        }
    }

    func loadCatalogProgress() async -> [CatalogProgress] {
        guard !guest, profile > 0 else { return [] }
        let session = generation, selected = profile
        guard let result = try? await request(backend + "/rest/v1/rpc/sync_pull_watch_progress",
                                              ["p_profile_id": selected]),
              let rows = result as? [Row], generation == session, profile == selected else { return [] }
        let available = rows.filter {
            $0.text("profile_id").isEmpty || $0.text("profile_id") == String(selected)
        }.sorted {
            (Int64($0.text("last_watched")) ?? 0) > (Int64($1.text("last_watched")) ?? 0)
        }
        var used = Set<String>()
        var resultRows: [CatalogProgress] = []
        for row in available {
            if resultRows.count >= 12 || Task.isCancelled { break }
            let id = row.text("content_id")
            let type = row.text("content_type")
            let season = Int(row.text("season")), episode = Int(row.text("episode"))
            #if STORE
            let validID = StoreCatalog.parts(id) != nil || id.range(of: #"^tt[0-9]+$"#, options: .regularExpression) != nil
            #else
            let validID = id.range(of: #"^tt[0-9]+$"#, options: .regularExpression) != nil
            #endif
            guard validID,
                  type == "movie" || (type == "series" && (season ?? -1) >= 0 && (episode ?? 0) > 0),
                  used.insert(id).inserted,
                  let position = Double(row.text("position")), let duration = Double(row.text("duration")),
                  position.isFinite, duration.isFinite,
                  position >= 5000, duration > 0, position < duration * 0.95 else { continue }
            #if STORE
            guard let show = try? await storeProgressMetadata(id, type: type) else { continue }
            #else
            guard let reply = try? await object(cinema + "/meta/" + type + "/" + id + ".json"),
                  let metadata = reply["meta"] as? Row, !metadata.text("name").isEmpty else { continue }
            guard generation == session, profile == selected else { return [] }
            let show = Show(id: id, type: type, name: metadata.text("name"), poster: metadata.text("poster"),
                            background: metadata.text("background"), description: metadata.text("description"))
            #endif
            guard generation == session, profile == selected else { return [] }
            resultRows.append(CatalogProgress(show: show, season: season, episode: episode, position: position / 1000))
        }
        return generation == session && profile == selected ? resultRows : []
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
    func loadCatalog(_ type:String,_ search:String) async throws {
        catalog = try await catalogEntries(type, search)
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
                if let url = URL(string:row.text("url")) { sources.append(Playing(url:url,episode:video,provider:addon.text("name"))) }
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
                        sources.append(Playing(url:url,episode:video,provider:list.text("name")))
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
                        sources.append(Playing(url:url,episode:video,provider:list.text("name")))
                    }
                    if sources.count >= 6 { break }
                }
            }
        }
        return sources
        #endif
    }
}
