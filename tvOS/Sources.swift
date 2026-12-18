import Foundation
import Security

// Guest provider URLs may contain credentials. Keep them in this app's local keychain.
private enum GuestSetup {
    static var query: Row {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: Bundle.main.bundleIdentifier ?? "cc.nolanslab.roostertv.tvos",
         kSecAttrAccount as String: "guest-sources"]
    }

    static func read() throws -> Row {
        var lookup = query
        lookup[kSecReturnData as String] = true
        var raw: CFTypeRef?
        let result = SecItemCopyMatching(lookup as CFDictionary, &raw)
        if result == errSecItemNotFound { return [:] }
        guard result == errSecSuccess, let data = raw as? Data,
              let value = try JSONSerialization.jsonObject(with: data) as? Row else {
            throw Failure("Could not read your guest sources.")
        }
        return value
    }

    static func save(_ setup: Row) throws {
        let data = try JSONSerialization.data(withJSONObject: setup)
        let payload: Row = [kSecValueData as String: data]
        var result = SecItemUpdate(query as CFDictionary, payload as CFDictionary)
        if result == errSecItemNotFound {
            var item = query
            item[kSecValueData as String] = data
            item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            result = SecItemAdd(item as CFDictionary, nil)
        }
        guard result == errSecSuccess else { throw Failure("Could not save guest sources on this Apple TV.") }
    }
}

extension Account {
    var hasSources: Bool {
        if playlists.contains(where: { $0["enabled"] as? Bool != false }) { return true }
        #if FULL
        return addons.contains { $0["enabled"] as? Bool != false && mediaManifest($0.text("url")) != nil }
        #else
        return !libraryServers.isEmpty
        #endif
    }

    func openGuest() async throws {
        signOut()
        guest = true
        do { try await readSources() }
        catch { signOut(); throw error }
        enter(1)
    }

    func readSources(profileId: Int? = nil) async throws {
        if guest {
            let local = try GuestSetup.read()
            playlists = local.rows("playlists")
            #if FULL
            addons = local.rows("addons")
            #else
            addons = []
            #endif
            return
        }
        let listing = try await object(cloud + "/playlists")
        guard let saved = listing["playlists"] as? [Row] else { throw Failure("Could not read IPTV sources.") }
        #if FULL
        let providers = try await object(backend + "/api/account/addons?profile=\(addonProfile)")
        guard let installed = providers["addons"] as? [Row] else { throw Failure("Could not read add-ons.") }
        addons = installed
        #endif
        #if !FULL
        let session = generation
        let target = profileId ?? profile
        let response = try? await request(backend+"/rest/v1/rpc/sync_pull_media_servers",["p_profile_id":target])
        guard generation == session else { return }
        let savedServers = (response as? [Row])?.first?.rows("servers_json") ?? []
        libraryServers = savedServers.compactMap(LibraryServer.init)
        #endif
        playlists = saved
        #if !FULL
        catalog.removeAll { !vodPlaylistExists($0.playlist) }
        #endif
    }

    func guestPlaylist(_ address: String) async throws -> String {
        guard let url = URL(string: address), url.scheme == "https", url.host != nil,
              url.user == nil, url.password == nil else { throw Failure("Enter an HTTPS playlist URL.") }
        let (data, result) = try await URLSession.shared.data(from: url)
        guard let response = result as? HTTPURLResponse, (200...299).contains(response.statusCode),
              let text = String(data: data, encoding: .utf8), text.contains("#EXTINF") else {
            throw Failure("The provider did not return an M3U playlist.")
        }
        return text
    }

    func addPlaylist(_ body: Row) async throws {
        if guest {
            let address = body.text("url")
            let contents = try await guestPlaylist(address)
            guard contents.components(separatedBy: .newlines).contains(where: { $0.hasPrefix("https://") }) else {
                throw Failure("This Apple TV needs HTTPS channel links.")
            }
            var local = body
            local["id"] = UUID().uuidString
            local["enabled"] = true
            try GuestSetup.save(["playlists": playlists + [local], "addons": addons])
        } else {
            _ = try await request(cloud + "/playlists", body)
        }
        try await loadChannels()
        if hasSources { needsSource = false }
    }

    func changePlaylist(_ id: String, enabled: Bool?) async throws {
        if guest {
            var next = playlists
            guard let index = next.firstIndex(where: { $0.text("id") == id }) else { return }
            if let enabled { next[index]["enabled"] = enabled }
            else { next.remove(at: index) }
            try GuestSetup.save(["playlists": next, "addons": addons])
        } else if let enabled {
            let current = try await object(cloud + "/setup")
            guard let revision = current["revision"] as? Int, var setup = current["data"] as? Row else {
                throw Failure("Could not read the current account setup.")
            }
            let slot = setup["playlists"] as? Row
            guard let json = slot?["v"] as? String ?? setup["playlists"] as? String,
                  var rows = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [Row],
                  let index = rows.firstIndex(where: { $0.text("id") == id }) else {
                throw Failure("Playlist changed. Refresh and try again.")
            }
            rows[index]["enabled"] = enabled
            let encoded = try JSONSerialization.data(withJSONObject: rows)
            setup["playlists"] = ["t": "str", "v": String(decoding: encoded, as: UTF8.self)]
            _ = try await request(cloud + "/setup", ["data": setup, "baseRevision": revision, "device": "Apple TV"], method: "PUT")
        } else {
            _ = try await request(cloud + "/playlists?id=" + escape(id), method: "DELETE")
        }
        try await loadChannels()
        needsSource = !hasSources
        #if !FULL
        catalog.removeAll { !vodPlaylistExists($0.playlist) }
        #endif
    }

    #if FULL
    func mediaManifest(_ path: String) -> String? {
        guard let url = URL(string: path), url.scheme == "https", let host = url.host?.lowercased(),
              url.user == nil, url.password == nil, path.hasSuffix("/manifest.json"),
              !["v3-cinemeta.strem.io", "cinemeta-v3.strem.io", "cinemeta.strem.io",
                "opensubtitles-v3.strem.io", "opensubtitles.strem.io",
                URL(string: backend)?.host ?? "", URL(string: site)?.host ?? ""].contains(host)
        else { return nil }
        return String(path.dropLast("/manifest.json".count))
    }

    func changeAddon(_ url: String, name: String = "", method: String, enabled: Bool = true) async throws {
        if guest {
            var next = addons.filter { $0.text("url") != url }
            if method != "DELETE" { next.append(["url": url, "name": name, "enabled": enabled]) }
            try GuestSetup.save(["playlists": playlists, "addons": next])
            addons = next
            if hasSources { needsSource = false }
            return
        }
        let endpoint = backend + "/api/account/addons?profile=\(addonProfile)"
        if method == "DELETE" {
            _ = try await request(endpoint + "&url=" + escape(url), method: method)
        } else {
            _ = try await request(endpoint, ["profileId": addonProfile, "url": url, "name": name, "enabled": enabled], method: method)
        }
        try await readSources()
        if hasSources { needsSource = false }
    }
    #endif
}
