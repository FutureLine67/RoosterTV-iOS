import Foundation

enum GuidePreferences {
    static func slot(_ name: String, profile: Int) -> String {
        profile > 1 ? name + "_p" + String(profile) : name
    }
    static func keys(_ setup: Row, name: String, profile: Int) throws -> [String] {
        guard let wrapped = setup[slot(name,profile:profile)] else { return [] }
        let value = (wrapped as? Row)?["v"] ?? wrapped
        let values: [String]
        if let rows = value as? [String] { values = rows }
        else if let text = value as? String, text.isEmpty { return [] }
        else if let text = value as? String,
                let rows = try JSONSerialization.jsonObject(with:Data(text.utf8)) as? [String] { values = rows }
        else { throw Failure("Could not read your Guide preferences.") }
        var seen = Set<String>()
        return values.filter { !$0.isEmpty && seen.insert($0).inserted }
    }
    static func toggled(_ keys: [String], key: String, enabled: Bool) -> [String] {
        var result = keys.filter { $0 != key }
        if enabled { result.append(key) }
        return result
    }
    static func recent(_ keys: [String], adding key: String) -> [String] {
        Array(([key] + keys.filter { $0 != key }).prefix(30))
    }
    static func channels(_ channels: [Channel], keys: [String]) -> [Channel] {
        let lookup = Dictionary(channels.map { ($0.calendarKey,$0) },uniquingKeysWith:{ first,_ in first })
        return keys.compactMap { lookup[$0] }
    }
}

extension Account {
    var guideOwner: String { generation.uuidString + ":" + String(profile) }

    private func setupForGuide() async throws -> Row {
        let result = try await request(cloud+"/setup",emptyOnNotFound:true)
        guard let document = result as? Row, document.isEmpty || document["data"] is Row else {
            throw Failure("Could not read your Guide preferences.")
        }
        return document
    }

    func loadGuidePreferences() async throws {
        let owner = guideOwner, id = profile
        guideLoaded = false
        if guidePreferenceOwner != owner {
            guideFavorites = []; guideRecents = []; guidePreferenceOwner = owner
        }
        if guest {
            guideFavorites = UserDefaults.standard.stringArray(forKey:"guestGuideFavorites-"+String(id)) ?? []
            guideRecents = UserDefaults.standard.stringArray(forKey:"guestGuideRecents-"+String(id)) ?? []
            guideLoaded = true
            return
        }
        let result = try await setupForGuide()
        try Task.checkCancellation()
        guard guideOwner == owner else { throw CancellationError() }
        let data = result["data"] as? Row ?? [:]
        let favorites = try GuidePreferences.keys(data,name:"favorites",profile:id)
        let recents = try GuidePreferences.keys(data,name:"recent",profile:id)
        guideFavorites = favorites
        guideRecents = Array(recents.prefix(30))
        guideLoaded = true
    }

    func setGuideFavorite(_ channel: Channel, enabled: Bool) async throws {
        guard guideLoaded && !guideSaving else { return }
        let owner = guideOwner, id = profile, key = channel.calendarKey
        guideSaving = true
        defer { if guideOwner == owner { guideSaving = false } }
        if guest {
            guideFavorites = GuidePreferences.toggled(guideFavorites,key:key,enabled:enabled)
            UserDefaults.standard.set(guideFavorites,forKey:"guestGuideFavorites-"+String(id))
            return
        }
        let result = try await setupForGuide()
        try Task.checkCancellation()
        guard guideOwner == owner else { throw CancellationError() }
        var data = result["data"] as? Row ?? [:]
        let existing = try GuidePreferences.keys(data,name:"favorites",profile:id)
        let updated = GuidePreferences.toggled(existing,key:key,enabled:enabled)
        data[GuidePreferences.slot("favorites",profile:id)] = ["t":"str","v":String(decoding:try JSONSerialization.data(withJSONObject:updated),as:UTF8.self)]
        _ = try await request(cloud+"/setup",["data":data,"baseRevision":result["revision"] ?? 0,"device":"tvOS"],method:"PUT")
        try Task.checkCancellation()
        guard guideOwner == owner else { throw CancellationError() }
        guideFavorites = updated
    }

    func saveGuideHistory(_ playback: LivePlaybackHistory) async throws {
        let previous = guideHistoryWork
        let work = Task { @MainActor in
            _ = try? await previous?.value
            try Task.checkCancellation()
            try await self.persistGuideHistory(playback)
        }
        guideHistoryWork = work
        try await work.value
    }

    private func persistGuideHistory(_ playback: LivePlaybackHistory) async throws {
        func owned() -> Bool { generation == playback.session && profile == playback.profile }
        guard owned() else { throw CancellationError() }
        let owner = guideOwner, id = playback.profile
        if guest {
            let prefix = "guestGuide", suffix = "-" + String(id)
            let data: Row = [
                GuideHistory.slot("recent",profile:id): UserDefaults.standard.stringArray(forKey:prefix+"Recents"+suffix) ?? [],
                GuideHistory.slot("last_channel",profile:id): UserDefaults.standard.string(forKey:prefix+"Last"+suffix) ?? "",
                GuideHistory.slot("previous_channel",profile:id): UserDefaults.standard.string(forKey:prefix+"Previous"+suffix) ?? ""
            ]
            let updated = try GuideHistory.updated(data,playback:playback)
            let recent = try GuideHistory.recent(updated,profile:id)
            UserDefaults.standard.set(recent,forKey:prefix+"Recents"+suffix)
            UserDefaults.standard.set(GuideHistory.value(updated,"last_channel",profile:id),forKey:prefix+"Last"+suffix)
            UserDefaults.standard.set(GuideHistory.value(updated,"previous_channel",profile:id),forKey:prefix+"Previous"+suffix)
            guideRecents = recent
            return
        }
        for attempt in 0...1 {
            guard owned() else { throw CancellationError() }
            let result = try await setupForGuide()
            try Task.checkCancellation()
            guard owned() else { throw CancellationError() }
            let updated = try GuideHistory.updated(result["data"] as? Row ?? [:],playback:playback)
            do {
                _ = try await request(cloud+"/setup",["data":updated,"baseRevision":result["revision"] ?? 0,"device":"tvOS"],method:"PUT")
                try Task.checkCancellation()
                guard owned() else { throw CancellationError() }
                if guidePreferenceOwner != owner { guideFavorites = []; guidePreferenceOwner = owner }
                guideRecents = try GuideHistory.recent(updated,profile:id)
                return
            } catch {
                guard owned() else { throw CancellationError() }
                if attempt == 0, (error as? Failure)?.statusCode == 409 { continue }
                throw error
            }
        }
    }
}
