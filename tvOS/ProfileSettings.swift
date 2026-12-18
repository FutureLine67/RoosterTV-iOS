import SwiftUI
import CoreImage
import UIKit

struct Recovery: View {
    let emotion: String
    let message: String
    var body: some View {
        VStack(spacing: 18) {
            Image("rooster_" + emotion).resizable().scaledToFit().frame(width: 164,height: 164).accessibilityHidden(true)
            Text(message).multilineTextAlignment(.center).frame(maxWidth: 950)
        }
    }
}

extension Account {
    var activeRow: Row { profiles.first { $0.text("profileIndex") == String(profile) } ?? [:] }
    func refreshProfiles() async throws {
        let current = generation
        let result = try await object(backend + "/api/account/profiles").rows("profiles")
        guard current == generation, !guest else { return }
        profiles = result
    }
    func loadIcons() async throws {
        let current = generation
        let rows = try await object(backend + "/api/account/avatars").rows("avatars")
        if current == generation && !guest { icons = rows }
    }
    func changeProfile(_ changes: Row, pin: Bool = false, clear: Bool = false) async throws {
        let current = profile
        guard current > 0, !guest else { return }
        let url = backend + "/api/account/profiles/\(current)" + (pin ? "/pin" : "")
        let response = try await request(url, changes, method: pin ? (clear ? "DELETE" : "PUT") : "PATCH")
        guard current == profile, let rows = (response as? Row)?["profiles"] as? [Row] else { return }
        profiles = rows
    }
    func avatar(_ row: Row) -> URL? {
        let id = row.text("avatarId")
        let icon = icons.first { $0.text("id") == id }?.text("url") ?? ""
        let path = row.text("avatarUrl").isEmpty ? icon : row.text("avatarUrl")
        guard !path.isEmpty else { return nil }
        let origin = path.hasPrefix("/storage/v1/") || path.hasPrefix("/api/") ? backend : site
        guard let url = URL(string:path.hasPrefix("/") ? origin + path : path) else { return nil }
        // Only migrate stored Supabase objects from the previous RoosterTV hosts.
        if var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
           parts.scheme == "https", parts.port == nil, parts.user == nil, parts.password == nil,
           ["roostertv-api.nolanslab.cc", "roostertv.nolanslab.cc"].contains(parts.host?.lowercased() ?? ""),
           parts.percentEncodedPath.hasPrefix("/storage/v1/object/"),
           !parts.path.split(separator: "/").contains("..") {
            parts.host = "api.roostertv.app"
            return parts.url
        }
        return url
    }
}

struct Portrait: View {
    let url: URL?
    var body: some View {
        AsyncImage(url:url) { image in image.resizable().scaledToFit() }
            placeholder: { Image(systemName:"person.crop.circle") }
            .frame(width:76,height:76)
    }
}

struct ProfileSettings: View {
    @EnvironmentObject var account: Account
    @State private var name = ""
    @State private var oldPin = ""
    @State private var newPin = ""
    @State private var notice = ""
    private var protected: Bool { account.activeRow["pinEnabled"] as? Bool == true }
    private var upload: String { site + "/account/#avatar-\(account.profile)" }
    private func code() -> UIImage? {
        guard let filter = CIFilter(name:"CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(upload.utf8),forKey:"inputMessage")
        guard let image = filter.outputImage?.transformed(by:CGAffineTransform(scaleX:9,y:9)),
              let cg = CIContext().createCGImage(image,from:image.extent) else { return nil }
        return UIImage(cgImage:cg)
    }
    func save(_ values: Row) {
        notice = ""
        account.run {
            try await account.changeProfile(values)
            notice = "Profile updated."
        }
    }
    func updatePin(clear: Bool) {
        notice = ""
        account.run {
            defer { oldPin = ""; newPin = "" }
            try await account.changeProfile(["currentPin":oldPin,"pin":newPin],pin:true,clear:clear)
            notice = clear ? "PIN removed." : "PIN updated."
        }
    }
    var body: some View {
        List {
            Section {
                HStack { Portrait(url:account.avatar(account.activeRow)); Text(account.activeRow.text("name")) }
                if !notice.isEmpty { Text(notice) }
                TextField("Profile name",text:$name)
                Button("Save name") { save(["name":name]) }
                    .disabled(name.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty || name.count > 32)
                NavigationLink("Choose profile icon") {
                    List {
                        ForEach(account.icons.indices,id:\.self) { i in
                            let icon = account.icons[i]
                            Button { save(["avatarId":icon.text("id")]) } label: {
                                HStack {
                                    Portrait(url:account.avatar(["avatarId":icon.text("id")]))
                                    Text(icon.text("displayName"))
                                    if account.activeRow.text("avatarId") == icon.text("id") { Image(systemName:"checkmark") }
                                }
                            }
                        }
                        Button("Reload icons") { account.run { try await account.loadIcons() } }
                    }.navigationTitle("Choose profile icon")
                }
                NavigationLink("Upload a photo from your phone") {
                    VStack(spacing:24) {
                        if let image = code() {
                            Image(uiImage:image).interpolation(.none).padding(40).background(Color.white)
                        }
                        Text("Sign in to the same RoosterTV account, choose a photo and save.")
                        Text(upload).font(.caption)
                        Button("Refresh profile") { account.run { try await account.refreshProfiles() } }
                        Portrait(url:account.avatar(account.activeRow))
                    }.navigationTitle("Upload a photo")
                }
                Button("Remove icon") { save(["removeAvatar":true]) }
            }
            Section("Four-digit PIN") {
                if protected {
                    SecureField("Current PIN",text:$oldPin)
                    Button("Remove PIN") { updatePin(clear:true) }.disabled(oldPin.count != 4)
                }
                SecureField("New PIN",text:$newPin)
                Button("Save PIN") { updatePin(clear:false) }
                    .disabled((protected && oldPin.count != 4) || newPin.range(of:"^[0-9]{4}$",options:.regularExpression) == nil)
            }
        }
        .navigationTitle("Profile Settings")
        .onAppear { name = account.activeRow.text("name") }
        .task { if account.icons.isEmpty { try? await account.loadIcons() } }
    }
}

struct AccountLink: View {
    @EnvironmentObject var account: Account
    var body: some View {
        if !account.guest {
            NavigationLink("Account") {
                List {
                    NavigationLink("Profile & Sync") {
                        List {
                            NavigationLink("Profile Settings") { ProfileSettings() }
                            Button("Sync now") { account.run { try await account.refreshProfiles(); try await account.loadChannels() } }
                        }.navigationTitle("Profile & Sync")
                    }
                }.navigationTitle("Account")
            }
        }
    }
}
