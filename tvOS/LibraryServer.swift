import Foundation

// Only use the account token for the RoosterTV RPC. Each server request uses its own credential.
struct LibraryServer {
    let id: String
    let name: String
    let provider: String
    let address: URL
    let user: String
    let token: String
    let libraries: [String]

    init?(_ row: Row) {
        guard row["enabled"] as? Bool != false,
              let url = URL(string:row.text("address")), url.scheme == "https", url.host != nil,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else { return nil }
        id = row.text("id")
        name = row.text("name")
        provider = row.text("provider_id")
        address = url
        user = row.text("remote_user_id")
        token = row.text("token")
        libraries = row.rows("libraries").filter { $0["selected"] as? Bool == true }.map { $0.text("id") }
        guard !id.isEmpty, !token.isEmpty, !libraries.isEmpty, ["plex","jellyfin","emby"].contains(provider) else { return nil }
    }

    private func url(_ path: String, _ params: [String:String], playback: Bool = false) throws -> URL {
        guard !path.contains(".."), !path.contains("?"), !path.contains("#"),
              var parts = URLComponents(url:address.appendingPathComponent(path),resolvingAgainstBaseURL:false)
        else { throw Failure("Invalid media server path.") }
        var query = params
        if playback { query[provider == "plex" ? "X-Plex-Token" : "api_key"] = token }
        parts.queryItems = query.map { URLQueryItem(name:$0.key,value:$0.value) }
        guard let result = parts.url else { throw Failure("Invalid media server URL.") }
        return result
    }

    private func rows(_ path: String, _ params: [String:String]) async throws -> [Row] {
        var request = URLRequest(url:try url(path,params))
        request.setValue(token,forHTTPHeaderField:provider == "plex" ? "X-Plex-Token" : "X-Emby-Token")
        request.setValue("application/json",forHTTPHeaderField:"Accept")
        let (data,response) = try await librarySession.data(for:request)
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let root = try JSONSerialization.jsonObject(with:data) as? Row else { throw Failure("Could not read the configured media server.") }
        return provider == "plex" ? (root["MediaContainer"] as? Row)?.rows("Metadata") ?? [] : root.rows("Items")
    }

    private func playable(_ item: Row) throws -> Row? {
        var result: Row = [:]
        if provider == "plex" {
            guard let part = item.rows("Media").flatMap({ $0.rows("Part") }).first(where:{
                $0.text("key").hasPrefix("/library/parts/") && $0["exists"] as? Bool != false && $0["accessible"] as? Bool != false
            }) else { return nil }
            result["direct"] = try url(String(part.text("key").dropFirst()),[:],playback:true)
            result["id"] = item.text("ratingKey")
            result["title"] = item.text("title")
            result["season"] = item.text("parentIndex")
            result["episode"] = item.text("index")
        } else {
            guard item.text("LocationType") != "Virtual", item["IsPlaceHolder"] as? Bool != true,
                  let source = item.rows("MediaSources").first(where:{ !$0.text("Id").isEmpty && $0["IsPlaceholder"] as? Bool != true }) else { return nil }
            let key = item.text("Id")
            result["direct"] = try url("Videos/"+key+"/stream",["static":"true","MediaSourceId":source.text("Id")],playback:true)
            result["id"] = key
            result["title"] = item.text("Name")
            result["season"] = item.text("ParentIndexNumber")
            result["episode"] = item.text("IndexNumber")
        }
        return result.text("id").isEmpty ? nil : result
    }

    func catalog(_ type: String, _ search: String) async throws -> [Show] {
        let series = type == "series"
        var output: [Show] = []
        for library in libraries {
            let titles: [Row]
            if provider == "plex" {
                titles = try await rows("library/sections/"+library+"/all",["type":series ? "2" : "1"])
            } else {
                titles = try await rows("Users/"+user+"/Items",["ParentId":library,"Recursive":"true","IncludeItemTypes":series ? "Series" : "Movie","Fields":"MediaSources"])
            }
            for title in titles {
                let name = title.text(provider == "plex" ? "title" : "Name")
                let key = title.text(provider == "plex" ? "ratingKey" : "Id")
                guard !name.isEmpty, !key.isEmpty, search.isEmpty || name.localizedCaseInsensitiveContains(search) else { continue }
                let items: [Row]
                if series && provider == "plex" { items = try await rows("library/metadata/"+key+"/allLeaves",[:]) }
                else if series { items = try await rows("Shows/"+key+"/Episodes",["UserId":user,"Fields":"MediaSources"]) }
                else { items = [title] }
                let playableItems = try items.compactMap(playable)
                if !playableItems.isEmpty {
                    output.append(Show(id:"server:"+id+":"+key,type:type,name:name,poster:"",playlist:"server:"+id,items:playableItems))
                }
            }
        }
        return output
    }
}

private let librarySession = URLSession(configuration:.ephemeral,delegate:NoRedirect(),delegateQueue:nil)
