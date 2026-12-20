import Foundation

typealias Row = [String: Any]
extension Dictionary where Key == String, Value == Any {
    func text(_ key: String) -> String { self[key] as? String ?? (self[key] as? NSNumber)?.stringValue ?? "" }
    func rows(_ key: String) -> [Row] { self[key] as? [Row] ?? [] }
}
let cloud = "https://fixture.invalid"
func escape(_ value: String) -> String { value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "" }
struct Show { let id, type, name, poster, background, description: String }
struct CatalogProgress { let show: Show; let season, episode: Int?; let position: Double }
struct Playing { let url: URL; var episode: String; var provider: String? }
@MainActor final class Account {
    var generation = UUID()
    var profile = 2
    var playlists: [Row] = [["id":"p:1", "type":"xtream", "name":"Provider"]]
    var library: [Show] = []
    var calls: [String] = []
    var fixture: (String) -> Any = { _ in [:] }
    func request(_ path: String) async throws -> Any { calls.append(path); return fixture(path) }
    func object(_ path: String) async throws -> Row { try await request(path) as? Row ?? [:] }
    static func catalogTitle(_ value: String) -> String { value.lowercased() }
}
@main struct Checks {
    @MainActor static func main() async throws {
        let account = Account()
        let id = StoreCatalog.identifier("p:1", "42", "mkv")
        account.fixture = { path in
            if path.contains("get_vod_info") { return ["info":["plot":"Plot", "movie_image":"poster"], "movie_data":["name":"Movie"]] as Row }
            return ["ticket":"fixture-ticket"] as Row
        }
        let movie = try await account.storeProgressMetadata(id, type:"movie")
        precondition(movie?.id == id && movie?.name == "Movie" && movie?.poster == "poster")
        precondition(account.calls.last!.contains("vod_id=42"))
        let progress = CatalogProgress(show:movie!, season:nil, episode:nil, position:65)
        let playback = try await account.storeResumeOptions(progress)
        precondition(playback.count == 1 && URLComponents(url:playback[0].url,resolvingAgainstBaseURL:false)?.queryItems?.first(where: { $0.name == "ticket" })?.value == "fixture-ticket")
        precondition(account.calls.last!.contains("ext=mkv"))
        precondition(!account.calls.contains { $0.contains("get_vod_streams") })
        account.playlists[0]["enabled"] = false
        let before = account.calls.count
        let disabled = try await account.storeResumeOptions(progress)
        let hidden = try await account.storeProgressMetadata(id, type:"movie")
        precondition(disabled.isEmpty && hidden == nil && account.calls.count == before)
        account.playlists[0]["enabled"] = true
        account.fixture = { _ in account.profile = 3; return ["info":["name":"Old profile"]] as Row }
        let stale = try await account.storeProgressMetadata(id, type:"series")
        precondition(stale == nil)
        account.fixture = { path in
            if path.contains("get_series_info") {
                return ["episodes":["2":[["id":"71","season":2,"episode_num":3,"container_extension":"mp4"], ["id":"72","episode_num":4]]]] as Row
            }
            return ["ticket":"episode-ticket"] as Row
        }
        let series = Show(id:StoreCatalog.identifier("p:1","99"),type:"series",name:"Series",poster:"",background:"",description:"")
        let episode = try await account.storeResumeOptions(CatalogProgress(show:series,season:2,episode:3,position:45))
        precondition(episode.count == 1 && account.calls.last!.contains("id=71"))
        precondition(StoreCatalog.imdb(["info":["imdb_id":"tt1234"]]) == "tt1234")
        precondition(StoreCatalog.imdb(["info":["imdb_id":"1234"]]) == nil)
        precondition(StoreCatalog.metadata([:],id:id,type:"movie") == nil)
        print("Store progress: exact movie and episode resume, disabled sources, stale owner, metadata identity passed")
    }
}
