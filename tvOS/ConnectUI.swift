import SwiftUI
import CoreImage
import UIKit

struct ConnectApprovalOverlay: View {
    @EnvironmentObject var connect: ConnectReceiver
    @State private var pin = ""
    @State private var busy = false
    @FocusState private var focus: String?

    private func headline(_ prompt: ConnectPrompt) -> String {
        switch prompt.purpose {
        case "hostSource": return "Allow this guest to use your TV source for this item?"
        case "replacePlayback": return "Replace what's playing?"
        case "profileUnlock": return "Allow this profile on this TV?"
        case "transferControl": return "Give TV control to another phone?"
        default: return "Allow this request?"
        }
    }

    private func detail(_ prompt: ConnectPrompt) -> String {
        switch prompt.purpose {
        case "hostSource":
            let destination = prompt.historyDestination == "guest" ? "Viewing history stays with the guest." : "Viewing history uses this TV profile."
            return "From \(prompt.requesterLabel). \(destination)"
        case "replacePlayback":
            return "From \(prompt.requesterLabel). The current program keeps playing until you allow the change."
        case "profileUnlock":
            if prompt.profileId == nil {
                return "This profile needs a local unlock on the TV. Decline to keep watching."
            }
            return "Enter this profile's PIN on the TV. PIN digits never come from a phone."
        case "transferControl":
            return "From \(prompt.requesterLabel). The current controller keeps control until you allow this change."
        default:
            return prompt.requesterLabel
        }
    }

    var body: some View {
        if let prompt = connect.activePrompt {
            ZStack {
                Color.black.opacity(0.84).ignoresSafeArea()
                VStack(spacing: 22) {
                    Text(headline(prompt)).font(.title2).bold().multilineTextAlignment(.center)
                    if let title = prompt.title {
                        Text(title).font(.title3).lineLimit(2)
                    }
                    if let subtitle = prompt.subtitle {
                        Text(subtitle).font(.body).foregroundStyle(.secondary).lineLimit(2)
                    }
                    Text(detail(prompt)).font(.body).foregroundStyle(.secondary)
                        .multilineTextAlignment(.center).frame(maxWidth: 900)
                    if prompt.purpose == "profileUnlock", prompt.profileId != nil {
                        SecureField("Profile PIN", text: $pin)
                            .frame(maxWidth: 360)
                            .multilineTextAlignment(.center)
                    }
                    if !connect.notice.isEmpty {
                        Text(connect.notice).font(.caption).foregroundStyle(.orange).multilineTextAlignment(.center)
                    }
                    HStack(spacing: 36) {
                        Button(prompt.purpose == "replacePlayback" ? "Keep watching" : "Decline") {
                            respond(prompt, approve: false)
                        }
                        .focused($focus, equals: "decline")
                        .disabled(busy)

                        Button(prompt.purpose == "replacePlayback" ? "Allow" : "Approve") {
                            respond(prompt, approve: true)
                        }
                        .focused($focus, equals: "approve")
                        .disabled(busy || (prompt.purpose == "profileUnlock" && (prompt.profileId == nil || pin.count != 4)))
                    }
                }
                .padding(48)
                .background(Color(white: 0.08), in: RoundedRectangle(cornerRadius: 24))
                .frame(maxWidth: 1000)
            }
            .onAppear { pin = ""; busy = false; focus = "decline" }
            .onChange(of: prompt.id) { _, _ in pin = ""; busy = false; focus = "decline" }
        }
    }

    private func respond(_ prompt: ConnectPrompt, approve: Bool) {
        guard !busy else { return }
        busy = true
        let enteredPin = prompt.profileId != nil ? pin : nil
        Task { @MainActor in
            _ = await connect.decide(prompt, approve: approve, pin: enteredPin)
            busy = false
            pin = ""
            focus = "decline"
        }
    }
}

struct ConnectGuestGateView: View {
    @EnvironmentObject var account: Account
    @EnvironmentObject var connect: ConnectReceiver
    @State private var selected: Int?
    @State private var pin = ""
    @State private var email = ""
    @State private var password = ""

    var body: some View {
        ZStack {
            Color(red: 0.055, green: 0.052, blue: 0.08).ignoresSafeArea()
            VStack(spacing: 24) {
                Text("Guest").font(.largeTitle).bold()
                Text("Choose a profile on this TV to continue.").font(.title3)
                if !connect.notice.isEmpty {
                    Text(connect.notice).font(.body).foregroundStyle(.orange).multilineTextAlignment(.center)
                }
                // A fresh guest can still pair from this neutral screen. The gate
                // does not open the host home or restore a remembered profile.
                if let pairing = connect.pairing {
                    Text(pairing.groups.joined(separator: " "))
                        .font(.system(size: 44, weight: .bold, design: .monospaced))
                        .tracking(4)
                        .accessibilityLabel("Pairing code " + pairing.groups.joined(separator: " "))
                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                        let remaining = max(0, (pairing.expiresAtMs - connect.nowMs()) / 1000)
                        Text("Code expires in \(remaining) seconds").font(.caption).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 20) {
                        Button("New code") { Task { await connect.issuePairingCode() } }
                        Button("Cancel code") { Task { await connect.cancelPairingCode() } }
                    }
                } else {
                    Button("Pair a guest") { Task { await connect.issuePairingCode() } }
                        .disabled(connect.phase != .ready)
                }
                if account.profiles.isEmpty {
                    Image("Brand").resizable().scaledToFit().frame(height: 120)
                    TextField("Email", text: $email).textContentType(.emailAddress).frame(maxWidth: 520)
                    SecureField("Password", text: $password).frame(maxWidth: 520)
                    Button("Sign in") {
                        account.run {
                            defer { password = "" }
                            try await account.signIn(email, password)
                            connect.accountChanged()
                        }
                    }
                    .disabled(email.isEmpty || password.isEmpty)
                    Text("Sign in on this TV to choose a household profile.").font(.caption).foregroundStyle(.secondary)
                } else if let index = selected {
                    let row = account.profiles[index]
                    Text(row.text("name")).font(.title3)
                    SecureField("Profile PIN", text: $pin).frame(maxWidth: 360)
                    HStack(spacing: 28) {
                        Button("Continue") { choose(row, pin: pin) }.disabled(pin.count != 4 || account.busy)
                        Button("Back") { selected = nil; pin = "" }
                    }
                } else {
                    Text("Or choose a household profile on this TV.").font(.caption).foregroundStyle(.secondary)
                    ForEach(account.profiles.indices, id: \.self) { index in
                        let row = account.profiles[index]
                        Button {
                            if row["pinEnabled"] as? Bool == true {
                                selected = index
                                pin = ""
                            } else {
                                choose(row, pin: "")
                            }
                        } label: {
                            HStack {
                                Portrait(url: account.avatar(row))
                                Text(row.text("name"))
                            }
                        }
                    }
                }
            }
            .frame(maxWidth: 900)
        }
        .preferredColorScheme(.dark)
        .tint(.orange)
    }

    private func choose(_ row: Row, pin value: String) {
        account.run {
            defer { pin = ""; selected = nil }
            try await account.select(row, pin: value)
            let cleared = await connect.clearGuestGate()
            if !cleared {
                connect.notice = "The TV could not return to this profile. Try again."
            }
        }
    }
}

struct ConnectSettingsView: View {
    @EnvironmentObject var account: Account
    @EnvironmentObject var connect: ConnectReceiver
    @State private var name = ""
    @State private var loadedName = false

    private func statusText() -> String {
        switch connect.phase {
        case .off: return connect.receiverEnabled ? "Off" : "Connect is off on this TV."
        case .starting: return "Connecting…"
        case .ready: return "Ready to play · " + connect.presence
        case .unavailable: return "Unavailable"
        case .revoked: return "Disconnected"
        case .unsupported: return "Update Rooster TV to use Connect"
        }
    }

    private func qrImage(_ value: String) -> UIImage? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(value.utf8), forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                Text("Rooster TV Connect").font(.largeTitle).bold()
                ConnectLANReceiverSettings(receiver: connect.lanPreview, makeQR: qrImage)
                #if !CONNECT_LAN_ONLY
                Divider()
                Text(statusText()).font(.title3)
                if !connect.lastError.isEmpty {
                    Text(connect.lastError).foregroundStyle(.orange).frame(maxWidth: 900, alignment: .leading)
                }
                if connect.phase == .revoked || connect.phase == .unavailable {
                    Button("Reconnect") { connect.reconnect() }
                }
                Toggle("Connect receiver", isOn: Binding(
                    get: { connect.receiverEnabled },
                    set: { connect.setReceiverEnabled($0) }
                )).frame(maxWidth: 700)

                Divider()


                Text("Connect a phone or remote").font(.title2).bold()
                if let pairing = connect.pairing {
                    Text(pairing.groups.joined(separator: " "))
                        .font(.system(size: 62, weight: .bold, design: .monospaced))
                        .tracking(6)
                        .accessibilityLabel("Pairing code " + pairing.groups.joined(separator: " "))
                    if let image = qrImage(pairing.qrPayload) {
                        Image(uiImage: image).interpolation(.none)
                            .frame(width: 220, height: 220)
                            .padding(12)
                            .background(Color.white)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                            .accessibilityLabel("Pairing QR code")
                    }
                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                        let remaining = max(0, (pairing.expiresAtMs - connect.nowMs()) / 1000)
                        Text("Code expires in \(remaining) seconds")
                    }
                    HStack(spacing: 24) {
                        Button("New code") { Task { await connect.issuePairingCode() } }
                        Button("Cancel code") { Task { await connect.cancelPairingCode() } }
                    }
                } else {
                    Button("Show pairing code") { Task { await connect.issuePairingCode() } }
                        .disabled(connect.phase != .ready)
                    Text("Enter this one-time code on the phone or remote the first time it connects to this TV. A code never signs anyone into this TV.")
                        .font(.caption).foregroundStyle(.secondary)
                }

                Divider()

                Text("Guest screen").font(.title2).bold()
                Text(connect.guestGate
                     ? "The neutral Guest screen is showing. Nothing returns to a household profile until someone chooses one on this TV."
                     : "No guest screen is pending.")
                    .foregroundStyle(.secondary).frame(maxWidth: 900, alignment: .leading)
                Button("End guest session") { Task { await connect.endGuestSession() } }
                    .disabled(connect.phase != .ready && !connect.snapshotOccupiedByGuest)

                Divider()

                Text("This TV").font(.title2).bold()
                if !connect.receiverId.isEmpty {
                    Text("Receiver " + String(connect.receiverId.suffix(6))).font(.caption).foregroundStyle(.secondary)
                }
                TextField("TV name", text: $name).frame(maxWidth: 520)
                Button("Save name") {
                    ConnectDeviceStore.shared.alias = name
                    if connect.phase == .ready || connect.phase == .unavailable || connect.phase == .revoked {
                        connect.reconnect()
                    }
                }
                .disabled(ConnectRules.sanitizedDisplay(name, limit: 64) == nil)
                Button("Remove this TV") { Task { await connect.removeThisTV() } }
                    .disabled(connect.receiverId.isEmpty)
                Text("Removing this TV ends guest access and blocks further control until Connect is turned on again.")
                    .font(.caption).foregroundStyle(.secondary)

                Divider()

                Text("Privacy").font(.title2).bold()
                Text("The TV reads media directly. No audio or video passes through Rooster TV Connect. Guest viewing history stays with the guest; the host account supplies media access only.")
                    .foregroundStyle(.secondary).frame(maxWidth: 900, alignment: .leading)
                #endif
            }
            .padding(48)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .navigationTitle("Rooster TV Connect")
        .onAppear {
            if !loadedName {
                name = ConnectDeviceStore.shared.alias
                loadedName = true
            }
            // Show a fresh 8-digit code as soon as this screen opens, so a phone or remote that
            // connects for the first time can read the code on the TV.
            if connect.pairing == nil && connect.phase == .ready {
                Task { await connect.issuePairingCode() }
            }
        }
    }
}

struct ConnectPlayerOverlay: View {
    @ObservedObject var adapter: ConnectPlayerAdapter
    let dismiss: () -> Void

    var body: some View {
        VStack(spacing: 18) {
            if adapter.showInfo {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Stream details").font(.title3).bold()
                    ForEach(adapter.infoLines, id: \.self) { line in
                        Text(line)
                    }
                    Button("Close details") { adapter.showInfo = false }
                }
                .padding(28)
                .background(Color.black.opacity(0.9), in: RoundedRectangle(cornerRadius: 18))
            }
            if let title = adapter.upNextTitle {
                VStack(spacing: 14) {
                    Text("Up next").font(.headline)
                    Text(title).font(.title3).lineLimit(2)
                    if let seconds = adapter.upNextCountdown, seconds > 0 {
                        Text("Ready in \(seconds)s")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 24) {
                        Button("Play next") { Task { await adapter.requestAdvance() } }
                        Button("Keep watching") { adapter.cancelNext() }
                        Button("Cancel") { adapter.cancelNext() }
                    }
                }
                .padding(28)
                .background(Color.black.opacity(0.9), in: RoundedRectangle(cornerRadius: 18))
            }
            if !adapter.notice.isEmpty {
                VStack(spacing: 14) {
                    Text(adapter.notice).multilineTextAlignment(.center).frame(maxWidth: 820)
                    Button("Back") { dismiss() }
                }
                .padding(28)
                .background(Color.black.opacity(0.92), in: RoundedRectangle(cornerRadius: 18))
            }
        }
        .padding(.bottom, 150)
        .frame(maxWidth: 960)
    }
}
