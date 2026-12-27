#if STORE
import Foundation

// Store discovery reads only the user's enabled IPTV providers.
enum StoreCatalog {
    static func identifier(_ playlist: String, _ item: String, _ ext: String = "") -> String {
        ["provider", escape(playlist), escape(item), escape(ext)].joined(separator: ":")
    }
    static func parts(_ value: String) -> [String]? {
        let fields = value.components(separatedBy: ":")
        guard fields.count == 4, fields[0] == "provider" else { return nil }
        let decoded = fields.dropFirst().map { $0.removingPercentEncoding ?? "" }
        guard !decoded[0].isEmpty, !decoded[1].isEmpty else { return nil }
        return decoded
    }
    static func shows(_ rows: [Row], playlist: String, type: String, search: String) -> [Show] {
        rows.filter { search.isEmpty || $0.text("name").localizedCaseInsensitiveContains(search) }
            .filter { !$0.text(type == "series" ? "series_id" : "stream_id").isEmpty }
            .prefix(200).map { row in
                Show(id: identifier(playlist, row.text(type == "series" ? "series_id" : "stream_id"), row.text("container_extension")),
                     type: type, name: row.text("name"), poster: row.text(type == "series" ? "cover" : "stream_icon"),
                     background: "", description: row.text("plot"))
            }
    }
    static func imdb(_ data: Row) -> String? {
        let info = data["info"] as? Row ?? [:]
        return [info.text("imdb_id"), info.text("imdb")].first {
            $0.range(of: #"^tt[0-9]+$"#, options: .regularExpression) != nil
        }
    }
    static func metadata(_ data: Row, id: String, type: String) -> Show? {
        let info = data["info"] as? Row ?? [:]
        let movie = data["movie_data"] as? Row ?? [:]
        let name = info.text("name").isEmpty ? movie.text("name") : info.text("name")
        guard !name.isEmpty else { return nil }
        let poster = [info.text("cover"), info.text("movie_image"), movie.text("stream_icon")].first { !$0.isEmpty } ?? ""
        let background = (info["backdrop_path"] as? [String])?.first ?? ""
        return Show(id: id, type: type, name: name, poster: poster, background: background, description: info.text("plot"))
    }
    static func episodes(_ groups: Row, playlist: String) -> [Row] {
        var result: [Row] = []
        for season in groups.keys.sorted(by: { (Int($0) ?? 0) < (Int($1) ?? 0) }) {
            for row in groups.rows(season).sorted(by: { (Int($0.text("episode_num")) ?? 0) < (Int($1.text("episode_num")) ?? 0) }) where !row.text("id").isEmpty {
                result.append(["id": identifier(playlist, row.text("id"), row.text("container_extension")),
                               "season": season, "episode": row.text("episode_num"), "title": row.text("title")])
            }
        }
        return result
    }
}

extension Account {
    func storePlaylist(_ id: String) -> Bool {
        playlists.contains { $0.text("id") == id && $0.text("type") == "xtream" && $0["enabled"] as? Bool != false && $0["importVod"] as? Bool != false }
    }
    func storeCatalog(_ type: String, _ search: String) async throws -> [Show] {
        guard type == "movie" || type == "series" else { return [] }
        let session = generation, selected = profile
        var result: [Show] = []
        for playlist in playlists where storePlaylist(playlist.text("id")) {
            let id = playlist.text("id")
            let action = type == "series" ? "get_series" : "get_vod_streams"
            let rows = try await request(cloud + "/catalog?playlistId=" + escape(id) + "&kind=" + (type == "series" ? "series" : "vod") + "&action=" + action) as? [Row] ?? []
            guard generation == session, profile == selected else { return [] }
            result += StoreCatalog.shows(rows, playlist: id, type: type, search: search)
        }
        return result
    }
    func storeEpisodes(_ id: String) async throws -> [Row] {
        guard let parts = StoreCatalog.parts(id), storePlaylist(parts[0]) else { return [] }
        let session = generation, selected = profile
        let data = try await object(cloud + "/catalog?playlistId=" + escape(parts[0]) + "&kind=series&action=get_series_info&series_id=" + escape(parts[1]))
        guard generation == session, profile == selected else { return [] }
        return StoreCatalog.episodes(data["episodes"] as? Row ?? [:], playlist: parts[0])
    }
    func storeProgressMetadata(_ id: String, type: String) async throws -> Show? {
        guard type == "movie" || type == "series" else { return nil }
        guard let parts = StoreCatalog.parts(id) else {
            // Synced library metadata is usable without an external add-on service.
            return library.first { $0.id == id && $0.type == type }
        }
        guard storePlaylist(parts[0]) else { return nil }
        let session = generation, selected = profile
        let series = type == "series"
        let query = series ? "&kind=series&action=get_series_info&series_id=" : "&kind=vod&action=get_vod_info&vod_id="
        let data = try await object(cloud + "/catalog?playlistId=" + escape(parts[0]) + query + escape(parts[1]))
        guard generation == session, profile == selected else { return nil }
        return StoreCatalog.metadata(data, id: id, type: type)
    }

    func storeResumeOptions(_ progress: CatalogProgress) async throws -> [Playing] {
        let show = progress.show
        let session = generation, selected = profile
        if let parts = StoreCatalog.parts(show.id) {
            guard storePlaylist(parts[0]) else { return [] }
            if let season = progress.season, let episode = progress.episode {
                let episodes = try await storeEpisodes(show.id)
                guard generation == session, profile == selected else { return [] }
                var sources: [Playing] = []
                for row in episodes where Int(row.text("season")) == season && Int(row.text("episode")) == episode {
                    sources += try await storeOptions(show.type, row.text("id"))
                }
                return generation == session && profile == selected ? sources : []
            }
            return try await storeOptions(show.type, show.id)
        }
        let wanted = Self.catalogTitle(show.name)
        var sources: [Playing] = []
        for candidate in try await storeCatalog(show.type, show.name) where Self.catalogTitle(candidate.name) == wanted {
            guard generation == session, profile == selected else { return [] }
            guard let parts = StoreCatalog.parts(candidate.id) else { continue }
            let query = show.type == "series" ? "&kind=series&action=get_series_info&series_id=" : "&kind=vod&action=get_vod_info&vod_id="
            guard let data = try? await object(cloud + "/catalog?playlistId=" + escape(parts[0]) + query + escape(parts[1])),
                  StoreCatalog.imdb(data) == show.id else { continue }
            guard generation == session, profile == selected else { return [] }
            if let season = progress.season, let episode = progress.episode {
                let episodes = (try? await storeEpisodes(candidate.id)) ?? []
                for row in episodes where Int(row.text("season")) == season && Int(row.text("episode")) == episode {
                    sources += (try? await storeOptions(show.type, row.text("id"))) ?? []
                }
            } else {
                sources += (try? await storeOptions(show.type, candidate.id)) ?? []
            }
        }
        return generation == session && profile == selected ? sources : []
    }

    func storeOptions(_ type: String, _ video: String) async throws -> [Playing] {
        guard type == "movie" || type == "series", let parts = StoreCatalog.parts(video), storePlaylist(parts[0]) else { return [] }
        let session = generation, selected = profile
        let ext = parts[2].isEmpty ? "mp4" : parts[2]
        let data = try await object(cloud + "/stream-ticket?playlistId=" + escape(parts[0]) + "&kind=" + (type == "series" ? "series" : "vod") + "&id=" + escape(parts[1]) + "&ext=" + escape(ext))
        guard generation == session, profile == selected, !data.text("ticket").isEmpty,
              let url = URL(string: cloud + "/stream?ticket=" + escape(data.text("ticket"))) else { return [] }
        let provider = playlists.first { $0.text("id") == parts[0] }?.text("name")
        return [Playing(url: url, episode: video, provider: provider)]
    }
}
#endif
