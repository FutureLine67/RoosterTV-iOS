import SwiftUI

extension GuideDisplayField {
    var label: String {
        switch self {
        case .info: return "Show info panel"
        case .posters: return "Poster"
        case .preview: return "Preview window"
        case .episodes: return "Episode number"
        case .playlist: return "Playlist name"
        case .small: return "Smaller top"
        case .clock: return "24-hour clock"
        case .hidden: return "Info panel parts"
        case .darkness: return "Guide darkness"
        case .backdrop: return "Background color"
        }
    }
}

enum GuideDisplayPalette {
    static let choices=[("auto","Match Theme"),("onyx","Onyx"),("original","Original"),("arctic","Arctic Blue"),("emerald","Emerald"),("rose","Rose Gold"),("copper","Copper"),("graphite","Graphite")]
    static func normalized(_ value: String) -> String {
        if value == "midnight" { return "arctic" };if value == "red" { return "rose" }
        return choices.contains(where:{$0.0 == value}) ? value : "auto"
    }
    static func accent(_ value: String) -> Color {
        switch normalized(value) {
        case "onyx": return .black
        case "original": return Color(red:0.42,green:0.31,blue:0.82)
        case "arctic": return Color(red:0.17,green:0.37,blue:0.69)
        case "emerald": return Color(red:0.12,green:0.65,blue:0.55)
        case "rose": return Color(red:0.69,green:0.35,blue:0.60)
        case "copper": return Color(red:0.78,green:0.47,blue:0.23)
        default: return Color(red:0.35,green:0.38,blue:0.43)
        }
    }
}

struct GuideDisplayPanel: View {
    @EnvironmentObject private var account: Account
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var store: GuideDisplayStore
    private let parts=[("channel","Channel name & logo"),("tags","Tags"),("title","Show title"),("time","Start – end time"),("left","Time left"),("category","Category"),("progress","Progress bar"),("description","Description")]
    private func save(_ field: GuideDisplayField,_ value: GuideDisplayValue) { Task { await store.save(field,value:value,account:account) } }
    private func toggle(_ field: GuideDisplayField) -> some View {
        Toggle(field.label,isOn:Binding(get:{store.flag(field)},set:{save(field,.flag($0))}))
    }
    var body: some View {
        NavigationStack {
            Form {
                if !store.warning.isEmpty {
                    Text(store.warning)
                    if !store.loaded { Button("Try again") { Task { await store.load(account:account) } } }
                }
                if store.busy { ProgressView("Saving…") }
                Group {
                    Section("Info panel") {
                        toggle(.info);toggle(.posters)
                        ForEach(parts,id:\.0) { part,label in
                            Toggle(label,isOn:Binding(get:{store.shows(part)},set:{ enabled in
                                if enabled != store.shows(part) { save(.hidden,.text(GuideDisplayPreferences.toggledPart(part,hidden:store.text(.hidden)))) }
                            }))
                        }
                        toggle(.episodes);toggle(.playlist)
                    }
                    Section("Layout") {
                        toggle(.preview);toggle(.small);toggle(.clock)
                        Button("Guide darkness: "+(store.text(.darkness) == "solid" ? "Darkest" : store.text(.darkness) == "standard" ? "Lightest" : "Standard")) {
                            let choices=["standard","darker","solid"],index=(["standard","darker","solid"].firstIndex(of:store.text(.darkness)) ?? 1)
                            save(.darkness,.text(choices[(index+1)%choices.count]))
                        }
                        Button("Background color: "+(GuideDisplayPalette.choices.first { $0.0 == GuideDisplayPalette.normalized(store.text(.backdrop)) }?.1 ?? "Match Theme")) {
                            let choices=GuideDisplayPalette.choices,index=GuideDisplayPalette.choices.firstIndex { $0.0 == GuideDisplayPalette.normalized(store.text(.backdrop)) } ?? 0
                            save(.backdrop,.text(choices[(index+1)%choices.count].0))
                        }
                    }
                    Section {
                        NavigationLink("Sharing") { sharing }
                        NavigationLink("All settings") { Settings() }
                    }
                }.disabled(!store.loaded || store.busy || !store.belongs(to:account))
                Button("Done") { dismiss() }
            }.navigationTitle("Guide display")
        }
    }
    private var sharing: some View {
        Form {
            Text("Sharing choices apply on this Apple TV.").font(.callout)
            if !store.warning.isEmpty { Text(store.warning) }
            ForEach(GuideDisplayField.allCases,id:\.rawValue) { field in
                Section(field.label) {
                    Button(store.allProfiles(field) ? "All profiles" : "This profile") {
                        Task { await store.sharing(field,all:!store.allProfiles(field),account:account) }
                    }
                    Toggle("Sync to other devices",isOn:Binding(get:{store.syncs(field)},set:{ value in
                        Task { await store.sharing(field,sync:value,account:account) }
                    }))
                }
            }
        }.disabled(store.busy || !store.belongs(to:account)).navigationTitle("Guide sharing")
    }
}
