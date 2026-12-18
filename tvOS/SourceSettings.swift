import SwiftUI

struct SourceSettings: View {
    @EnvironmentObject private var account: Account
    @State private var name = ""
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var xtream = false
    @State private var addon = ""
    @State private var removal: String?
    @State private var removingAddon = false

    private func add() {
        let label = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let url = address.trimmingCharacters(in: .whitespacesAndNewlines)
        let body: Row = xtream
            ? ["name": label, "type": "xtream", "server": url, "username": username, "password": password]
            : ["name": label, "type": "m3u", "url": url]
        account.run {
            defer { password = "" }
            try await account.addPlaylist(body)
            name = ""; address = ""; username = ""
        }
    }

    private var iptv: some View {
        Section("IPTV") {
            ForEach(account.playlists.indices, id: \.self) { index in
                let source = account.playlists[index]
                let id = source.text("id")
                let enabled = source["enabled"] as? Bool != false
                HStack {
                    Text(source.text("name"))
                    Spacer()
                    Button(enabled ? "Disable" : "Enable") {
                        account.run { try await account.changePlaylist(id, enabled: !enabled) }
                    }
                    Button("Remove") { removingAddon = false; removal = id }
                }
            }
            if !account.guest {
                Picker("Playlist type", selection: $xtream) {
                    Text("M3U").tag(false)
                    Text("Xtream Codes").tag(true)
                }
            }
            TextField("Playlist name", text: $name)
            TextField(xtream ? "Server address" : "M3U playlist URL", text: $address)
            if xtream {
                TextField("Username", text: $username)
                SecureField("Password", text: $password)
            }
            Button("Add IPTV playlist", action: add)
                .disabled(name.isEmpty || address.isEmpty || (xtream && (username.isEmpty || password.isEmpty)))
        }
    }

    #if FULL
    private var addonSettings: some View {
        Section("Stremio add-ons") {
            ForEach(account.addons.indices, id: \.self) { index in
                let source = account.addons[index]
                let url = source.text("url")
                let enabled = source["enabled"] as? Bool != false
                if account.mediaManifest(url) != nil {
                    HStack {
                        Text(source.text("name").isEmpty ? "Add-on" : source.text("name"))
                        Spacer()
                        Button(enabled ? "Disable" : "Enable") {
                            account.run {
                                try await account.changeAddon(url, name: source.text("name"), method: "PUT", enabled: !enabled)
                            }
                        }
                        Button("Remove") { removingAddon = true; removal = url }
                    }
                }
            }
            TextField("HTTPS manifest URL", text: $addon)
            Button("Install add-on") {
                account.run { try await account.install(addon); addon = "" }
            }.disabled(addon.isEmpty)
        }
    }
    #endif

    var body: some View {
        List {
            Section {
                Text(account.guest ? "Guest sources stay on this Apple TV. Use an HTTPS M3U playlist." : "Changes sync with your RoosterTV account.")
                if account.needsSource {
                    if account.hasSources {
                        Button("Continue") { account.needsSource = false }
                    }
                    Button(account.guest ? "Leave guest mode" : "Sign out") { account.signOut() }
                }
                if account.needsSource { AccountLink() }
                Button("Refresh sources") { account.run { try await account.loadChannels() } }
            }
            iptv
            #if !FULL
            if !account.guest {
                Section("Media servers") {
                    if account.libraryServers.isEmpty {
                        Text("Connect Plex, Jellyfin or Emby in RoosterTV on your iPhone or iPad, select libraries for this profile, then refresh sources here.")
                    } else {
                        ForEach(account.libraryServers,id:\.id) { server in Text(server.name) }
                    }
                }
            }
            #endif
            #if FULL
            addonSettings
            #endif
        }
        .disabled(account.busy)
        .navigationTitle(account.needsSource ? "Add Source" : "Content & Discovery")
        .alert(account.guest ? "Remove this guest source?" : "Remove this source from your account?",
               isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button("Remove", role: .destructive) {
                guard let id = removal else { return }
                #if FULL
                if removingAddon {
                    account.run { try await account.changeAddon(id, method: "DELETE") }
                    return
                }
                #endif
                account.run { try await account.changePlaylist(id, enabled: nil) }
            }
        }
    }
}
