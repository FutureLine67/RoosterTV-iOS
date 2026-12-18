import Foundation

enum AvailabilityFixture {
    static func response(_ path: String) throws -> Any? {
        guard let url = URLComponents(string: path), let query = url.queryItems,
              query.contains(URLQueryItem(name: "playlistId", value: "fixture")) else { return nil }
        let fields = Dictionary(uniqueKeysWithValues: query.map { ($0.name, $0.value ?? "") })
        switch fields["action"] {
        case "get_vod_streams":
            return [["name":"Playable", "stream_id":"7"], ["name":"Missing stream ID"]]
        case "get_series":
            return [["name":"Series", "series_id":"9"], ["name":"Empty series", "series_id":"10"]]
        case "get_series_info":
            guard fields["series_id"] == "9" else { return ["episodes":[:]] as Row }
            return ["episodes":["1":[["id":"81","episode_num":1],["episode_num":2]]]] as Row
        default:
            guard url.path.hasSuffix("/stream-ticket"), fields["kind"] == "movie", fields["id"] == "7"
            else { throw Failure("Unexpected fixture request") }
            return ["ticket":"fixture-movie-ticket"]
        }
    }

    @MainActor static func verify(_ account: Account) async throws {
        try await account.loadCatalog("movie","")
        precondition(account.catalog.isEmpty)
        account.playlists = [["id":"fixture", "type":"xtream"]]
        try await account.loadCatalog("movie","")
        precondition(account.catalog.map(\.name) == ["Playable"])
        let playlist = "#EXTM3U\n#EXTINF:-1,Local film\nhttps://nas.example/film.mp4\n#EXTINF:-1,TV S01E03\nhttps://nas.example/ep3.mp4\n#EXTINF:-1,Live channel\nhttps://nas.example/live/one.m3u8"
        let movies = PlaylistMedia.catalog(playlist,playlist:"nas",type:"movie",search:"")
        precondition(movies.map(\.name) == ["Local film"])
        let shows = PlaylistMedia.catalog(playlist,playlist:"nas",type:"series",search:"")
        precondition(shows.count == 1 && shows[0].items.count == 1 && shows[0].items[0].text("episode") == "03")
        let movie = account.catalog[0]
        let streams = try await account.libraryOptions(movie,video:movie.id)
        precondition(streams.count == 1)
        try await account.loadCatalog("movie","Absent")
        precondition(account.catalog.isEmpty)
        try await account.loadCatalog("series","")
        precondition(account.catalog.map(\.name) == ["Series"])
        precondition(account.catalog[0].items.map { $0.text("episode") } == ["1"])
        account.playlists = []
        try await account.loadCatalog("series","")
        precondition(account.catalog.isEmpty)
        let removed = try await account.libraryOptions(movie,video:movie.id)
        precondition(removed.isEmpty)
    }
}
