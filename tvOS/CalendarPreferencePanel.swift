import SwiftUI

struct CalendarPreferencePanel: View {
    @EnvironmentObject private var account: Account
    @Environment(\.dismiss) private var dismiss
    @Binding var preferences: CalendarPreferences
    var target: CalendarSeed?
    var changed: () -> Void
    @State private var loaded=false
    @State private var busy=false
    @State private var hiddenMode=false
    @State private var page=0
    @State private var error=""
    @State private var editTask: Task<Void,Never>?
    private var pages: Int { max(1,(preferences.hidden.count+19)/20) }
    private var hidden: [Row] { Array(preferences.hidden.dropFirst(min(page,pages-1)*20).prefix(20)) }
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                Text(hiddenMode ? "Hidden from Calendar" : "Calendar options").font(.system(size:40,weight:.bold))
                if !loaded {
                    if error.isEmpty { ProgressView("Loading Calendar preferences...") }
                    else { Button("Try again") { Task { await load() } } }
                } else if hiddenMode { hiddenItems }
                else { options }
                if busy { ProgressView("Saving...") }
                if !error.isEmpty { Text(error).font(.system(size:24)).foregroundStyle(.red) }
                Button("Close") { dismiss() }
            }.font(.system(size:28)).frame(maxWidth:.infinity,alignment:.leading).padding(40)
        }.frame(width:900,height:800).background(Color(white:0.12),in:RoundedRectangle(cornerRadius:28))
            .task { await load() }
            .onDisappear { editTask?.cancel() }
    }
    @ViewBuilder private var options: some View {
        if let target,["series","movie"].contains(target.type) {
            Text(target.name).foregroundStyle(.secondary)
            Button(preferences.following(target.id) ? "Remove bell" : "Ring bell") { edit(.bell(target)) }.disabled(busy)
            Button("Hide from Calendar") { edit(.hide(id:target.id,name:target.name),showHidden:true) }.disabled(busy)
        }
        Button("Hidden shows and movies · \(preferences.hidden.count)") { hiddenMode=true;page=0 }.disabled(busy)
        Button("Hide spoilers · "+(preferences.hideSpoilers ? "On" : "Off")) { edit(.hideSpoilers(!preferences.hideSpoilers)) }.disabled(busy)
        Button("Unwatched only · "+(preferences.hideWatched ? "On" : "Off")) { edit(.hideWatched(!preferences.hideWatched)) }.disabled(busy)
    }
    @ViewBuilder private var hiddenItems: some View {
        if hidden.isEmpty { Text("No hidden shows or movies.").foregroundStyle(.secondary) }
        ForEach(Array(hidden.enumerated()),id:\.offset) { _,row in
            Button("Unhide · "+(row.text("name").isEmpty ? row.text("id") : row.text("name"))) { edit(.unhide(row.text("id"))) }.disabled(busy)
        }
        if pages>1 {
            HStack {
                Button("Previous") { page=max(0,page-1) }.disabled(page == 0)
                Text("\(min(page,pages-1)+1) / \(pages)")
                Button("More hidden items") { page += 1 }.disabled(page>=pages-1)
            }
        }
        Button("Calendar options") { hiddenMode=false }
    }
    private func load() async {
        let owner=account.calendarOwner
        error=""
        do {
            let result=try await account.calendarPreferences()
            guard !Task.isCancelled,owner == account.calendarOwner else { return }
            preferences=result;loaded=true
        } catch {
            if !Task.isCancelled,owner == account.calendarOwner { self.error="Calendar preferences could not load. Try again." }
        }
    }
    private func edit(_ action: CalendarPreferences.Edit,showHidden: Bool = false) {
        guard !busy,loaded else { return }
        busy=true;error=""
        let owner=account.calendarOwner
        editTask=Task {
            do {
                let result=try await account.editCalendar(action)
                guard !Task.isCancelled,owner == account.calendarOwner else { return }
                preferences=result;page=min(page,pages-1)
                if showHidden { hiddenMode=true }
                switch action {
                case .hideSpoilers,.hideWatched: break
                default: changed()
                }
            } catch {
                if !Task.isCancelled,owner == account.calendarOwner { self.error="Could not save Calendar preferences. Try again." }
            }
            if !Task.isCancelled,owner == account.calendarOwner { busy=false }
        }
    }
}
