import Foundation
import Combine

@MainActor final class CalendarFeedStore: ObservableObject {
    @Published var entries: [CalendarRelease] = []
    @Published var today: [CalendarRelease] = []
    @Published var following: [CalendarSeed] = []
    @Published var loading = false
    @Published var dailyLoading = false
    @Published var status = ""
    @Published var warning = ""
    @Published var dailyWarning = ""
    @Published var seen: CalendarSeen?
    private var scope = ""
    private var request=UUID(),dailyRequest=UUID()
    static func key(_ account: Account) -> String { account.generation.uuidString+":"+String(account.profile) }
    private func ensureScope(_ account: Account) -> String {
        let current=Self.key(account)
        if scope != current {
            scope=current;request=UUID();dailyRequest=UUID()
            entries=[];today=[];following=[];warning="";dailyWarning="";status=""
            seen=nil
        }
        return current
    }
    func load(account: Account,source: CalendarDatesSource? = nil,force: Bool = false,history:CalendarSeen? = nil) async {
        let source=source ?? CalendarDatesSource.shared
        let current=ensureScope(account),token=UUID();request=token
        loading=true;warning="";status="Loading Calendar..."
        defer { if request == token { loading=false;status="" } }
        func owned() -> Bool { !Task.isCancelled && request == token && scope == current && Self.key(account) == current }
        do {
            let input=try await account.calendarInputs()
            guard owned() else { return }
            entries=input.saved.compactMap(CalendarRelease.saved)
            if !account.libraryReady { try? await account.refreshLibrary() }
            guard owned() else { return }
            var watching: [Row] = []
            if let history { seen=history }
            else if account.guest { seen=CalendarSeen() }
            else {
                do {
                    func scoped(_ result:Any?) throws -> [Row] {
                        guard let rows=result as? [Row] else { throw Failure("Could not read watch history.") }
                        return rows.filter { $0.text("profile_id").isEmpty || $0.text("profile_id") == String(account.profile) }
                    }
                    watching=try scoped(await account.request(backend+"/rest/v1/rpc/sync_pull_watch_progress",["p_profile_id":account.profile]))
                    guard owned() else { return }
                    let watched=try scoped(await account.request(backend+"/rest/v1/rpc/sync_pull_watched_items",["p_profile_id":account.profile]))
                    guard owned() else { return }
                    seen=CalendarSeen(progress:watching,watched:watched)
                } catch {
                    guard owned() else { return }
                    seen=nil;warning="Watch history could not load. Later episode details stay hidden until you refresh."
                }
            }
            guard owned() else { return }
            following=CalendarSeed.targets(follows:input.follows,library:account.library,progress:watching).filter { !input.hidden.contains($0.id) }
            let shows=following.filter { $0.type == "series" }
            var failed=0,loaded=0
            for seed in shows {
                guard owned() else { return }
                status="Episode dates · \(loaded) of \(shows.count) shows"
                do {
                    if let dates=try await source.schedule(seed,force:force) {
                        guard owned() else { return }
                        entries.append(contentsOf:dates.episodes.map { $0.release(seed,show:dates) })
                    }
                } catch { if !Task.isCancelled { failed += 1 } }
                loaded += 1
            }
            if failed>0 { warning += (warning.isEmpty ? "" : " ")+"Some episode dates could not load. Refresh to try again." }
        } catch { if owned() { warning=error.localizedDescription } }
    }
    func loadToday(account: Account,source: CalendarDatesSource? = nil) async {
        let source=source ?? CalendarDatesSource.shared
        let current=ensureScope(account),token=UUID();dailyRequest=token
        dailyLoading=true;dailyWarning=""
        defer { if dailyRequest == token { dailyLoading=false } }
        do {
            let result=try await source.airing(.now)
            guard !Task.isCancelled,dailyRequest == token,Self.key(account) == current,scope == current else { return }
            today=result
        } catch {
            if !Task.isCancelled,dailyRequest == token,Self.key(account) == current { dailyWarning="Airing today could not load. Refresh to try again." }
        }
    }
}
