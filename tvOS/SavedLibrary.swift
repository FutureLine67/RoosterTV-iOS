import SwiftUI

extension Account {
    func containsInLibrary(_ show: Show) -> Bool {
        library.contains { $0.id == show.id && $0.type == show.type }
    }

    func refreshLibrary() async throws {
        let revision = UUID()
        libraryRevision = revision
        if guest {
            let data = UserDefaults.standard.data(forKey: "guestSavedLibrary")
            library = try data.map { try JSONDecoder().decode([Show].self, from: $0) } ?? []
        } else {
            var result: [Show] = []
            var seen = Set<String>()
            var offset = 0
            let size = 100
            while true {
                let response = try await request(backend + "/rest/v1/rpc/sync_pull_library",
                    ["p_profile_id": profile, "p_limit": size, "p_offset": offset])
                try Task.checkCancellation()
                guard libraryRevision == revision else { return }
                guard let rows = response as? [Row] else { throw Failure("Could not read your library.") }
                for row in rows {
                    let id = row.text("content_id"), type = row.text("content_type")
                    if seen.insert(type + ":" + id).inserted {
                        result.append(Show(id: id, type: type, name: row.text("name"), poster: row.text("poster"),
                                           background: row.text("background"), description: row.text("description")))
                    }
                }
                if rows.count < size { break }
                offset += rows.count
            }
            library = result
        }
        libraryReady = true
    }

    func toggleSaved(_ show: Show) async throws {
        guard libraryReady else { return }
        let session = generation
        let removing = containsInLibrary(show)
        if !guest {
            let key: Row = ["content_id": show.id, "content_type": show.type]
            if removing {
                _ = try await request(backend + "/rest/v1/rpc/sync_delete_library_items", ["p_profile_id": profile, "p_keys": [key]])
            } else {
                var item = key
                item["name"] = show.name
                item["poster"] = show.poster
                item["background"] = show.background
                item["description"] = show.description
                item["added_at"] = Int64(Date().timeIntervalSince1970 * 1000)
                _ = try await request(backend + "/rest/v1/rpc/sync_push_library_items", ["p_profile_id": profile, "p_items": [item]])
            }
        }
        guard generation == session else { return }
        libraryRevision = UUID()
        var updated = library.filter { $0.type != show.type || $0.id != show.id }
        if !removing { updated.insert(show, at: 0) }
        if guest { UserDefaults.standard.set(try JSONEncoder().encode(updated), forKey: "guestSavedLibrary") }
        library = updated
    }
}

struct SavedLibrary: View {
    @EnvironmentObject var account: Account
    @State private var type = ""
    @State private var alphabetical = false
    @State private var failure = ""
    @State private var reload = 0

    var body: some View {
        let filtered = account.library.filter { type.isEmpty || $0.type == type }
        let entries = alphabetical ? filtered.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending } : filtered
        VStack(alignment: .leading) {
            HStack {
                Picker("Type", selection: $type) {
                    Text("All").tag("")
                    Text("Movies").tag("movie")
                    Text("Series").tag("series")
                }
                Picker("Sort", selection: $alphabetical) {
                    Text("Added ↓").tag(false)
                    Text("Title A–Z").tag(true)
                }
                Button("Refresh") { reload += 1 }
            }
            if !failure.isEmpty { Text(failure) }
            if !account.libraryReady && failure.isEmpty { ProgressView() }
            else if entries.isEmpty && failure.isEmpty {
                Text("No items to display").font(.title)
                Text("Change your filters or start saving your favorites to see them here")
            } else {
                ScrollView {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 210), spacing: 30)], spacing: 30) {
                        ForEach(entries, id: \.libraryKey) { entry in
                            NavigationLink { Details(show: entry) } label: {
                                VStack {
                                    AsyncImage(url: URL(string: entry.poster)) { image in image.resizable().scaledToFit() }
                                        placeholder: { Image(systemName: "film") }.frame(height: 250)
                                    Text(entry.name).lineLimit(1)
                                }
                            }
                        }
                    }.padding()
                }
            }
            Spacer()
        }.navigationTitle("Library").task(id: reload) {
            failure = ""
            do { try await account.refreshLibrary() }
            catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
}

private extension Show {
    var libraryKey: String { type + ":" + id }
}
